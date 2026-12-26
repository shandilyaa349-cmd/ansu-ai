package com.ansu.ai.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import com.ansu.ai.core.model.AssistantLanguage
import com.ansu.ai.core.model.VoiceController
import com.ansu.ai.core.model.VoiceSessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.sin

/**
 * Manages real-time speech capture ([SpeechRecognizer]) and spoken replies ([TextToSpeech])
 * with explicit [VoiceSessionState] transitions, AudioFocus coordination, barge-in echo-guard
 * settle delay, automatic offline STT fallback, sentence chunking, smart auto-listen backoff,
 * and audio level pulsing.
 */
class VoiceEngine(private val context: Context) : VoiceController {

    private val appContext: Context = context.applicationContext
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val audioManager: AudioManager? =
        runCatching { appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }.getOrNull()
    private var activeFocusRequest: AudioFocusRequest? = null

    private val _isListening = MutableStateFlow(false)
    override val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)
    override val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val _partialTranscript = MutableStateFlow("")
    override val partialTranscript: StateFlow<String> = _partialTranscript.asStateFlow()

    private val _voiceLevel = MutableStateFlow(0f)
    override val voiceLevel: StateFlow<Float> = _voiceLevel.asStateFlow()

    private val _sessionState = MutableStateFlow(VoiceSessionState.IDLE)
    val sessionState: StateFlow<VoiceSessionState> = _sessionState.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    /** Alias matching UI/overlay consumers expecting amplitudeFlow (0f..1f). */
    val amplitudeFlow: StateFlow<Float> = voiceLevel

    @Volatile
    private var autoListenEnabled: Boolean = false

    @Volatile
    private var isPaused: Boolean = false

    @Volatile
    private var defaultSpeechRate: Float = 1.0f

    @Volatile
    private var activeLanguage: AssistantLanguage = AssistantLanguage.AUTO_HINGLISH

    @Volatile
    private var languageFallbackAttempted: Boolean = false

    @Volatile
    private var offlineFallbackAttempted: Boolean = false

    private var lastTtsLocaleTag: String? = null

    @Volatile
    private var isReleased: Boolean = false

    private var speechRecognizer: SpeechRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    private var ttsReady: Boolean = false
    private var ttsInitializing: Boolean = false

    private var activeOnResult: ((String) -> Unit)? = null
    private var activeOnError: ((String) -> Unit)? = null
    private var userStoppedListening: Boolean = false
    private var consecutiveErrors: Int = 0

    private var retryJob: Job? = null
    private var bargeInDelayJob: Job? = null
    private var ttsPulseJob: Job? = null

    private val pendingUtteranceCallbacks = ConcurrentHashMap<String, () -> Unit>()
    private val activeUtteranceIds = ConcurrentHashMap.newKeySet<String>()
    private val queuedBeforeTtsInit = ArrayDeque<PendingSpeech>()

    private data class PendingSpeech(
        val text: String,
        val rate: Float,
        val interrupt: Boolean,
        val onDone: (() -> Unit)?
    )

    init {
        initTts()
    }

    override fun setLanguage(language: AssistantLanguage) {
        activeLanguage = language
        languageFallbackAttempted = false
        lastTtsLocaleTag = null
        mainScope.launch {
            if (!isReleased && ttsReady) {
                textToSpeech?.let { configureTtsLanguage(it) }
            }
        }
    }

    fun setAutoListen(enabled: Boolean) {
        autoListenEnabled = enabled
        if (!enabled) {
            retryJob?.cancel()
            retryJob = null
        }
    }

    /**
     * Pauses or resumes voice auto-listen without clearing active callbacks.
     * When paused, pending retries are cancelled and the mic will never auto-restart.
     */
    fun setPaused(paused: Boolean) {
        isPaused = paused
        mainScope.launch {
            if (isReleased) return@launch
            if (paused) {
                retryJob?.cancel()
                retryJob = null
                if (_isListening.value) {
                    teardownActiveSession()
                    _isListening.value = false
                    _voiceLevel.value = 0f
                }
            } else if (
                autoListenEnabled &&
                !userStoppedListening &&
                !_isSpeaking.value &&
                !_isListening.value &&
                activeOnResult != null
            ) {
                scheduleAutoListenRetry(delayMs = 500L)
            }
        }
    }

    fun setSpeechRate(rate: Float) {
        defaultSpeechRate = rate.coerceIn(0.5f, 2.0f)
        mainScope.launch {
            if (!isReleased && ttsReady) {
                runCatching { textToSpeech?.setSpeechRate(defaultSpeechRate) }
            }
        }
    }

    fun isRecognitionSupported(): Boolean {
        return runCatching { SpeechRecognizer.isRecognitionAvailable(appContext) }.getOrDefault(false)
    }

    override fun startListening(onResult: (String) -> Unit, onError: (String) -> Unit) {
        mainScope.launch {
            if (isReleased) return@launch

            val wasSpeaking = _isSpeaking.value
            // Barge-in: immediately interrupt active TTS, unpause, and cancel stale retries/sessions.
            isPaused = false
            languageFallbackAttempted = false
            offlineFallbackAttempted = false
            _lastError.value = null
            stopSpeakingInternal(resumeAutoListen = false)
            retryJob?.cancel()
            retryJob = null
            bargeInDelayJob?.cancel()
            bargeInDelayJob = null
            userStoppedListening = false
            activeOnResult = onResult
            activeOnError = onError
            consecutiveErrors = 0

            if (wasSpeaking) {
                // Allow speaker audio hardware a brief settle window so TTS echo doesn't trigger the mic.
                _sessionState.value = VoiceSessionState.LISTENING
                bargeInDelayJob = mainScope.launch {
                    delay(BARGE_IN_ECHO_GUARD_MS)
                    if (!isReleased && !isPaused && !userStoppedListening) {
                        beginRecognizerSession()
                    }
                }
            } else {
                beginRecognizerSession()
            }
        }
    }

    override fun stopListening() {
        mainScope.launch {
            userStoppedListening = true
            retryJob?.cancel()
            retryJob = null
            bargeInDelayJob?.cancel()
            bargeInDelayJob = null
            teardownActiveSession()
            _isListening.value = false
            _voiceLevel.value = 0f
            _partialTranscript.value = ""
            if (!_isSpeaking.value) {
                _sessionState.value = VoiceSessionState.STOPPED
            }
        }
    }

    override fun speak(text: String, rate: Float, onDone: (() -> Unit)?) {
        speak(text = text, interrupt = true, rate = rate, onDone = onDone)
    }

    /**
     * Speaks [text] split into sentence chunks for low first-audio latency.
     * When [interrupt] is true, cancels queued speech before speaking.
     */
    fun speak(
        text: String,
        interrupt: Boolean,
        rate: Float = defaultSpeechRate,
        onDone: (() -> Unit)? = null
    ) {
        val cleaned = sanitizeForSpeech(text)
        if (cleaned.isEmpty()) {
            onDone?.invoke()
            return
        }
        mainScope.launch {
            if (isReleased) {
                onDone?.invoke()
                return@launch
            }
            val safeRate = rate.coerceIn(0.5f, 2.0f)
            defaultSpeechRate = safeRate

            // Stop active mic while speaking to avoid self-triggering recognition.
            bargeInDelayJob?.cancel()
            bargeInDelayJob = null
            if (_isListening.value) {
                teardownActiveSession()
                _isListening.value = false
            }
            retryJob?.cancel()
            retryJob = null

            if (!ttsReady) {
                if (interrupt) {
                    queuedBeforeTtsInit.clear()
                }
                queuedBeforeTtsInit.addLast(PendingSpeech(cleaned, safeRate, interrupt, onDone))
                if (!ttsInitializing) {
                    initTts()
                }
                return@launch
            }

            enqueueChunkedSpeech(cleaned, safeRate, interrupt, onDone)
        }
    }

    override fun stopSpeaking() {
        mainScope.launch {
            stopSpeakingInternal(resumeAutoListen = false)
        }
    }

    override fun release() {
        shutdown()
    }

    fun shutdown() {
        if (isReleased) return
        isReleased = true
        mainScope.launch {
            retryJob?.cancel()
            retryJob = null
            bargeInDelayJob?.cancel()
            bargeInDelayJob = null
            stopTtsPulse()
            queuedBeforeTtsInit.clear()
            pendingUtteranceCallbacks.clear()
            activeUtteranceIds.clear()

            destroyRecognizer()
            abandonAudioFocus()

            runCatching {
                textToSpeech?.stop()
                textToSpeech?.shutdown()
            }
            textToSpeech = null
            ttsReady = false

            _isListening.value = false
            _isSpeaking.value = false
            _partialTranscript.value = ""
            _voiceLevel.value = 0f
            _sessionState.value = VoiceSessionState.STOPPED
            activeOnResult = null
            activeOnError = null
            mainScope.cancel()
        }
    }

    private fun beginRecognizerSession() {
        if (isReleased || userStoppedListening || isPaused) return

        if (!isRecognitionSupported()) {
            val msg = "Speech recognition is not available on this device."
            _isListening.value = false
            _voiceLevel.value = 0f
            _lastError.value = msg
            _sessionState.value = VoiceSessionState.ERROR
            activeOnError?.invoke(msg)
            return
        }

        val hasAudioPermission = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasAudioPermission) {
            val msg = "Microphone permission is required for voice commands."
            _isListening.value = false
            _voiceLevel.value = 0f
            _lastError.value = msg
            _sessionState.value = VoiceSessionState.ERROR
            activeOnError?.invoke(msg)
            return
        }

        // Cancel any lingering session before starting fresh.
        runCatching { speechRecognizer?.cancel() }

        val recognizer = speechRecognizer ?: createRecognizer()
        if (recognizer == null) {
            val msg = "Could not initialize speech recognizer."
            _isListening.value = false
            _lastError.value = msg
            _sessionState.value = VoiceSessionState.ERROR
            activeOnError?.invoke(msg)
            return
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            if (languageFallbackAttempted) {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            } else {
                when (activeLanguage) {
                    AssistantLanguage.HINDI_IN -> {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "hi-IN")
                    }
                    AssistantLanguage.ENGLISH_IN -> {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-IN")
                    }
                    AssistantLanguage.ENGLISH_US -> {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-US")
                    }
                    AssistantLanguage.AUTO_HINGLISH -> {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-IN")
                        putStringArrayListExtra(
                            EXTRA_ADDITIONAL_LANGUAGES_KEY,
                            arrayListOf("hi-IN", "en-IN", "en-US")
                        )
                    }
                }
            }
            if (offlineFallbackAttempted) {
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            } else {
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
            }
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 950L)
        }

        _partialTranscript.value = ""
        _voiceLevel.value = 0.05f
        _lastError.value = null
        _isListening.value = true
        _sessionState.value = VoiceSessionState.LISTENING

        runCatching {
            recognizer.startListening(intent)
        }.onFailure { err ->
            _isListening.value = false
            _voiceLevel.value = 0f
            destroyRecognizer()
            handleRecognitionError(SpeechRecognizer.ERROR_CLIENT, err.message)
        }
    }

    private fun createRecognizer(): SpeechRecognizer? {
        return runCatching {
            SpeechRecognizer.createSpeechRecognizer(appContext).also { sr ->
                sr.setRecognitionListener(listener)
                speechRecognizer = sr
            }
        }.getOrNull()
    }

    private fun teardownActiveSession() {
        runCatching { speechRecognizer?.cancel() }
    }

    private fun destroyRecognizer() {
        runCatching {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        }
        speechRecognizer = null
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            if (isReleased) return
            _isListening.value = true
            _sessionState.value = VoiceSessionState.LISTENING
            _partialTranscript.value = ""
        }

        override fun onBeginningOfSpeech() {
            if (isReleased) return
            _isListening.value = true
            _sessionState.value = VoiceSessionState.LISTENING
        }

        override fun onRmsChanged(rmsdB: Float) {
            if (isReleased || !_isListening.value) return
            val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            val prev = _voiceLevel.value
            val factor = if (normalized > prev) 0.55f else 0.25f
            _voiceLevel.value = (prev + (normalized - prev) * factor).coerceIn(0f, 1f)
        }

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            if (isReleased) return
            _voiceLevel.value = 0f
            if (!userStoppedListening && !_isSpeaking.value) {
                _sessionState.value = VoiceSessionState.PROCESSING
            }
        }

        override fun onError(error: Int) {
            if (isReleased) return
            _isListening.value = false
            _voiceLevel.value = 0f
            handleRecognitionError(error, null)
        }

        override fun onResults(results: Bundle?) {
            if (isReleased) return
            _isListening.value = false
            _voiceLevel.value = 0f

            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val transcript = matches?.firstOrNull { it.isNotBlank() }?.trim().orEmpty()

            if (transcript.isNotEmpty()) {
                consecutiveErrors = 0
                languageFallbackAttempted = false
                offlineFallbackAttempted = false
                _lastError.value = null
                _partialTranscript.value = transcript
                _sessionState.value = VoiceSessionState.IDLE
                activeOnResult?.invoke(transcript)
                if (autoListenEnabled && !userStoppedListening && !isPaused && !_isSpeaking.value) {
                    scheduleAutoListenRetry(delayMs = 900L)
                }
            } else {
                handleRecognitionError(SpeechRecognizer.ERROR_NO_MATCH, null)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (isReleased) return
            val partial = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull { it.isNotBlank() }
                ?.trim()
                .orEmpty()
            if (partial.isNotEmpty()) {
                _partialTranscript.value = partial
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun handleRecognitionError(errorCode: Int, detail: String?) {
        if (userStoppedListening || isReleased || isPaused) {
            if (!_isSpeaking.value) _sessionState.value = VoiceSessionState.STOPPED
            return
        }

        val isLanguageError = errorCode == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
            errorCode == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE

        if (isLanguageError && !languageFallbackAttempted) {
            languageFallbackAttempted = true
            destroyRecognizer()
            retryJob?.cancel()
            retryJob = mainScope.launch {
                delay(250L)
                if (!isReleased && !isPaused && !userStoppedListening && !_isSpeaking.value) {
                    beginRecognizerSession()
                }
            }
            return
        }

        val isNetworkError = errorCode == SpeechRecognizer.ERROR_NETWORK ||
            errorCode == SpeechRecognizer.ERROR_NETWORK_TIMEOUT ||
            errorCode == SpeechRecognizer.ERROR_SERVER

        // Automatically try on-device offline recognition once when network STT fails.
        if (isNetworkError && !offlineFallbackAttempted) {
            offlineFallbackAttempted = true
            destroyRecognizer()
            retryJob?.cancel()
            retryJob = mainScope.launch {
                delay(200L)
                if (!isReleased && !isPaused && !userStoppedListening && !_isSpeaking.value) {
                    beginRecognizerSession()
                }
            }
            return
        }

        val isSoftTimeout = errorCode == SpeechRecognizer.ERROR_NO_MATCH ||
            errorCode == SpeechRecognizer.ERROR_SPEECH_TIMEOUT

        val needsRecreate = errorCode == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
            errorCode == SpeechRecognizer.ERROR_CLIENT ||
            errorCode == SpeechRecognizer.ERROR_AUDIO ||
            errorCode == SpeechRecognizer.ERROR_SERVER ||
            errorCode == SpeechRecognizer.ERROR_NETWORK_TIMEOUT

        val isFatal = errorCode == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ||
            isLanguageError

        if (needsRecreate) {
            destroyRecognizer()
        }

        val message = detail ?: errorMessageFor(errorCode)
        _lastError.value = message
        _sessionState.value = if (isSoftTimeout) VoiceSessionState.IDLE else VoiceSessionState.ERROR

        if (!isSoftTimeout) {
            activeOnError?.invoke(message)
        } else if (!autoListenEnabled) {
            activeOnError?.invoke(message)
        }

        if (!autoListenEnabled || isFatal || _isSpeaking.value || isPaused) {
            return
        }

        consecutiveErrors += 1
        if (consecutiveErrors > MAX_AUTO_LISTEN_RETRIES) {
            _sessionState.value = VoiceSessionState.STOPPED
            return
        }

        val baseDelay = when {
            isSoftTimeout -> 850L
            errorCode == SpeechRecognizer.ERROR_AUDIO -> 1200L
            needsRecreate -> 1400L
            isNetworkError -> 2200L
            else -> 1600L
        }
        val multiplier = 1L shl (consecutiveErrors - 1).coerceAtMost(3)
        val backoffMs = (baseDelay * multiplier).coerceAtMost(MAX_BACKOFF_MS)
        scheduleAutoListenRetry(backoffMs)
    }

    private fun scheduleAutoListenRetry(delayMs: Long) {
        if (isPaused || !autoListenEnabled || userStoppedListening || isReleased) return
        retryJob?.cancel()
        retryJob = mainScope.launch {
            delay(delayMs)
            if (!isReleased && !isPaused && autoListenEnabled && !userStoppedListening && !_isSpeaking.value && !_isListening.value) {
                beginRecognizerSession()
            }
        }
    }

    private fun initTts() {
        if (isReleased || ttsInitializing) return
        ttsInitializing = true
        runCatching {
            textToSpeech = TextToSpeech(appContext) { status ->
                mainScope.launch {
                    ttsInitializing = false
                    if (isReleased) {
                        runCatching { textToSpeech?.shutdown() }
                        textToSpeech = null
                        return@launch
                    }
                    if (status == TextToSpeech.SUCCESS) {
                        val engine = textToSpeech
                        if (engine != null) {
                            configureTtsLanguage(engine)
                            engine.setSpeechRate(defaultSpeechRate)
                            engine.setOnUtteranceProgressListener(ttsListener)
                            ttsReady = true
                            flushPreInitQueue()
                        }
                    } else {
                        ttsReady = false
                        val pending = queuedBeforeTtsInit.toList()
                        queuedBeforeTtsInit.clear()
                        pending.forEach { it.onDone?.invoke() }
                    }
                }
            }
        }.onFailure {
            ttsInitializing = false
            ttsReady = false
            val pending = queuedBeforeTtsInit.toList()
            queuedBeforeTtsInit.clear()
            pending.forEach { it.onDone?.invoke() }
        }
    }

    private fun configureTtsLanguage(engine: TextToSpeech) {
        val preferred = Locale.forLanguageTag(activeLanguage.ttsLocale)
        applyTtsLocale(engine, preferred)
    }

    private fun detectChunkLocale(chunk: String): Locale {
        val hasDevanagari = chunk.any { it in '\u0900'..'\u097F' }
        return if (hasDevanagari) {
            Locale.forLanguageTag("hi-IN")
        } else {
            Locale.forLanguageTag(activeLanguage.ttsLocale)
        }
    }

    private fun applyTtsLocale(engine: TextToSpeech, desired: Locale) {
        val tag = desired.toLanguageTag()
        if (lastTtsLocaleTag == tag) return

        val fallbacks = listOf(
            desired,
            Locale.forLanguageTag("en-IN"),
            Locale.US
        ).distinctBy { it.toLanguageTag() }

        for (candidate in fallbacks) {
            val result = runCatching { engine.setLanguage(candidate) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            if (result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED) {
                lastTtsLocaleTag = candidate.toLanguageTag()
                return
            }
        }
        lastTtsLocaleTag = null
    }

    private fun flushPreInitQueue() {
        while (queuedBeforeTtsInit.isNotEmpty() && ttsReady && !isReleased) {
            val item = queuedBeforeTtsInit.removeFirst()
            enqueueChunkedSpeech(item.text, item.rate, item.interrupt, item.onDone)
        }
    }

    private fun enqueueChunkedSpeech(
        text: String,
        rate: Float,
        interrupt: Boolean,
        onDone: (() -> Unit)?
    ) {
        val engine = textToSpeech ?: run {
            onDone?.invoke()
            return
        }
        val chunks = splitIntoChunks(text)
        if (chunks.isEmpty()) {
            onDone?.invoke()
            return
        }

        if (interrupt) {
            activeUtteranceIds.clear()
            pendingUtteranceCallbacks.clear()
        }

        runCatching { engine.setSpeechRate(rate) }

        var lastQueuedUtteranceId: String? = null
        chunks.forEachIndexed { index, chunk ->
            val utteranceId = "ansu_${UUID.randomUUID()}"
            val isFirst = index == 0
            val queueMode = if (isFirst && interrupt) {
                TextToSpeech.QUEUE_FLUSH
            } else {
                TextToSpeech.QUEUE_ADD
            }

            // Switch voice cleanly between Hindi (Devanagari) and English/Hinglish per chunk.
            applyTtsLocale(engine, detectChunkLocale(chunk))

            activeUtteranceIds.add(utteranceId)

            val status = runCatching {
                engine.speak(chunk, queueMode, null, utteranceId)
            }.getOrDefault(TextToSpeech.ERROR)

            if (status == TextToSpeech.SUCCESS) {
                lastQueuedUtteranceId = utteranceId
            } else {
                activeUtteranceIds.remove(utteranceId)
            }
        }

        if (lastQueuedUtteranceId != null) {
            if (onDone != null) {
                pendingUtteranceCallbacks[lastQueuedUtteranceId] = onDone
            }
            requestTtsAudioFocus()
            _isSpeaking.value = true
            _sessionState.value = VoiceSessionState.SPEAKING
            startTtsPulse()
        } else {
            abandonAudioFocus()
            _isSpeaking.value = false
            _sessionState.value = VoiceSessionState.ERROR
            _lastError.value = "Text-to-speech could not speak this reply."
            stopTtsPulse()
            onDone?.invoke()
        }
    }

    private fun stopSpeakingInternal(resumeAutoListen: Boolean) {
        activeUtteranceIds.clear()
        pendingUtteranceCallbacks.clear()
        queuedBeforeTtsInit.clear()
        runCatching { textToSpeech?.stop() }
        abandonAudioFocus()
        stopTtsPulse()
        _isSpeaking.value = false
        if (!_isListening.value && _sessionState.value == VoiceSessionState.SPEAKING) {
            _sessionState.value = VoiceSessionState.STOPPED
        }
        if (resumeAutoListen && autoListenEnabled && !userStoppedListening && !isPaused && !isReleased) {
            scheduleAutoListenRetry(delayMs = 500L)
        }
    }

    private fun requestTtsAudioFocus() {
        val am = audioManager ?: return
        runCatching {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener { change ->
                    if (change == AudioManager.AUDIOFOCUS_LOSS ||
                        change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                    ) {
                        mainScope.launch { stopSpeakingInternal(resumeAutoListen = false) }
                    }
                }
                .build()
            activeFocusRequest = req
            am.requestAudioFocus(req)
        }
    }

    private fun abandonAudioFocus() {
        val req = activeFocusRequest ?: return
        activeFocusRequest = null
        runCatching { audioManager?.abandonAudioFocusRequest(req) }
    }

    private val ttsListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            mainScope.launch {
                if (isReleased) return@launch
                _isSpeaking.value = true
                _sessionState.value = VoiceSessionState.SPEAKING
                startTtsPulse()
            }
        }

        override fun onDone(utteranceId: String?) {
            handleUtteranceFinished(utteranceId)
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            handleUtteranceFinished(utteranceId)
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            handleUtteranceFinished(utteranceId)
        }
    }

    private fun handleUtteranceFinished(utteranceId: String?) {
        mainScope.launch {
            if (utteranceId != null) {
                activeUtteranceIds.remove(utteranceId)
                pendingUtteranceCallbacks.remove(utteranceId)?.invoke()
            }
            if (activeUtteranceIds.isEmpty()) {
                abandonAudioFocus()
                _isSpeaking.value = false
                if (!_isListening.value && _sessionState.value == VoiceSessionState.SPEAKING) {
                    _sessionState.value = VoiceSessionState.IDLE
                }
                stopTtsPulse()
                if (!isReleased && !isPaused && autoListenEnabled && !userStoppedListening && activeOnResult != null) {
                    scheduleAutoListenRetry(delayMs = 650L)
                }
            }
        }
    }

    private fun startTtsPulse() {
        if (ttsPulseJob?.isActive == true) return
        ttsPulseJob = mainScope.launch {
            var phase = 0.0
            while (isActive && _isSpeaking.value && !isReleased) {
                val primary = abs(sin(phase))
                val secondary = abs(sin(phase * 2.3 + 0.7))
                val level = (0.18f + (primary * 0.36f + secondary * 0.24f)).toFloat().coerceIn(0.12f, 0.82f)
                _voiceLevel.value = level
                phase += 0.32
                delay(50L)
            }
            if (!_isListening.value) {
                _voiceLevel.value = 0f
            }
        }
    }

    private fun stopTtsPulse() {
        ttsPulseJob?.cancel()
        ttsPulseJob = null
        if (!_isListening.value) {
            _voiceLevel.value = 0f
        }
    }

    private fun sanitizeForSpeech(raw: String): String {
        return raw
            .replace(Regex("```[\\s\\S]*?```"), " code block omitted ")
            .replace(Regex("[*_`#~>]+"), " ")
            .replace(Regex("\\[(.*?)]\\((.*?)\\)"), "$1")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun splitIntoChunks(text: String, maxChunkChars: Int = 220): List<String> {
        val sentences = text.split(Regex("(?<=[.!?।])\\s+|\\n+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val chunks = mutableListOf<String>()
        for (sentence in sentences) {
            if (sentence.length <= maxChunkChars) {
                chunks.add(sentence)
            } else {
                val words = sentence.split(" ")
                val current = StringBuilder()
                for (word in words) {
                    if (current.isNotEmpty() && current.length + word.length + 1 > maxChunkChars) {
                        chunks.add(current.toString())
                        current.clear()
                    }
                    if (current.isNotEmpty()) current.append(' ')
                    current.append(word)
                }
                if (current.isNotEmpty()) chunks.add(current.toString())
            }
        }
        return chunks
    }

    private fun errorMessageFor(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_AUDIO -> "Audio recording error."
        SpeechRecognizer.ERROR_CLIENT -> "Speech client error."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission denied."
        SpeechRecognizer.ERROR_NETWORK -> "Network error during speech recognition."
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech network request timed out."
        SpeechRecognizer.ERROR_NO_MATCH -> "Didn't catch that. Try again."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer is busy."
        SpeechRecognizer.ERROR_SERVER -> "Speech service error."
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected."
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "Selected language is not supported."
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "Speech language pack unavailable."
        else -> "Speech recognition error ($code)."
    }

    companion object {
        private const val MAX_AUTO_LISTEN_RETRIES = 6
        private const val MAX_BACKOFF_MS = 8000L
        private const val BARGE_IN_ECHO_GUARD_MS = 120L
        private const val EXTRA_ADDITIONAL_LANGUAGES_KEY =
            "android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES"
    }
}

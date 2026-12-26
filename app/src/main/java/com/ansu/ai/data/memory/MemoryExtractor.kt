package com.ansu.ai.data.memory

import com.ansu.ai.core.model.MemoryItem
import java.util.Locale
import java.util.UUID

/**
 * Zero-API-key heuristic memory extractor and offline relevance scorer.
 *
 * Detects explicit memory directives and personal facts/preferences from user messages
 * and ranks stored [MemoryItem] entries using token overlap, exact/prefix matching,
 * recency decay, and a pinned boost.
 */
object MemoryExtractor {

    private const val MILLIS_PER_DAY = 86_400_000.0
    private const val MAX_TAGS = 8
    private const val MAX_CONTENT_LENGTH = 280
    private const val MIN_VALUE_LENGTH = 2

    private const val WEIGHT_EXACT_CONTENT_TOKEN = 1.0
    private const val WEIGHT_EXACT_META_TOKEN = 0.8
    private const val WEIGHT_PREFIX_TOKEN = 0.5
    private const val WEIGHT_OVERLAP_SCALE = 2.0
    private const val BONUS_EXACT_PHRASE = 0.5
    private const val BOOST_RECENCY_MAX = 0.25
    private const val RECENCY_HALF_LIFE_DAYS = 14.0
    private const val BOOST_PINNED = 0.35

    private val NON_ALPHANUMERIC_REGEX = Regex("[^\\p{L}\\p{M}\\p{N}]+")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val TRAILING_PUNCT_REGEX = Regex("[.!?,;:।॥\\s\"']+$")
    private val LEADING_FILLER_REGEX = Regex(
        """^(?:(?:hey|hi|ok|okay)\s+(?:ansu[,!]?\s+)?|ansu[,!]?\s+|(?:are|sun[oa]?)\s+ansu[,!]?\s+|अरे\s+अंशु[,!]?\s+|अंशु[,!]?\s+|please\s+|kripaya\s+|कृपया\s+|also[,!]?\s+|aur[,!]?\s+|और[,!]?\s+|btw[,!]?\s+|by\s+the\s+way[,!]?\s+|actually[,!]?\s+|just\s+so\s+you\s+know[,!]?\s+|fyi[,!]?\s+|can\s+you\s+(?:please\s+)?|could\s+you\s+(?:please\s+)?|would\s+you\s+(?:please\s+)?|will\s+you\s+(?:please\s+)?)+""",
        RegexOption.IGNORE_CASE
    )
    private val CLAUSE_SPLIT_REGEX = Regex(
        """(?<=[.!?;\n।॥])\s+|\n+|,\s+(?:and|aur|और)\s+(?=(?:i(?:'m|\s+am|\s+prefer|\s+live|\s+work|\s+speak|\s+like|\s+love|\s+dislike|\s+hate)\b|my\b|call\s+me\b|remember\b|don't\s+forget\b|dont\s+forget\b|do\s+not\s+forget\b|note\s+that\b|keep\s+in\s+mind\b|main?\b|mera\b|meri\b|mujhe\b|yaad\b|bhool(?:na|o|iye)\b|मैं|मेरा|मेरी|मुझे|याद|भूलना))""",
        RegexOption.IGNORE_CASE
    )

    private val IGNORED_CALL_ME_VALUES = setOf(
        "back", "later", "tomorrow", "tonight", "soon", "now", "when", "if",
        "at", "on", "in", "maybe", "here", "there", "please", "again", "next",
        "wapas", "baad", "kal", "abhi", "वापस", "बाद", "कल", "अभी"
    )

    private val INTERROGATIVE_VALUES = setOf(
        "kya", "kon", "kaun", "kahan", "kaha", "kidhar", "kaise", "kyun", "kab",
        "क्या", "कौन", "कहाँ", "कहा", "किधर", "कैसे", "क्यों", "कब"
    )

    private val STOPWORDS = setOf(
        "a", "an", "and", "are", "as", "at", "be", "been", "being", "but", "by",
        "can", "could", "did", "do", "does", "for", "from", "had", "has", "have",
        "he", "her", "here", "him", "his", "how", "i", "if", "in", "into", "is",
        "it", "its", "just", "me", "my", "no", "not", "of", "on", "or", "our",
        "she", "should", "so", "some", "that", "the", "their", "them", "then",
        "there", "these", "they", "this", "to", "too", "up", "us", "very", "was",
        "we", "were", "what", "when", "where", "which", "who", "will", "with",
        "would", "you", "your", "user", "users", "remember", "forget", "note",
        "please", "ansu", "hey", "ok", "okay", "also", "keep", "mind",
        "hai", "hun", "hoon", "hu", "mein", "me", "ki", "ka", "ke", "ko", "se",
        "main", "mera", "meri", "mere", "mujhe", "yaad", "rakho", "rakhna",
        "bhoolna", "mat", "bahut", "aur",
        "है", "हूँ", "हूं", "में", "कि", "का", "की", "के", "को", "से",
        "मैं", "मेरा", "मेरी", "मेरे", "मुझे", "याद", "रखो", "रखना",
        "भूलना", "मत", "बहुत", "और"
    )

    private data class ExtractionRule(
        val regex: Regex,
        val defaultCategory: String,
        val inferCategory: Boolean = false,
        val isExplicitDirective: Boolean = false,
        val formatContent: (MatchResult) -> String,
        val extraValidator: (String) -> Boolean = { true }
    )

    private val rules: List<ExtractionRule> = listOf(
        ExtractionRule(
            regex = Regex("""^remember\s+(?:that|this:?)\s+(.+)$""", RegexOption.IGNORE_CASE),
            defaultCategory = "general",
            inferCategory = true,
            isExplicitDirective = true,
            formatContent = { cleanValue(it.groupValues[1]) }
        ),
        ExtractionRule(
            regex = Regex("""^remember\s+to\s+(.+)$""", RegexOption.IGNORE_CASE),
            defaultCategory = "reminder",
            inferCategory = false,
            isExplicitDirective = true,
            formatContent = { cleanValue(it.groupValues[1]) }
        ),
        ExtractionRule(
            regex = Regex("""^remember\s+(my\s+.+)$""", RegexOption.IGNORE_CASE),
            defaultCategory = "general",
            inferCategory = true,
            isExplicitDirective = true,
            formatContent = { cleanValue(it.groupValues[1]) }
        ),
        ExtractionRule(
            regex = Regex("""^(?:don't|dont|do\s+not)\s+forget\s+(?:that\s+|to\s+)?(.+)$""", RegexOption.IGNORE_CASE),
            defaultCategory = "reminder",
            inferCategory = true,
            isExplicitDirective = true,
            formatContent = { cleanValue(it.groupValues[1]) }
        ),
        ExtractionRule(
            regex = Regex("""^(?:note\s+that|keep\s+in\s+mind\s+(?:that\s+)?)\s*(.+)$""", RegexOption.IGNORE_CASE),
            defaultCategory = "general",
            inferCategory = true,
            isExplicitDirective = true,
            formatContent = { cleanValue(it.groupValues[1]) }
        ),
        ExtractionRule(
            regex = Regex("""^my\s+name\s+is\s+(.+)$""", RegexOption.IGNORE_CASE),
            defaultCategory = "identity",
            formatContent = { "User's name is ${cleanValue(it.groupValues[1])}" }
        ),
        ExtractionRule(
            regex = Regex("""^call\s+me\s+(.+)$""", RegexOption.IGNORE_CASE),
            defaultCategory = "identity",
            formatContent = { "User prefers to be called ${cleanValue(it.groupValues[1])}" },
            extraValidator = { raw ->
                val firstWord = raw.lowercase(Locale.ROOT).split(WHITESPACE_REGEX).firstOrNull().orEmpty()
                firstWord.isNotBlank() && firstWord !in IGNORED_CALL_ME_VALUES
            }
        ),
        ExtractionRule(
            regex = Regex("""^my\s+favou?rite\s+([a-z0-9\s-]{2,30}?)\s+is\s+(.+)$""", RegexOption.IGNORE_CASE),
            defaultCategory = "preference",
            formatContent = {
                val subject = cleanValue(it.groupValues[1])
                val value = cleanValue(it.groupValues[2])
                "User's favorite $subject is $value"
            }
        ),
        ExtractionRule(
            regex = Regex("""^i\s+prefer\s+(.+)$""", RegexOption.IGNORE_CASE),
            defaultCategory = "preference",
            formatContent = { "User prefers ${cleanValue(it.groupValues[1])}" }
        ),
        ExtractionRule(
            regex = Regex("""^i\s+(?:really\s+)?(like|love)\s+(.+)$""", RegexOption.IGNORE_CASE),
            defaultCategory = "preference",
            formatContent = {
                val verb = if (it.groupValues[1].equals("love", ignoreCase = true)) "loves" else "likes"
                "User $verb ${cleanValue(it.groupValues[2])}"
            }
        ),
        ExtractionRule(
            regex = Regex("""^i\s+(?:really\s+)?(dislike|hate)\s+(.+)$""", RegexOption.IGNORE_CASE),
            defaultCategory = "preference",
            formatContent = {
                val verb = if (it.groupValues[1].equals("hate", ignoreCase = true)) "hates" else "dislikes"
                "User $verb ${cleanValue(it.groupValues[2])}"
            }
        ),
        ExtractionRule(
            regex = Regex("""^i\s+(?:currently\s+)?(?:live|reside)\s+in\s+(.+)$""", RegexOption.IGNORE_CASE),
            defaultCategory = "location",
            formatContent = { "User lives in ${cleanValue(it.groupValues[1])}" }
        ),
        ExtractionRule(
            regex = Regex("""^(?:i'm|i\s+am)\s+(?:based|located)\s+in\s+(.+)$""", RegexOption.IGNORE_CASE),
            defaultCategory = "location",
            formatContent = { "User is based in ${cleanValue(it.groupValues[1])}" }
        ),
        ExtractionRule(
            regex = Regex("""^(?:i'm|i\s+am)\s+from\s+(.+)$""", RegexOption.IGNORE_CASE),
            defaultCategory = "location",
            formatContent = { "User is from ${cleanValue(it.groupValues[1])}" }
        ),
        ExtractionRule(
            regex = Regex("""^(?:i'm|i\s+am)\s+allergic\s+to\s+(.+)$""", RegexOption.IGNORE_CASE),
            defaultCategory = "health",
            formatContent = { "User is allergic to ${cleanValue(it.groupValues[1])}" }
        ),
        ExtractionRule(
            regex = Regex("""^i\s+work\s+(as|at)\s+(.+)$""", RegexOption.IGNORE_CASE),
            defaultCategory = "identity",
            formatContent = { "User works ${it.groupValues[1].lowercase(Locale.ROOT)} ${cleanValue(it.groupValues[2])}" }
        ),
        ExtractionRule(
            regex = Regex("""^i\s+speak\s+(.+)$""", RegexOption.IGNORE_CASE),
            defaultCategory = "identity",
            formatContent = { "User speaks ${cleanValue(it.groupValues[1])}" }
        ),
        ExtractionRule(
            regex = Regex("""^my\s+time\s?zone\s+is\s+(.+)$""", RegexOption.IGNORE_CASE),
            defaultCategory = "identity",
            formatContent = { "User's timezone is ${cleanValue(it.groupValues[1])}" }
        ),
        ExtractionRule(
            regex = Regex("""^my\s+email\s+(?:address\s+)?is\s+(\S+@\S+)$""", RegexOption.IGNORE_CASE),
            defaultCategory = "identity",
            formatContent = { "User's email is ${cleanValue(it.groupValues[1])}" }
        ),
        ExtractionRule(
            regex = Regex("""^my\s+birthday\s+is\s+(.+)$""", RegexOption.IGNORE_CASE),
            defaultCategory = "identity",
            formatContent = { "User's birthday is ${cleanValue(it.groupValues[1])}" }
        ),
        // --- Hinglish & Devanagari Hindi rules ---
        ExtractionRule(
            regex = Regex("""^(?:yaad\s+rakh(?:o|na|iye)|yaad\s+rahe)\s+(?:ki\s+)?(.+)$""", RegexOption.IGNORE_CASE),
            defaultCategory = "general",
            inferCategory = true,
            isExplicitDirective = true,
            formatContent = { cleanValue(it.groupValues[1]) }
        ),
        ExtractionRule(
            regex = Regex("""^(?:bhool(?:na|o|iye)\s+mat|mat\s+bhool(?:na|o|iye))\s+(?:ki\s+)?(.+)$""", RegexOption.IGNORE_CASE),
            defaultCategory = "reminder",
            inferCategory = true,
            isExplicitDirective = true,
            formatContent = { cleanValue(it.groupValues[1]) }
        ),
        ExtractionRule(
            regex = Regex("""^याद\s+(?:रखो|रखना|रखिए|रहे)\s*(?:कि\s+)?(.+)$"""),
            defaultCategory = "general",
            inferCategory = true,
            isExplicitDirective = true,
            formatContent = { cleanValue(it.groupValues[1]) }
        ),
        ExtractionRule(
            regex = Regex("""^(?:भूलना\s+मत|मत\s+भूलना)\s*(?:कि\s+)?(.+)$"""),
            defaultCategory = "reminder",
            inferCategory = true,
            isExplicitDirective = true,
            formatContent = { cleanValue(it.groupValues[1]) }
        ),
        ExtractionRule(
            regex = Regex("""^mera\s+naam\s+(.+?)\s+hai$""", RegexOption.IGNORE_CASE),
            defaultCategory = "identity",
            formatContent = { "User's name is ${cleanValue(it.groupValues[1])}" },
            extraValidator = { !isInterrogative(it) }
        ),
        ExtractionRule(
            regex = Regex("""^मेरा\s+नाम\s+(.+?)\s+है$"""),
            defaultCategory = "identity",
            formatContent = { "User's name is ${cleanValue(it.groupValues[1])}" },
            extraValidator = { !isInterrogative(it) }
        ),
        ExtractionRule(
            regex = Regex("""^mujhe\s+(.+?)\s+(?:keh\s*kar\s+)?(?:bulao|bulana|bulaiye|kaho)$""", RegexOption.IGNORE_CASE),
            defaultCategory = "identity",
            formatContent = { "User prefers to be called ${cleanValue(it.groupValues[1])}" },
            extraValidator = { raw ->
                val firstWord = raw.lowercase(Locale.ROOT).split(WHITESPACE_REGEX).firstOrNull().orEmpty()
                firstWord.isNotBlank() && firstWord !in IGNORED_CALL_ME_VALUES && firstWord !in INTERROGATIVE_VALUES
            }
        ),
        ExtractionRule(
            regex = Regex("""^मुझे\s+(.+?)\s+(?:कहकर\s+)?(?:बुलाओ|बुलाना|बुलाइए|कहो)$"""),
            defaultCategory = "identity",
            formatContent = { "User prefers to be called ${cleanValue(it.groupValues[1])}" },
            extraValidator = { raw ->
                val firstWord = raw.split(WHITESPACE_REGEX).firstOrNull().orEmpty()
                firstWord.isNotBlank() && firstWord !in IGNORED_CALL_ME_VALUES && firstWord !in INTERROGATIVE_VALUES
            }
        ),
        ExtractionRule(
            regex = Regex("""^mera\s+favou?rite\s+([\p{L}\p{M}\p{N}-]{2,30})\s+(.+?)\s+hai$""", RegexOption.IGNORE_CASE),
            defaultCategory = "preference",
            formatContent = {
                val subject = cleanValue(it.groupValues[1])
                val value = cleanValue(it.groupValues[2])
                "User's favorite $subject is $value"
            },
            extraValidator = { !isInterrogative(it) }
        ),
        ExtractionRule(
            regex = Regex("""^mujhe\s+(.+?)\s+pasand\s+nahi(?:\s+hai)?$""", RegexOption.IGNORE_CASE),
            defaultCategory = "preference",
            formatContent = { "User dislikes ${cleanValue(it.groupValues[1])}" },
            extraValidator = { !isInterrogative(it) }
        ),
        ExtractionRule(
            regex = Regex("""^mujhe\s+(.+?)\s+(?:bahut\s+)?pasand\s+hai$""", RegexOption.IGNORE_CASE),
            defaultCategory = "preference",
            formatContent = { "User likes ${cleanValue(it.groupValues[1])}" },
            extraValidator = { !isInterrogative(it) }
        ),
        ExtractionRule(
            regex = Regex("""^मुझे\s+(.+?)\s+पसंद\s+नहीं(?:\s+है)?$"""),
            defaultCategory = "preference",
            formatContent = { "User dislikes ${cleanValue(it.groupValues[1])}" },
            extraValidator = { !isInterrogative(it) }
        ),
        ExtractionRule(
            regex = Regex("""^मुझे\s+(.+?)\s+(?:बहुत\s+)?पसंद\s+है$"""),
            defaultCategory = "preference",
            formatContent = { "User likes ${cleanValue(it.groupValues[1])}" },
            extraValidator = { !isInterrogative(it) }
        ),
        ExtractionRule(
            regex = Regex("""^main?\s+(.+?)\s+mei?n?\s+(?:rehta|rehti|rahta|rahti)\s+(?:hu|hun|hoon)$""", RegexOption.IGNORE_CASE),
            defaultCategory = "location",
            formatContent = { "User lives in ${cleanValue(it.groupValues[1])}" },
            extraValidator = { !isInterrogative(it) }
        ),
        ExtractionRule(
            regex = Regex("""^मैं\s+(.+?)\s+में\s+(?:रहता|रहती)\s+(?:हूँ|हूं)$"""),
            defaultCategory = "location",
            formatContent = { "User lives in ${cleanValue(it.groupValues[1])}" },
            extraValidator = { !isInterrogative(it) }
        )
    )

    /**
     * Extracts structured [MemoryItem] candidates from raw user input.
     * Returns an empty list if no memorable facts, preferences, or directives are detected.
     */
    fun extract(
        text: String,
        nowMs: Long = System.currentTimeMillis()
    ): List<MemoryItem> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()

        val candidates = mutableListOf<MemoryItem>()
        val seenKeys = mutableSetOf<String>()

        for (rawClause in CLAUSE_SPLIT_REGEX.split(trimmed)) {
            val clause = rawClause.trim()
            if (clause.length < 4) continue

            val isQuestion = clause.endsWith("?")
            val normalizedClause = stripLeadingFillers(clause)
            val cleanedClause = cleanValue(normalizedClause)
            if (cleanedClause.length < 4) continue

            for (rule in rules) {
                // Skip questions unless the user politely phrased an explicit directive
                // like "Can you remember that I prefer dark mode?"
                if (isQuestion && !rule.isExplicitDirective) continue

                val match = rule.regex.matchEntire(cleanedClause) ?: continue
                val primaryCaptured = cleanValue(match.groupValues.last())
                if (primaryCaptured.length < MIN_VALUE_LENGTH) continue
                if (!rule.extraValidator(primaryCaptured)) continue

                val content = rule.formatContent(match).take(MAX_CONTENT_LENGTH).trim()
                if (content.length < MIN_VALUE_LENGTH) continue

                val dedupeKey = content.lowercase(Locale.ROOT).replace(WHITESPACE_REGEX, " ")
                if (!seenKeys.add(dedupeKey)) break

                val category = if (rule.inferCategory) {
                    inferCategory(primaryCaptured, rule.defaultCategory)
                } else {
                    rule.defaultCategory
                }

                val tags = buildTags(category = category, content = content)
                candidates += MemoryItem(
                    id = UUID.randomUUID().toString(),
                    category = category,
                    content = content,
                    tags = tags,
                    pinned = false,
                    createdAtMs = nowMs,
                    updatedAtMs = nowMs
                )
                break
            }
        }

        return candidates
    }

    /**
     * Scores how relevant [item] is to [query] using token overlap, exact/prefix matching,
     * recency decay, and a pinned boost.
     */
    fun scoreRelevance(
        query: String,
        item: MemoryItem,
        nowMs: Long = System.currentTimeMillis()
    ): Double {
        val ageMs = (nowMs - item.updatedAtMs).coerceAtLeast(0L)
        val ageDays = ageMs / MILLIS_PER_DAY
        val recencyBoost = BOOST_RECENCY_MAX / (1.0 + ageDays / RECENCY_HALF_LIFE_DAYS)
        val pinnedBoost = if (item.pinned) BOOST_PINNED else 0.0

        val normalizedQuery = query.trim().lowercase(Locale.ROOT).replace(WHITESPACE_REGEX, " ")
        if (normalizedQuery.isEmpty()) {
            return pinnedBoost + recencyBoost
        }

        val queryTokens = tokenizeQuery(normalizedQuery)
        if (queryTokens.isEmpty()) {
            return pinnedBoost + recencyBoost
        }

        val contentTokens = tokenize(item.content, dropStopwords = false).toSet()
        val metaTokens = buildSet {
            addAll(tokenize(item.category, dropStopwords = false))
            item.tags.forEach { addAll(tokenize(it, dropStopwords = false)) }
        }
        val allItemTokens = contentTokens + metaTokens

        var overlapScore = 0.0
        for (q in queryTokens) {
            when {
                q in contentTokens -> overlapScore += WEIGHT_EXACT_CONTENT_TOKEN
                q in metaTokens -> overlapScore += WEIGHT_EXACT_META_TOKEN
                q.length >= 3 && allItemTokens.any {
                    it.startsWith(q) || (it.length >= 4 && q.startsWith(it))
                } -> overlapScore += WEIGHT_PREFIX_TOKEN
            }
        }

        val normalizedOverlap = overlapScore / queryTokens.size.toDouble()
        val exactPhraseBonus = if (
            normalizedQuery.length >= 3 &&
            item.content.lowercase(Locale.ROOT).contains(normalizedQuery)
        ) {
            BONUS_EXACT_PHRASE
        } else {
            0.0
        }

        return (normalizedOverlap * WEIGHT_OVERLAP_SCALE) + exactPhraseBonus + pinnedBoost + recencyBoost
    }

    /**
     * Returns true if [query] is blank or shares at least one exact, prefix, or substring match
     * with [item]'s content, category, or tags.
     */
    fun hasLexicalMatch(query: String, item: MemoryItem): Boolean {
        val normalizedQuery = query.trim().lowercase(Locale.ROOT).replace(WHITESPACE_REGEX, " ")
        if (normalizedQuery.isEmpty()) return true

        val lowerContent = item.content.lowercase(Locale.ROOT)
        if (normalizedQuery.length >= 2 && lowerContent.contains(normalizedQuery)) return true
        if (item.category.lowercase(Locale.ROOT).contains(normalizedQuery)) return true
        if (item.tags.any { it.lowercase(Locale.ROOT).contains(normalizedQuery) }) return true

        val queryTokens = tokenizeQuery(normalizedQuery)
        if (queryTokens.isEmpty()) return false

        val allItemTokens = buildSet {
            addAll(tokenize(item.content, dropStopwords = false))
            addAll(tokenize(item.category, dropStopwords = false))
            item.tags.forEach { addAll(tokenize(it, dropStopwords = false)) }
        }

        return queryTokens.any { q ->
            q in allItemTokens ||
                (q.length >= 3 && allItemTokens.any {
                    it.startsWith(q) || (it.length >= 4 && q.startsWith(it))
                })
        }
    }

    /**
     * Ranks [items] against [query] and returns up to [limit] entries.
     * When [requireMatch] is true and [query] is non-blank, unrelated items are excluded.
     */
    fun rankRelevant(
        query: String,
        items: List<MemoryItem>,
        limit: Int = 10,
        nowMs: Long = System.currentTimeMillis(),
        requireMatch: Boolean = true
    ): List<MemoryItem> {
        if (limit <= 0 || items.isEmpty()) return emptyList()

        val filtered = if (requireMatch && query.isNotBlank()) {
            items.filter { hasLexicalMatch(query, it) }
        } else {
            items
        }

        return filtered
            .sortedWith(
                compareByDescending<MemoryItem> { scoreRelevance(query, it, nowMs) }
                    .thenByDescending { it.pinned }
                    .thenByDescending { it.updatedAtMs }
            )
            .take(limit)
    }

    /**
     * Formats memories into compact bullet lines suitable for LLM system prompt injection.
     */
    fun formatForPrompt(items: List<MemoryItem>): String {
        if (items.isEmpty()) return ""
        return items.joinToString(separator = "\n") { item ->
            val pinMarker = if (item.pinned) "[pinned] " else ""
            "- $pinMarker(${item.category}) ${item.content}"
        }
    }

    private fun stripLeadingFillers(clause: String): String {
        var current = clause.trim()
        var previous: String
        do {
            previous = current
            current = current.replace(LEADING_FILLER_REGEX, "").trim()
        } while (current != previous && current.isNotEmpty())
        return current
    }

    private fun cleanValue(raw: String): String {
        return raw
            .trim()
            .replace(WHITESPACE_REGEX, " ")
            .replace(TRAILING_PUNCT_REGEX, "")
            .trim('"', '\'', ' ', '\t')
    }

    private fun isInterrogative(value: String): Boolean {
        val tokens = value.trim().lowercase(Locale.ROOT).split(WHITESPACE_REGEX)
        return tokens.size == 1 && tokens.first() in INTERROGATIVE_VALUES
    }

    private fun inferCategory(content: String, fallback: String): String {
        val lower = content.lowercase(Locale.ROOT)
        return when {
            containsAny(
                lower,
                "allergic", "allergy", "asthma", "diabetes", "medication", "doctor", "vegetarian", "vegan",
                "shakahari", "शाकाहारी", "एलर्जी", "दवा"
            ) -> "health"
            containsAny(
                lower,
                "prefer", "favorite", "favourite", "like ", "love ", "hate ", "dislike", "dark mode", "light mode",
                "pasand", "पसंद", "नापसंद"
            ) -> "preference"
            containsAny(
                lower,
                "live in", "lives in", "based in", "located in", "moved to", "from ",
                "rehta", "rehti", "rahta", "rahti", "mein reht", "रहता", "रहती", "में रहता", "में रहती"
            ) -> "location"
            containsAny(
                lower,
                "name is", "call me", "birthday", "born ", "work as", "work at", "timezone", "time zone", "email", "speak ",
                "mera naam", "मेरा नाम", "bulao", "बुलाओ", "janamdin", "जन्मदिन", "kaam karta", "kaam karti"
            ) -> "identity"
            containsAny(
                lower,
                "deadline", "meeting", "flight", "appointment", "expires", "expiry", "due ", "tomorrow", "schedule", "remind",
                "kal ", "कल ", "yaad", "bhool", "याद", "भूल", "बजे", "मीटिंग"
            ) -> "reminder"
            else -> fallback
        }
    }

    private fun containsAny(text: String, vararg keywords: String): Boolean {
        return keywords.any { text.contains(it) }
    }

    private fun buildTags(category: String, content: String): List<String> {
        val keywords = tokenize(content, dropStopwords = true)
            .filter { it.length >= 3 }
        return (listOf(category.lowercase(Locale.ROOT)) + keywords)
            .distinct()
            .take(MAX_TAGS)
    }

    private fun tokenizeQuery(normalizedQuery: String): List<String> {
        val withoutStopwords = tokenize(normalizedQuery, dropStopwords = true)
        return withoutStopwords.ifEmpty { tokenize(normalizedQuery, dropStopwords = false) }
    }

    internal fun tokenize(text: String, dropStopwords: Boolean): List<String> {
        return text
            .lowercase(Locale.ROOT)
            .split(NON_ALPHANUMERIC_REGEX)
            .asSequence()
            .filter { it.length >= 2 }
            .filter { !dropStopwords || it !in STOPWORDS }
            .distinct()
            .toList()
    }
}

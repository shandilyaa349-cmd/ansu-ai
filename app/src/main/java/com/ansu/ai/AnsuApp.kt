package com.ansu.ai

import android.app.Application
import com.ansu.ai.core.settings.SettingsStore

/**
 * Application entry point for Ansu AI.
 * Exposes [settingsStore] immediately and provides a clean hook ([appContainer])
 * for the DI container assembled by the UI/app integration layer.
 */
class AnsuApp : Application() {

    lateinit var settingsStore: SettingsStore
        private set

    /**
     * Populated by the composition root (e.g. AppContainer created in ui-compose).
     */
    @Volatile
    var appContainer: Any? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        settingsStore = SettingsStore(this)
    }

    companion object {
        @Volatile
        lateinit var instance: AnsuApp
            private set

        val isInitialized: Boolean
            get() = ::instance.isInitialized
    }
}

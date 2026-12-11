package com.foton.assistant

import android.app.Application
import android.content.Context
import com.foton.assistant.assistant.AssistantController
import com.foton.assistant.core.History
import com.foton.assistant.core.Settings
import com.foton.assistant.memory.MemoryStore
import com.foton.assistant.model.ModelManager

class FotonApp : Application() {
    lateinit var settings: Settings
        private set
    lateinit var models: ModelManager
        private set
    lateinit var controller: AssistantController
        private set
    lateinit var memory: MemoryStore
        private set

    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        models = ModelManager(this)
        memory = MemoryStore(this)
        controller = AssistantController(this, settings, models, History(), memory)
        models.resume()
    }

    companion object {
        fun get(context: Context): FotonApp = context.applicationContext as FotonApp
    }
}

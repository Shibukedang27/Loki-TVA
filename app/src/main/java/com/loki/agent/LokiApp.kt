package com.loki.agent

import android.app.Application
import com.loki.agent.agent.AgentService
import com.loki.agent.vault.VaultRepository

class LokiApp : Application() {
    lateinit var vault: VaultRepository
        private set

    override fun onCreate() {
        super.onCreate()
        AgentService.createChannel(this)
        com.loki.agent.agent.Background.schedule(this)
        vault = VaultRepository(this)
        com.loki.agent.profile.Profiles.load(this)
        // the unfinished request ("which site?") survives an app restart
        val mem = getSharedPreferences("chat_memory", MODE_PRIVATE)
        com.loki.agent.brain.Recover.store = object : com.loki.agent.brain.Recover.Store {
            override fun load(): String? = mem.getString("pending_task", null)
            override fun save(json: String?) { mem.edit().putString("pending_task", json).apply() }
        }
        com.loki.agent.web.LoginVault.init(this)
    }
}

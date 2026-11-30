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
        com.loki.agent.web.LoginVault.init(this)
    }
}

package com.wycstudios.runner.android

import android.app.Application
import android.os.Build
import com.wycstudios.runner.android.services.account.AccountService
import com.wycstudios.runner.android.services.account.OkHttpJsonHttpClient
import com.wycstudios.runner.android.services.connection.OkHttpWebSocketDialer
import com.wycstudios.runner.android.services.keystore.AndroidKeystoreSecretStore
import com.wycstudios.runner.android.services.keystore.LocalComputerStore
import com.wycstudios.runner.android.services.keystore.SecretStore
import com.wycstudios.runner.android.stores.AccountStore
import com.wycstudios.runner.android.stores.Hosts
import com.wycstudios.runner.android.stores.PreferencesStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

/**
 * Application-scoped dependency container retained above [MainActivity] so fold/unfold transitions
 * and configuration changes preserve active channels, stores, terminal sessions, and compose drafts.
 */
class RunnerContainer(
    val appScope: CoroutineScope,
    val secretStore: SecretStore,
    val localComputerStore: LocalComputerStore,
    val preferencesStore: PreferencesStore,
    val accountStore: AccountStore,
    val hosts: Hosts,
)

class RunnerApp : Application() {
    lateinit var container: RunnerContainer
        private set

    override fun onCreate() {
        super.onCreate()
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dataDir = File(filesDir, "runner")
        val secretStore = AndroidKeystoreSecretStore(this)
        val localComputerStore = LocalComputerStore(dataDir)
        val defaultDeviceName = Build.MODEL?.trim()?.ifEmpty { "Android" } ?: "Android"
        val preferencesStore = PreferencesStore(dataDir, defaultDeviceName = defaultDeviceName)
        val accountService = AccountService(OkHttpJsonHttpClient())
        val accountStore = AccountStore(secretStore = secretStore, service = accountService)
        val dialer = OkHttpWebSocketDialer()
        val hosts = Hosts(
            secretStore = secretStore,
            localStore = localComputerStore,
            accountStore = accountStore,
            preferencesStore = preferencesStore,
            dialer = dialer,
            scope = appScope,
        )
        container = RunnerContainer(
            appScope = appScope,
            secretStore = secretStore,
            localComputerStore = localComputerStore,
            preferencesStore = preferencesStore,
            accountStore = accountStore,
            hosts = hosts,
        )
    }
}

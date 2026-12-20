package com.wycstudios.runner.android

import android.app.Application
import android.os.Build
import com.wycstudios.runner.android.services.account.AccountService
import com.wycstudios.runner.android.services.account.OkHttpJsonHttpClient
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.services.connection.OkHttpWebSocketDialer
import com.wycstudios.runner.android.services.keystore.AndroidKeystoreSecretStore
import com.wycstudios.runner.android.services.keystore.LocalComputerStore
import com.wycstudios.runner.android.services.keystore.SecretStore
import com.wycstudios.runner.android.stores.AccountStore
import com.wycstudios.runner.android.stores.Hosts
import com.wycstudios.runner.android.stores.PreferencesStore
import com.wycstudios.runner.android.ui.navigation.AppRouter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * Application-scoped dependency container retained above [MainActivity] so fold/unfold transitions
 * and configuration changes preserve active channels, stores, navigation, terminal sessions, and
 * compose drafts.
 */
class RunnerContainer(
    val appScope: CoroutineScope,
    val secretStore: SecretStore,
    val localComputerStore: LocalComputerStore,
    val preferencesStore: PreferencesStore,
    val accountStore: AccountStore,
    val hosts: Hosts,
    val router: AppRouter,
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
        val router = AppRouter(
            hasPairedComputers = localComputerStore.current.computers.isNotEmpty(),
            hasSkippedOnboarding = preferencesStore.current.hasSkippedOnboarding,
        )
        container = RunnerContainer(
            appScope = appScope,
            secretStore = secretStore,
            localComputerStore = localComputerStore,
            preferencesStore = preferencesStore,
            accountStore = accountStore,
            hosts = hosts,
            router = router,
        )

        startAppObservers(appScope, localComputerStore, accountStore, hosts)
    }

    private fun startAppObservers(
        appScope: CoroutineScope,
        localComputerStore: LocalComputerStore,
        accountStore: AccountStore,
        hosts: Hosts,
    ) {
        var pingLoopJob: Job? = null
        appScope.launch {
            hosts.activeConnectionState
                .map { (fp, state) ->
                    val connected = state as? HostConnectionState.Connected
                    if (fp != null && connected != null) fp to connected.route else null
                }
                .distinctUntilChanged()
                .collect { active ->
                    pingLoopJob?.cancel()
                    pingLoopJob = null
                    if (active != null) {
                        val (fp, _) = active
                        val store = hosts.hostStoreFor(fp)
                        launch { store.refreshOverview() }
                        launch { store.refreshCatalog() }
                        pingLoopJob = launch {
                            while (isActive) {
                                store.ping()
                                delay(30_000L)
                            }
                        }
                    }
                }
        }

        appScope.launch {
            if (accountStore.isSignedIn) {
                hosts.syncAccountHosts()
            }
            val pairedEntries = localComputerStore.current.computers
            if (pairedEntries.isNotEmpty() && hosts.openSessionsHost.value == null) {
                val candidate = pairedEntries.entries.firstOrNull { !it.value.isTurnedOff }?.key
                    ?: pairedEntries.keys.first()
                hosts.openHost(candidate)
            }
        }
    }
}

package com.wycstudios.runner.android

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import com.wycstudios.runner.android.models.RouteKind
import com.wycstudios.runner.android.services.account.AccountService
import com.wycstudios.runner.android.services.account.OkHttpJsonHttpClient
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.services.connection.OkHttpWebSocketDialer
import com.wycstudios.runner.android.services.keepalive.KeepAliveController
import com.wycstudios.runner.android.services.keepalive.NetworkMonitor
import com.wycstudios.runner.android.services.keepalive.NotificationChannels
import com.wycstudios.runner.android.services.keepalive.NotificationDispatcher
import com.wycstudios.runner.android.services.keystore.AndroidKeystoreSecretStore
import com.wycstudios.runner.android.services.keystore.LocalComputerStore
import com.wycstudios.runner.android.services.keystore.SecretStore
import com.wycstudios.runner.android.services.photos.PhotoTempStorage
import com.wycstudios.runner.android.services.telemetry.OkHttpTelemetryHttpClient
import com.wycstudios.runner.android.services.telemetry.TelemetryArch
import com.wycstudios.runner.android.services.telemetry.TelemetryBuild
import com.wycstudios.runner.android.services.update.AndroidApkInstaller
import com.wycstudios.runner.android.services.update.ApkInstallHandler
import com.wycstudios.runner.android.services.update.OkHttpUpdateHttpClient
import com.wycstudios.runner.android.services.update.ReleaseChannel
import com.wycstudios.runner.android.stores.AccountStore
import com.wycstudios.runner.android.stores.Hosts
import com.wycstudios.runner.android.stores.PreferencesStore
import com.wycstudios.runner.android.stores.TelemetryStore
import com.wycstudios.runner.android.stores.UpdateStore
import com.wycstudios.runner.android.ui.launch.ColdLaunchCoverGate
import com.wycstudios.runner.android.ui.navigation.AppRouter
import com.wycstudios.runner.android.ui.permissions.LocalNetworkPermission
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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
    val keepAliveController: KeepAliveController,
    val networkMonitor: NetworkMonitor,
    val notificationDispatcher: NotificationDispatcher,
    val apkInstaller: ApkInstallHandler,
    val updateStore: UpdateStore,
    val telemetryStore: TelemetryStore,
    private val coldLaunchCoverGate: ColdLaunchCoverGate = ColdLaunchCoverGate(),
) {
    fun consumeColdLaunchCover(hasSavedInstanceState: Boolean = false): Boolean =
        coldLaunchCoverGate.consume(hasSavedInstanceState = hasSavedInstanceState)
}

class RunnerApp : Application() {
    lateinit var container: RunnerContainer
        private set

    override fun onCreate() {
        super.onCreate()
        NotificationChannels.ensureCreated(this)

        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        appScope.launch(Dispatchers.IO) {
            PhotoTempStorage.cleanAllTempFiles(this@RunnerApp)
        }
        val dataDir = File(filesDir, "runner")
        val secretStore = AndroidKeystoreSecretStore(this)
        val localComputerStore = LocalComputerStore(
            rootDir = dataDir,
            persistScope = appScope,
            persistDispatcher = Dispatchers.IO,
        )
        val defaultDeviceName = Build.MODEL?.trim()?.ifEmpty { "Android" } ?: "Android"
        val preferencesStore = PreferencesStore(dataDir, defaultDeviceName = defaultDeviceName)
        val accountService = AccountService(OkHttpJsonHttpClient())
        val accountStore = AccountStore(secretStore = secretStore, service = accountService)
        val dialer = OkHttpWebSocketDialer()

        var keepAliveRef: KeepAliveController? = null
        val hosts = Hosts(
            secretStore = secretStore,
            localStore = localComputerStore,
            accountStore = accountStore,
            preferencesStore = preferencesStore,
            dialer = dialer,
            scope = appScope,
            canUseLan = { LocalNetworkPermission.hasGrant(this) },
            ioDispatcher = Dispatchers.IO,
            onHostActivity = { keepAliveRef?.touchActivity() },
            canAutoReconnect = { keepAliveRef?.allowForegroundAutoReconnect ?: true },
            photoPayloadStore = { bytes -> PhotoTempStorage.storePayload(this, bytes) },
        )
        val router = AppRouter(
            hasPairedComputers = localComputerStore.current.computers.isNotEmpty(),
            hasSkippedOnboarding = preferencesStore.current.hasSkippedOnboarding,
        )
        val keepAliveController = KeepAliveController(
            context = this,
            scope = appScope,
            hosts = hosts,
            preferencesStore = preferencesStore,
        ).also { keepAliveRef = it }

        val networkMonitor = NetworkMonitor(
            context = this,
            scope = appScope,
            onReconnectNeeded = { forceReconnect ->
                if (keepAliveController.allowNetworkAutoReconnect) {
                    hosts.requestHandleNetworkTransition(
                        forceReconnect = forceReconnect,
                        probeStandbyAfter = forceReconnect && keepAliveController.appInForeground.value,
                    )
                } else if (forceReconnect) {
                    hosts.invalidateStandbyProbesForNetworkChange()
                }
            },
        )
        val notificationDispatcher = NotificationDispatcher(
            context = this,
            scope = appScope,
            hosts = hosts,
            preferencesStore = preferencesStore,
            router = router,
        )
        val apkInstaller = AndroidApkInstaller(this)
        val releaseChannel = ReleaseChannel.fromRaw(BuildConfig.RELEASE_CHANNEL)
        val updateStore = UpdateStore(
            preferencesStore = preferencesStore,
            httpClient = OkHttpUpdateHttpClient(),
            updatesDir = File(cacheDir, AndroidApkInstaller.UPDATES_CACHE_DIR),
            scope = appScope,
            enabled = BuildConfig.ENABLE_GITHUB_UPDATER,
            releaseChannel = releaseChannel,
            installedVersionName = BuildConfig.VERSION_NAME,
            installedVersionCode = BuildConfig.VERSION_CODE,
            installedBuildStamp = BuildConfig.BUILD_STAMP,
            installedBuildSha = BuildConfig.BUILD_SHA,
            canRequestPackageInstallsProvider = { apkInstaller.canRequestPackageInstalls() },
        )

        container = RunnerContainer(
            appScope = appScope,
            secretStore = secretStore,
            localComputerStore = localComputerStore,
            preferencesStore = preferencesStore,
            accountStore = accountStore,
            hosts = hosts,
            router = router,
            keepAliveController = keepAliveController,
            networkMonitor = networkMonitor,
            notificationDispatcher = notificationDispatcher,
            apkInstaller = apkInstaller,
            updateStore = updateStore,
            telemetryStore = TelemetryStore(
                scope = appScope,
                preferences = preferencesStore,
                computers = localComputerStore,
                account = accountStore.state,
                foreground = keepAliveController.appInForeground,
                activeConnection = hosts.activeConnectionState,
                build = TelemetryBuild(
                    version = BuildConfig.TELEMETRY_VERSION,
                    stamp = BuildConfig.BUILD_STAMP,
                    channel = BuildConfig.RELEASE_CHANNEL,
                    arch = TelemetryArch.fromAbi(Build.SUPPORTED_ABIS.firstOrNull()),
                    debug = BuildConfig.DEBUG,
                ),
                httpClient = OkHttpTelemetryHttpClient(),
            ),
        )

        registerForegroundTracker(keepAliveController, notificationDispatcher, updateStore, hosts)
        keepAliveController.start()
        notificationDispatcher.start()
        networkMonitor.start()
        startAppObservers(appScope, accountStore, hosts)
    }

    private fun registerForegroundTracker(
        keepAliveController: KeepAliveController,
        notificationDispatcher: NotificationDispatcher,
        updateStore: UpdateStore,
        hosts: Hosts,
    ) {
        val foregroundTracker = ForegroundLifecycleTracker(
            onEnterForeground = {
                keepAliveController.onForegroundChanged(true)
                updateStore.maybeCheckOnForeground()
                if (keepAliveController.allowForegroundAutoReconnect) {
                    hosts.requestProbeStandbyHosts()
                }
            },
            onEnterBackground = {
                keepAliveController.onForegroundChanged(false)
            },
        )
        val resumedActivities = AtomicInteger(0)
        registerActivityLifecycleCallbacks(
            object : ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityStarted(activity: Activity) {
                    foregroundTracker.onActivityStarted()
                }

                override fun onActivityResumed(activity: Activity) {
                    if (resumedActivities.incrementAndGet() == 1) {
                        notificationDispatcher.setActivityResumed(true)
                    }
                    keepAliveController.touchActivity()
                }

                override fun onActivityPaused(activity: Activity) {
                    if (resumedActivities.decrementAndGet().coerceAtLeast(0) == 0) {
                        notificationDispatcher.setActivityResumed(false)
                    }
                }

                override fun onActivityStopped(activity: Activity) {
                    foregroundTracker.onActivityStopped(activity.isChangingConfigurations)
                }

                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            },
        )
    }

    private fun startAppObservers(
        appScope: CoroutineScope,
        accountStore: AccountStore,
        hosts: Hosts,
    ) {
        appScope.launch {
            observeActiveHost(hosts, container.keepAliveController.appInForeground)
        }

        appScope.launch {
            if (accountStore.isSignedIn) {
                hosts.syncAccountHosts()
            }
            hosts.requestEnsureOpenHost()
        }
    }
}

internal class ForegroundLifecycleTracker(
    private val onEnterForeground: () -> Unit,
    private val onEnterBackground: () -> Unit,
) {
    private val startedActivities = AtomicInteger(0)
    private val inForeground = AtomicBoolean(false)

    fun onActivityStarted() {
        if (startedActivities.incrementAndGet() == 1 && inForeground.compareAndSet(false, true)) {
            onEnterForeground()
        }
    }

    fun onActivityStopped(isChangingConfigurations: Boolean) {
        val remaining = startedActivities.decrementAndGet().coerceAtLeast(0)
        if (remaining == 0 && !isChangingConfigurations && inForeground.compareAndSet(true, false)) {
            onEnterBackground()
        }
    }
}

internal suspend fun observeActiveHost(hosts: Hosts, appInForeground: StateFlow<Boolean>) {
    hosts.activeConnectionState
        .map { (fp, state) ->
            val connected = state as? HostConnectionState.Connected
            if (fp != null && connected != null) fp to connected.route else null
        }
        .distinctUntilChanged()
        .collectLatest { active ->
            val (fp, route) = active ?: return@collectLatest
            val store = hosts.hostStoreFor(fp)
            coroutineScope {
                launch { store.refreshOverview() }
                var firstPass = true
                appInForeground.collectLatest foreground@{ visible ->
                    val isInitialForeground = firstPass
                    firstPass = false
                    if (!visible) return@foreground
                    // On subsequent background -> foreground returns of an already-connected keep-alive host,
                    // let foreground recovery's health ping settle before starting the periodic ping loop.
                    if (!isInitialForeground) {
                        delay(500L)
                    }
                    while (currentCoroutineContext().isActive) {
                        val rtt = withTimeoutOrNull(5_000L) { store.ping().getOrNull() }
                        if (route == RouteKind.Lan && rtt != null && rtt > 100) {
                            delay(1_000L)
                            withTimeoutOrNull(5_000L) { store.ping() }
                        }
                        delay(30_000L)
                    }
                }
            }
        }
}

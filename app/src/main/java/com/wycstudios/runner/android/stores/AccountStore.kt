package com.wycstudios.runner.android.stores

import com.wycstudios.runner.android.models.Account
import com.wycstudios.runner.android.models.Computer
import com.wycstudios.runner.android.models.DEFAULT_ORIGIN
import com.wycstudios.runner.android.models.OriginValidator
import com.wycstudios.runner.android.models.Secret
import com.wycstudios.runner.android.services.account.AccountService
import com.wycstudios.runner.android.services.account.ClientEnrollmentInfo
import com.wycstudios.runner.android.services.account.EnrollmentState
import com.wycstudios.runner.android.services.account.HubRpcException
import com.wycstudios.runner.android.services.keystore.AccountCredential
import com.wycstudios.runner.android.services.keystore.PendingSignOut
import com.wycstudios.runner.android.services.keystore.SecretStore
import com.wycstudios.runner.android.services.keystore.SecretStoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

sealed class AccountState {
    data class SignedOut(val lastError: String? = null) : AccountState()

    data class Enrolling(
        val origin: String,
        val deviceCode: Secret,
        val userCode: String,
        val verificationUri: String,
        val verificationUriComplete: String,
        val intervalSeconds: Int,
        val expiresAtMs: Long,
    ) : AccountState() {
        override fun toString(): String =
            "AccountState.Enrolling(origin=$origin, userCode=$userCode, expiresAtMs=$expiresAtMs)"
    }

    data class SignedIn(
        val origin: String,
        val clientId: String,
        val account: Account,
        val hosts: List<Computer> = emptyList(),
        val syncing: Boolean = false,
        val lastError: String? = null,
    ) : AccountState()
}

data class SyncedAccountHosts(
    val origin: String,
    val credential: Secret,
    val hosts: List<Computer>,
) {
    override fun toString(): String =
        "SyncedAccountHosts(origin=$origin, credential=[redacted], hostCount=${hosts.size})"
}

/**
 * Owns optional Runner Hub account enrollment, polling, host directory sync, and rollback-safe
 * `pendingSignOuts` revocation. Makes zero hosted-service calls when signed out, and fences every
 * asynchronous response to the initiating enrollment/credential generation.
 */
class AccountStore(
    private val secretStore: SecretStore,
    private val service: AccountService,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val stateLock = Any()
    private val generation = AtomicLong(0L)
    private val _state = MutableStateFlow<AccountState>(initialState())
    val state: StateFlow<AccountState> = _state.asStateFlow()

    val isSignedIn: Boolean
        get() = _state.value is AccountState.SignedIn

    fun currentCredential(): AccountCredential? =
        runCatching { secretStore.getAccountCredential() }.getOrNull()

    suspend fun startEnrollment(
        clientInfo: ClientEnrollmentInfo,
        origin: String = DEFAULT_ORIGIN,
    ): Result<AccountState.Enrolling> {
        val canonicalOrigin = OriginValidator.canonicalOrigin(origin).getOrElse { err ->
            synchronized(stateLock) {
                generation.incrementAndGet()
                _state.value = AccountState.SignedOut(lastError = err.message)
            }
            return Result.failure(err)
        }
        val startGen = synchronized(stateLock) { generation.incrementAndGet() }
        val resp = service.startClientEnrollment(canonicalOrigin, clientInfo).getOrElse { err ->
            synchronized(stateLock) {
                if (generation.get() == startGen) {
                    _state.value = AccountState.SignedOut(lastError = err.message)
                }
            }
            return Result.failure(err)
        }
        val enrolling = AccountState.Enrolling(
            origin = canonicalOrigin,
            deviceCode = Secret(resp.deviceCode),
            userCode = resp.userCode,
            verificationUri = resp.verificationUri,
            verificationUriComplete = resp.verificationUriComplete,
            intervalSeconds = resp.interval.coerceAtLeast(1),
            expiresAtMs = clockMs() + resp.expiresIn.coerceAtLeast(1) * 1_000L,
        )
        synchronized(stateLock) {
            if (generation.get() != startGen) {
                return Result.failure(CancellationException("Enrollment superseded."))
            }
            _state.value = enrolling
        }
        return Result.success(enrolling)
    }

    suspend fun pollOnce(): Result<EnrollmentState> {
        val (enrolling, pollGen) = synchronized(stateLock) {
            val cur = _state.value as? AccountState.Enrolling
                ?: return Result.failure(IllegalStateException("No enrollment in progress."))
            cur to generation.get()
        }
        if (clockMs() >= enrolling.expiresAtMs) {
            synchronized(stateLock) {
                if (generation.get() == pollGen && _state.value === enrolling) {
                    generation.incrementAndGet()
                    _state.value = AccountState.SignedOut(lastError = "Sign-in code expired.")
                }
            }
            return Result.success(EnrollmentState.Expired)
        }
        val poll = service.pollEnrollment(enrolling.origin, enrolling.deviceCode).getOrElse { err ->
            return Result.failure(err)
        }
        var shouldFlushPending = false
        synchronized(stateLock) {
            // Fence against cancellation, sign-out, or a newer enrollment started while polling.
            if (generation.get() != pollGen || _state.value !== enrolling) {
                return Result.failure(CancellationException("Enrollment was cancelled or superseded."))
            }
            when (poll.state) {
                EnrollmentState.Pending, EnrollmentState.Unspecified -> Unit
                EnrollmentState.Denied -> {
                    generation.incrementAndGet()
                    _state.value = AccountState.SignedOut(lastError = "Sign-in request was denied.")
                }
                EnrollmentState.Expired -> {
                    generation.incrementAndGet()
                    _state.value = AccountState.SignedOut(lastError = "Sign-in code expired.")
                }
                EnrollmentState.Approved -> {
                    val cred = AccountCredential(
                        origin = enrolling.origin,
                        clientId = poll.clientId.ifEmpty { poll.hostId },
                        credential = Secret(poll.credential),
                        account = poll.account ?: Account(),
                    )
                    try {
                        secretStore.putAccountCredential(cred)
                    } catch (err: SecretStoreException) {
                        generation.incrementAndGet()
                        _state.value = AccountState.SignedOut(lastError = err.message)
                        return Result.failure(err)
                    }
                    generation.incrementAndGet()
                    _state.value = AccountState.SignedIn(
                        origin = cred.origin,
                        clientId = cred.clientId,
                        account = cred.account,
                    )
                    shouldFlushPending = true
                }
            }
        }
        if (shouldFlushPending) {
            flushPendingSignOuts()
        }
        return Result.success(poll.state)
    }

    suspend fun pollUntilFinished(): Result<EnrollmentState> {
        while (true) {
            val enrolling = _state.value as? AccountState.Enrolling
                ?: return Result.failure(IllegalStateException("No enrollment in progress."))
            val result = pollOnce().getOrElse { err -> return Result.failure(err) }
            if (result != EnrollmentState.Pending) return Result.success(result)
            delay(enrolling.intervalSeconds * 1_000L)
        }
    }

    fun cancelEnrollment() = synchronized(stateLock) {
        if (_state.value is AccountState.Enrolling) {
            generation.incrementAndGet()
            _state.value = AccountState.SignedOut()
        }
    }

    /**
     * Refreshes the account's hosted computer list. Guarantees zero HTTP calls when signed out,
     * and fences results + 401 handling to the initiating credential.
     */
    suspend fun refreshHosts(): Result<List<Computer>> =
        refreshHostsWithContext().map { it?.hosts.orEmpty() }

    internal suspend fun refreshHostsWithContext(): Result<SyncedAccountHosts?> {
        val (cred, reqGen) = synchronized(stateLock) {
            val saved = try {
                secretStore.getAccountCredential()
            } catch (err: SecretStoreException) {
                return Result.failure(err)
            } ?: return Result.success(null)
            val current = _state.value as? AccountState.SignedIn
            if (current != null) {
                _state.value = current.copy(syncing = true, lastError = null)
            }
            saved to generation.get()
        }
        return service.listAccountHosts(cred.origin, cred.credential)
            .fold(
                onSuccess = { hosts ->
                    val accepted = synchronized(stateLock) {
                        if (generation.get() != reqGen || currentCredential() != cred) {
                            false
                        } else {
                            val latest = _state.value as? AccountState.SignedIn
                            if (latest != null) {
                                _state.value = latest.copy(hosts = hosts, syncing = false, lastError = null)
                            }
                            true
                        }
                    }
                    if (accepted) {
                        Result.success(SyncedAccountHosts(cred.origin, cred.credential, hosts))
                    } else {
                        Result.failure(CancellationException("Account changed during host sync."))
                    }
                },
                onFailure = { err ->
                    synchronized(stateLock) {
                        if (generation.get() == reqGen && currentCredential() == cred) {
                            if (err is HubRpcException && err.code == "unauthenticated") {
                                runCatching { secretStore.deleteAccountCredential() }
                                generation.incrementAndGet()
                                _state.value = AccountState.SignedOut(
                                    lastError = "Session revoked. Sign in again to use Relay.",
                                )
                            } else {
                                val latest = _state.value as? AccountState.SignedIn
                                if (latest != null) {
                                    _state.value = latest.copy(syncing = false, lastError = err.message)
                                }
                            }
                        }
                    }
                    Result.failure(err)
                },
            )
    }

    /**
     * Called when a Relay WebSocket closes with 4401 (`unauthenticated`) or HTTP 401.
     * Fenced to [credential] so a late close from a replaced account cannot sign out a new account.
     */
    fun onRelayUnauthenticated(origin: String, credential: Secret) = synchronized(stateLock) {
        val current = currentCredential() ?: return
        if (current.origin == origin && current.credential.value == credential.value) {
            runCatching { secretStore.deleteAccountCredential() }
            generation.incrementAndGet()
            _state.value = AccountState.SignedOut(
                lastError = "Session revoked. Sign in again to use Relay.",
            )
        }
    }

    /**
     * Rollback-safe sign-out: persists the credential into `pendingSignOuts` BEFORE removing local
     * account state, then attempts server revocation. Preserves all direct-paired computers and keys.
     */
    suspend fun signOut(): Result<Unit> {
        val cred = synchronized(stateLock) {
            val saved = try {
                secretStore.getAccountCredential()
            } catch (err: SecretStoreException) {
                return Result.failure(err)
            }
            if (saved == null) {
                generation.incrementAndGet()
                _state.value = AccountState.SignedOut()
                return Result.success(Unit)
            }
            val pending = PendingSignOut(origin = saved.origin, credential = saved.credential)
            try {
                secretStore.addPendingSignOut(pending)
                secretStore.deleteAccountCredential()
            } catch (err: SecretStoreException) {
                return Result.failure(err)
            }
            generation.incrementAndGet()
            _state.value = AccountState.SignedOut()
            saved
        }
        // Only flush once local state is already signed out.
        return flushPendingSignOuts()
    }

    suspend fun flushPendingSignOuts(): Result<Unit> {
        val pendingList = try {
            secretStore.getPendingSignOuts()
        } catch (err: SecretStoreException) {
            return Result.failure(err)
        }
        if (pendingList.isEmpty()) return Result.success(Unit)
        var lastFailure: Throwable? = null
        for (pending in pendingList) {
            val res = service.signOutClient(pending.origin, pending.credential)
            if (res.isSuccess) {
                runCatching { secretStore.removePendingSignOut(pending) }
            } else {
                val err = res.exceptionOrNull()
                if (err is HubRpcException && err.code == "unauthenticated") {
                    runCatching { secretStore.removePendingSignOut(pending) }
                } else {
                    lastFailure = err
                }
            }
        }
        return lastFailure?.let { Result.failure(it) } ?: Result.success(Unit)
    }

    private fun initialState(): AccountState {
        val saved = try {
            secretStore.getAccountCredential()
        } catch (err: SecretStoreException) {
            return AccountState.SignedOut(lastError = err.message)
        } ?: return AccountState.SignedOut()
        val canonical = OriginValidator.canonicalOrigin(saved.origin).getOrDefault(saved.origin)
        return AccountState.SignedIn(
            origin = canonical,
            clientId = saved.clientId,
            account = saved.account,
        )
    }
}

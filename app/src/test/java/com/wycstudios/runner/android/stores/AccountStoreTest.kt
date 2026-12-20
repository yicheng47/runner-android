package com.wycstudios.runner.android.stores

import com.wycstudios.runner.android.models.DirectEndpoint
import com.wycstudios.runner.android.models.Fingerprint
import com.wycstudios.runner.android.models.Secret
import com.wycstudios.runner.android.services.account.AccountService
import com.wycstudios.runner.android.services.account.ClientEnrollmentInfo
import com.wycstudios.runner.android.services.account.EnrollmentState
import com.wycstudios.runner.android.services.account.HttpJsonResponse
import com.wycstudios.runner.android.services.account.JsonHttpClient
import com.wycstudios.runner.android.services.account.OkHttpJsonHttpClient
import com.wycstudios.runner.android.services.channel.X25519KeyPair
import com.wycstudios.runner.android.services.keystore.AccountCredential
import com.wycstudios.runner.android.services.keystore.LocalComputerStore
import com.wycstudios.runner.android.services.keystore.PairedHostKeys
import com.wycstudios.runner.android.testsupport.InMemorySecretStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AccountStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class RecordingHttpClient(
        private val handler: (url: String, body: String, bearer: Secret?) -> Result<HttpJsonResponse>,
    ) : JsonHttpClient {
        data class Call(val url: String, val body: String, val bearer: Secret?)

        val calls = mutableListOf<Call>()

        override suspend fun postJson(
            url: String,
            bodyJson: String,
            bearerToken: Secret?,
        ): Result<HttpJsonResponse> {
            calls.add(Call(url, bodyJson, bearerToken))
            return handler(url, bodyJson, bearerToken)
        }
    }

    @Test
    fun zeroHostedCallsWhenSignedOut() = runTest {
        val secretStore = InMemorySecretStore()
        val http = RecordingHttpClient { _, _, _ -> error("Should never be called while signed out") }
        val store = AccountStore(secretStore, AccountService(http))

        assertTrue(store.state.value is AccountState.SignedOut)
        assertTrue(store.refreshHosts().getOrThrow().isEmpty())
        assertTrue(store.signOut().isSuccess)
        assertTrue(store.flushPendingSignOuts().isSuccess)
        assertEquals(0, http.calls.size)
    }

    @Test
    fun clientEnrollmentPollingHostDirectorySyncAndRollbackSafeSignOut() = runTest {
        val secretStore = InMemorySecretStore()
        val localStore = LocalComputerStore(tempFolder.newFolder("acct-local"))

        // Pre-existing direct-paired computer must survive sign-in and sign-out.
        val directFp = Fingerprint.derive(ByteArray(32) { 9 })
        val directClientKey = X25519KeyPair.generate()
        val directHostKey = X25519KeyPair.generate()
        secretStore.putHostKeys(
            PairedHostKeys.fromRaw(directFp, directClientKey.privateKeyCopy(), directHostKey.publicKeyCopy(), "2026-12-20T00:00:00Z"),
        )
        localStore.upsertPaired(
            fingerprint = directFp,
            name = "Direct LAN Box",
            pairedAt = "2026-12-20T00:00:00Z",
            lan = DirectEndpoint("192.168.1.50", 41920),
        )

        val validCred = "rhc_" + "a".repeat(43)
        var pollCount = 0
        var signOutAttempts = 0
        val fpA = "630d cd29 66c4 3366 9112"

        val http = RecordingHttpClient { url, body, bearer ->
            when {
                url.endsWith("HostEnrollmentService/StartEnrollment") -> {
                    val req = Json.parseToJsonElement(body).jsonObject
                    assertEquals("ENROLLMENT_KIND_CLIENT", req["kind"]?.jsonPrimitive?.content)
                    assertFalse("host" in req)
                    assertFalse("hostKey" in req)
                    val client = req["client"]!!.jsonObject
                    assertEquals("android", client["platform"]?.jsonPrimitive?.content)
                    Result.success(
                        HttpJsonResponse(
                            200,
                            """{"deviceCode":"pV8m2Qy1nX0bJk3sTq7wE5rLc9aZ4hUd6gFiYoN1MjA","userCode":"BCDF-GHJK","verificationUri":"https://runner.example/hosts/add","verificationUriComplete":"https://runner.example/hosts/add?code=BCDF-GHJK","expiresIn":600,"interval":1}""",
                        ),
                    )
                }
                url.endsWith("HostEnrollmentService/PollEnrollment") -> {
                    pollCount++
                    if (pollCount == 1) {
                        Result.success(HttpJsonResponse(200, """{"state":"ENROLLMENT_STATE_PENDING"}"""))
                    } else {
                        Result.success(
                            HttpJsonResponse(
                                200,
                                """{"state":"ENROLLMENT_STATE_APPROVED","clientId":"501","credential":"$validCred","account":{"username":"jason","displayName":"Jason"}}""",
                            ),
                        )
                    }
                }
                url.endsWith("HostClientService/ListAccountHosts") -> {
                    assertEquals(validCred, bearer?.value)
                    Result.success(
                        HttpJsonResponse(
                            200,
                            """{"hosts":[
                                {"id":"42","name":"Studio","info":{"platform":"macos"},"fingerprint":"$fpA","online":true,"paired":true,"lanEndpoint":{"address":"10.99.99.99","port":41920}},
                                {"id":"41","name":"Studio Old","info":{"platform":"macos"},"fingerprint":"$fpA","online":false}
                            ]}""",
                        ),
                    )
                }
                url.endsWith("HostEnrollmentService/SignOutClient") -> {
                    assertEquals(validCred, bearer?.value)
                    signOutAttempts++
                    if (signOutAttempts == 1) {
                        // First revocation fails transiently -> pendingSignOuts must retain credential!
                        Result.failure(RuntimeException("network offline"))
                    } else {
                        Result.success(HttpJsonResponse(200, "{}"))
                    }
                }
                else -> error("Unexpected URL: $url")
            }
        }

        val store = AccountStore(secretStore, AccountService(http))
        val enrolling = store.startEnrollment(
            clientInfo = ClientEnrollmentInfo(name = "Fold 8", osVersion = "Android 16", runnerVersion = "0.1.0"),
            origin = "https://runner.example",
        ).getOrThrow()
        assertEquals("BCDF-GHJK", enrolling.userCode)
        assertEquals(EnrollmentState.Pending, store.pollOnce().getOrThrow())
        assertEquals(EnrollmentState.Approved, store.pollOnce().getOrThrow())

        val signedIn = store.state.value as AccountState.SignedIn
        assertEquals("501", signedIn.clientId)
        assertEquals("jason", signedIn.account.username)
        assertNotNull(secretStore.getAccountCredential())

        // Refresh host directory: deduplicates alias 41 under primary 42 and strips spoofed client-local fields.
        val hosts = store.refreshHosts().getOrThrow()
        assertEquals(1, hosts.size)
        assertEquals(fpA, hosts[0].id)
        assertEquals("42", hosts[0].relayHostId)
        assertEquals(listOf("41"), hosts[0].relayHostAliases)
        assertFalse(hosts[0].paired)
        assertNull(hosts[0].lanEndpoint)

        // Rollback-safe sign-out: first attempt fails network, but credential is removed locally and queued in pendingSignOuts.
        val firstSignOut = store.signOut()
        assertTrue(firstSignOut.isFailure)
        assertTrue(store.state.value is AccountState.SignedOut)
        assertNull(secretStore.getAccountCredential())
        assertEquals(1, secretStore.getPendingSignOuts().size)

        // Direct-paired computer and its per-fingerprint keys are untouched!
        assertNotNull(secretStore.getHostKeys(directFp))
        assertNotNull(localStore.get(directFp))

        // Retry flush succeeds and clears pendingSignOuts.
        assertTrue(store.flushPendingSignOuts().isSuccess)
        assertTrue(secretStore.getPendingSignOuts().isEmpty())
        assertEquals(2, signOutAttempts)
    }

    @Test
    fun enrollmentCanonicalizesOriginAndHttpResponseRedactsBodyAndEnforcesTls() = runTest {
        val secretStore = InMemorySecretStore()
        val cred = "rhc_" + "z".repeat(43)
        val resp = HttpJsonResponse(200, """{"credential":"$cred"}""")
        assertFalse(resp.toString().contains(cred))
        assertTrue(resp.toString().contains("[redacted]"))

        // OkHttpJsonHttpClient refuses to send Bearer credentials over non-localhost cleartext HTTP.
        val okHttp = OkHttpJsonHttpClient()
        val cleartextRes = okHttp.postJson("http://evil.example/api/test", "{}", Secret(cred))
        assertTrue(cleartextRes.isFailure)

        // Trailing slash origin is canonicalized at enrollment before saving.
        val http = RecordingHttpClient { url, _, _ ->
            when {
                url.endsWith("StartEnrollment") -> Result.success(
                    HttpJsonResponse(
                        200,
                        """{"deviceCode":"pV8m2Qy1nX0bJk3sTq7wE5rLc9aZ4hUd6gFiYoN1MjA","userCode":"BCDF-GHJK","verificationUri":"https://runner.example/hosts/add","verificationUriComplete":"https://runner.example/hosts/add?code=BCDF-GHJK","expiresIn":600,"interval":1}""",
                    ),
                )
                url.endsWith("PollEnrollment") -> Result.success(
                    HttpJsonResponse(
                        200,
                        """{"state":"ENROLLMENT_STATE_APPROVED","clientId":"501","credential":"$cred","account":{"username":"jason","displayName":"Jason"}}""",
                    ),
                )
                else -> error("Unexpected URL: $url")
            }
        }
        val store = AccountStore(secretStore, AccountService(http))
        val enrolling = store.startEnrollment(
            ClientEnrollmentInfo("Fold 8", osVersion = "Android 16"),
            origin = "https://Runner.Example:443/",
        ).getOrThrow()
        assertEquals("https://runner.example", enrolling.origin)
        assertEquals(EnrollmentState.Approved, store.pollOnce().getOrThrow())
        assertEquals("https://runner.example", secretStore.getAccountCredential()?.origin)
    }

    @Test
    fun delayedPollAfterCancelAndStaleHostSyncFromPreviousAccountAreFenced() = runTest {
        val secretStore = InMemorySecretStore()
        val pollGate = CompletableDeferred<Unit>()
        val pollStarted = CompletableDeferred<Unit>()
        val listAGate = CompletableDeferred<Unit>()
        val listAStarted = CompletableDeferred<Unit>()
        val listA401Gate = CompletableDeferred<Unit>()
        val listA401Started = CompletableDeferred<Unit>()

        val credA = "rhc_" + "a".repeat(43)
        val credB = "rhc_" + "b".repeat(43)
        val fpA = "630d cd29 66c4 3366 9112"
        val fpB = "300c 9c96 03b9 2a4b 39ed"
        var listACallCount = 0

        val http = object : JsonHttpClient {
            override suspend fun postJson(url: String, bodyJson: String, bearerToken: Secret?): Result<HttpJsonResponse> {
                return when {
                    url.endsWith("StartEnrollment") -> Result.success(
                        HttpJsonResponse(
                            200,
                            """{"deviceCode":"pV8m2Qy1nX0bJk3sTq7wE5rLc9aZ4hUd6gFiYoN1MjA","userCode":"BCDF-GHJK","verificationUri":"https://runner.example/hosts/add","verificationUriComplete":"https://runner.example/hosts/add?code=BCDF-GHJK","expiresIn":600,"interval":1}""",
                        ),
                    )
                    url.endsWith("PollEnrollment") -> {
                        pollStarted.complete(Unit)
                        pollGate.await()
                        Result.success(
                            HttpJsonResponse(
                                200,
                                """{"state":"ENROLLMENT_STATE_APPROVED","clientId":"501","credential":"$credA","account":{"username":"old","displayName":"Old"}}""",
                            ),
                        )
                    }
                    url.endsWith("ListAccountHosts") && bearerToken?.value == credA -> {
                        listACallCount++
                        if (listACallCount == 1) {
                            listAStarted.complete(Unit)
                            listAGate.await()
                            Result.success(
                                HttpJsonResponse(
                                    200,
                                    """{"hosts":[{"id":"11","name":"AccountAHost","info":{},"fingerprint":"$fpA","online":true}]}""",
                                ),
                            )
                        } else {
                            listA401Started.complete(Unit)
                            listA401Gate.await()
                            Result.success(HttpJsonResponse(401, """{"code":"unauthenticated","message":"revoked"}"""))
                        }
                    }
                    url.endsWith("ListAccountHosts") && bearerToken?.value == credB -> {
                        Result.success(
                            HttpJsonResponse(
                                200,
                                """{"hosts":[{"id":"22","name":"AccountBHost","info":{},"fingerprint":"$fpB","online":true}]}""",
                            ),
                        )
                    }
                    else -> Result.success(HttpJsonResponse(200, "{}"))
                }
            }
        }

        val store = AccountStore(secretStore, AccountService(http))

        // 1. Start enrollment, begin poll, cancel while poll is in flight -> delayed approval must NOT sign user in!
        store.startEnrollment(ClientEnrollmentInfo("Fold 8", osVersion = "Android 16"), "https://runner.example").getOrThrow()
        val delayedPoll = async { store.pollOnce() }
        pollStarted.await()
        store.cancelEnrollment()
        pollGate.complete(Unit)
        assertTrue(delayedPoll.await().isFailure)
        assertTrue(store.state.value is AccountState.SignedOut)
        assertNull(secretStore.getAccountCredential())

        // 2. Sign in as Account A, start ListAccountHosts (200) and another ListAccountHosts (401),
        // then replace with Account B -> neither delayed response from A may overwrite or sign out B!
        secretStore.putAccountCredential(AccountCredential("https://runner.example", "1", Secret(credA), com.wycstudios.runner.android.models.Account("a", "A")))
        val store2 = AccountStore(secretStore, AccountService(http))
        val stale200 = async { store2.refreshHosts() }
        listAStarted.await()
        val stale401 = async { store2.refreshHosts() }
        listA401Started.await()

        // Sign out A and install Account B
        store2.signOut()
        secretStore.putAccountCredential(AccountCredential("https://runner.example", "2", Secret(credB), com.wycstudios.runner.android.models.Account("b", "B")))
        // Re-sync Account B via a fresh enrollment/load or recreate store on same secretStore
        val storeB = AccountStore(secretStore, AccountService(http))
        val hostsB = storeB.refreshHosts().getOrThrow()
        assertEquals(listOf(fpB), hostsB.map { it.fingerprint })

        // Release both delayed responses from Account A on store2 -> neither affects secretStore's Account B!
        listAGate.complete(Unit)
        listA401Gate.complete(Unit)
        assertTrue(stale200.await().isFailure)
        assertTrue(stale401.await().isFailure)
        assertEquals(credB, secretStore.getAccountCredential()?.credential?.value)
        assertEquals(listOf(fpB), (storeB.state.value as AccountState.SignedIn).hosts.map { it.fingerprint })
    }
}

package com.wycstudios.runner.android.services.keystore

import com.wycstudios.runner.android.models.Account
import com.wycstudios.runner.android.models.Computer
import com.wycstudios.runner.android.models.DirectEndpoint
import com.wycstudios.runner.android.models.Fingerprint
import com.wycstudios.runner.android.models.RouteKind
import com.wycstudios.runner.android.models.Secret
import com.wycstudios.runner.android.services.account.AccountService
import com.wycstudios.runner.android.services.account.HttpJsonResponse
import com.wycstudios.runner.android.services.account.JsonHttpClient
import com.wycstudios.runner.android.services.channel.X25519KeyPair
import com.wycstudios.runner.android.stores.AccountState
import com.wycstudios.runner.android.stores.AccountStore
import com.wycstudios.runner.android.stores.PreferencesStore
import com.wycstudios.runner.android.testsupport.InMemorySecretStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.GeneralSecurityException

class KeystoreAndDirectoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fp1 = Fingerprint.derive(ByteArray(32) { it.toByte() })
    private val fp2 = Fingerprint.derive(ByteArray(32) { (it + 1).toByte() })

    @Test
    fun atomicPairedComputersPersistenceAndReload() {
        val dir = tempFolder.newFolder("runner-dir")
        val store = LocalComputerStore(dir)
        store.upsertPaired(
            fingerprint = fp1,
            name = "Mac Studio",
            pairedAt = "2026-12-20T00:00:00Z",
            relay = RelayRef(hostId = "42", origin = "https://runner.yeelinks.com.cn"),
            lan = DirectEndpoint("192.168.1.42", 41920),
            tailscale = DirectEndpoint("mac-studio.tail1234.ts.net", 41920),
        )
        assertTrue(File(dir, LocalComputerStore.FILE_NAME).exists())

        val reloaded = LocalComputerStore(dir)
        val entry = reloaded.get(fp1)
        assertNotNull(entry)
        assertEquals("Mac Studio", entry?.name)
        assertEquals(DirectEndpoint("192.168.1.42", 41920), entry?.lan?.endpoint)
        assertEquals(DirectEndpoint("mac-studio.tail1234.ts.net", 41920), entry?.tailscale?.endpoint)
        assertEquals("42", entry?.relay?.hostId)
        assertEquals(
            listOf(RouteKind.Lan, RouteKind.Tailscale, RouteKind.Relay),
            entry?.effectiveRoutes(RouteKind.defaultPriority(), signedIn = true),
        )
        assertEquals(
            listOf(RouteKind.Lan, RouteKind.Tailscale),
            entry?.effectiveRoutes(RouteKind.defaultPriority(), signedIn = false),
        )
    }

    @Test
    fun corruptPairedComputersJsonIsQuarantinedToDotBad() {
        val dir = tempFolder.newFolder("corrupt-dir")
        val target = File(dir, LocalComputerStore.FILE_NAME)
        target.writeText("{not-valid-json!!!")

        val store = LocalComputerStore(dir)
        assertTrue(store.current.computers.isEmpty())
        val bad = File(dir, LocalComputerStore.BAD_FILE_NAME)
        assertTrue(bad.exists())
        assertEquals("{not-valid-json!!!", bad.readText())
        assertFalse(target.exists())

        // Schema-invalid fingerprint also gets quarantined.
        target.writeText("""{"version":1,"computers":{"INVALID_FP":{"name":"Bad","pairedAt":"2026-12-20T00:00:00Z"}}}""")
        val reloaded = LocalComputerStore(dir)
        assertTrue(reloaded.current.computers.isEmpty())
        assertTrue(bad.exists())
        assertTrue(bad.readText().contains("INVALID_FP"))
    }

    @Test
    fun routeSwitchesPriorityReorderingAndTurnedOff() {
        val dir = tempFolder.newFolder("routes-dir")
        val store = LocalComputerStore(dir)
        store.upsertPaired(
            fingerprint = fp1,
            name = "Studio",
            pairedAt = "2026-12-20T00:00:00Z",
            relay = RelayRef("42", "https://runner.yeelinks.com.cn"),
            lan = DirectEndpoint("192.168.1.42", 41920),
            tailscale = DirectEndpoint("100.64.0.9", 41920),
        )

        store.setRouteOrder(fp1, listOf(RouteKind.Tailscale, RouteKind.Lan, RouteKind.Relay))
        assertEquals(
            listOf(RouteKind.Tailscale, RouteKind.Lan, RouteKind.Relay),
            store.get(fp1)?.effectiveRoutes(RouteKind.defaultPriority(), signedIn = true),
        )

        store.setRouteEnabled(fp1, RouteKind.Lan, enabled = false)
        assertEquals(
            listOf(RouteKind.Tailscale, RouteKind.Relay),
            store.get(fp1)?.effectiveRoutes(RouteKind.defaultPriority(), signedIn = true),
        )

        store.setTurnedOff(fp1, true)
        assertTrue(store.isTurnedOff(fp1))
        assertTrue(store.get(fp1)!!.effectiveRoutes(RouteKind.defaultPriority(), signedIn = true).isEmpty())

        // Turning a route back on clears turnedOff.
        store.setRouteEnabled(fp1, RouteKind.Lan, enabled = true)
        assertFalse(store.isTurnedOff(fp1))
        assertEquals(
            listOf(RouteKind.Tailscale, RouteKind.Lan, RouteKind.Relay),
            store.get(fp1)?.effectiveRoutes(RouteKind.defaultPriority(), signedIn = true),
        )
    }

    @Test
    fun relayMergeNeverOverwritesDirectEndpointsAndPerFingerprintKeysAreRetained() {
        val dir = tempFolder.newFolder("merge-dir")
        val store = LocalComputerStore(dir)
        val secretStore = InMemorySecretStore()

        val client1 = X25519KeyPair.generate()
        val host1 = X25519KeyPair.generate()
        val client2 = X25519KeyPair.generate()
        val host2 = X25519KeyPair.generate()

        secretStore.putHostKeys(PairedHostKeys.fromRaw(fp1, client1.privateKeyCopy(), host1.publicKeyCopy(), "2026-12-20T00:00:00Z"))
        secretStore.putHostKeys(PairedHostKeys.fromRaw(fp2, client2.privateKeyCopy(), host2.publicKeyCopy(), "2026-12-20T00:00:00Z"))
        assertEquals(setOf(fp1, fp2), secretStore.listHostKeyFingerprints())
        assertFalse(secretStore.getHostKeys(fp1).toString().contains(Fingerprint.encodeKey(client1.privateKeyCopy())))

        store.upsertPaired(
            fingerprint = fp1,
            name = "Studio",
            pairedAt = "2026-12-20T00:00:00Z",
            lan = DirectEndpoint("192.168.1.42", 41920),
        )
        store.mergeRelayHosts(
            origin = "https://runner.yeelinks.com.cn",
            relayHosts = listOf(
                Computer(
                    id = fp1,
                    relayHostId = "99",
                    name = "Studio Renamed",
                    fingerprint = fp1,
                    online = true,
                    lanEndpoint = DirectEndpoint("10.0.0.99", 41920),
                ),
            ),
            pairedKeyFingerprints = secretStore.listHostKeyFingerprints(),
            pairedAtLookup = { "2026-12-20T00:00:00Z" },
        )
        val merged = store.get(fp1)!!
        assertEquals("99", merged.relay?.hostId)
        assertEquals("Studio Renamed", merged.name)
        // Direct LAN endpoint was NOT overwritten by relay listing.
        assertEquals(DirectEndpoint("192.168.1.42", 41920), merged.lan?.endpoint)

        // Welcome metadata updates auto-learned endpoints but never overwrites manual endpoints.
        store.recordWelcomeMetadata(
            fingerprint = fp1,
            name = "Studio Live",
            platform = "macos",
            runnerVersion = "0.22.0",
            lan = DirectEndpoint("192.168.1.99", 41920),
            tailscale = DirectEndpoint("100.64.0.10", 41920),
        )
        val afterWelcome = store.get(fp1)!!
        assertEquals(DirectEndpoint("192.168.1.42", 41920), afterWelcome.lan?.endpoint)
        assertEquals(DirectEndpoint("100.64.0.10", 41920), afterWelcome.tailscale?.endpoint)
        assertEquals(true, afterWelcome.tailscale?.autoLearned)

        // PreferencesStore atomic persistence
        val prefs = PreferencesStore(dir, defaultDeviceName = "Fold 8")
        prefs.setDefaultRoutePriority(listOf(RouteKind.Tailscale, RouteKind.Lan))
        prefs.setKeepAliveEnabled(true)
        val prefsReloaded = PreferencesStore(dir)
        assertEquals(listOf(RouteKind.Tailscale, RouteKind.Lan, RouteKind.Relay), prefsReloaded.current.defaultRoutePriority)
        assertTrue(prefsReloaded.current.keepAliveEnabled)
        assertEquals("Fold 8", prefsReloaded.current.deviceName)
    }

    @Test
    fun encryptedVaultPreservesCiphertextAndBlocksClobberOnTransientKeystoreFailure() {
        val dir = tempFolder.newFolder("vault-dir")
        var keystoreUnavailable = false
        val fakeCipher = object : VaultCipher {
            override fun encrypt(plaintext: ByteArray): ByteArray {
                if (keystoreUnavailable) throw GeneralSecurityException("Keystore temporarily locked")
                return ByteArray(plaintext.size) { i -> (plaintext[i].toInt() xor 0x5a).toByte() }
            }

            override fun decrypt(ciphertext: ByteArray): ByteArray {
                if (keystoreUnavailable) throw GeneralSecurityException("Keystore temporarily locked")
                return ByteArray(ciphertext.size) { i -> (ciphertext[i].toInt() xor 0x5a).toByte() }
            }
        }
        val vault = EncryptedVaultSecretStore(dir, fakeCipher)
        val clientKey = X25519KeyPair.generate()
        val hostKey = X25519KeyPair.generate()
        val savedKeys = PairedHostKeys.fromRaw(fp1, clientKey.privateKeyCopy(), hostKey.publicKeyCopy(), "2026-12-20T00:00:00Z")
        val savedCred = AccountCredential("https://runner.example", "10", Secret("rhc_" + "a".repeat(43)), Account("jason", "Jason"))
        val pending = PendingSignOut("https://runner.example", Secret("rhc_" + "b".repeat(43)))

        vault.putHostKeys(savedKeys)
        vault.putAccountCredential(savedCred)
        vault.addPendingSignOut(pending)

        assertTrue(vault.vaultFile.exists())
        val originalCiphertext = vault.vaultFile.readBytes()

        // Simulate transient Keystore failure: reads & writes fail with SecretStoreUnavailableException
        // WITHOUT deleting, quarantining, or clobbering existing ciphertext!
        keystoreUnavailable = true
        assertTrue(runCatching { vault.getHostKeys(fp1) }.exceptionOrNull() is SecretStoreUnavailableException)
        assertTrue(runCatching { vault.putHostKeys(savedKeys.copy(fingerprint = fp2)) }.exceptionOrNull() is SecretStoreUnavailableException)
        assertTrue(vault.vaultFile.exists())
        assertArrayEquals(originalCiphertext, vault.vaultFile.readBytes())

        // AccountStore initialization recovers gracefully without crashing startup.
        val unusedHttp = object : JsonHttpClient {
            override suspend fun postJson(url: String, bodyJson: String, bearerToken: Secret?): Result<HttpJsonResponse> =
                error("should not call")
        }
        val accountStore = AccountStore(vault, AccountService(unusedHttp))
        assertTrue(accountStore.state.value is AccountState.SignedOut)
        assertNotNull((accountStore.state.value as AccountState.SignedOut).lastError)

        // Once Keystore recovers, every pairing, credential, and pending revocation reads back intact!
        keystoreUnavailable = false
        assertEquals(savedKeys, vault.getHostKeys(fp1))
        assertEquals(savedCred, vault.getAccountCredential())
        assertEquals(listOf(pending), vault.getPendingSignOuts())
    }

    @Test
    fun upsertPairedCanonicalizesRelayOriginSoReloadNeverQuarantines() {
        val dir = tempFolder.newFolder("canon-origin-dir")
        val store = LocalComputerStore(dir)
        store.upsertPaired(
            fingerprint = fp1,
            name = "Studio",
            pairedAt = "2026-12-20T00:00:00Z",
            relay = RelayRef(hostId = "42", origin = "https://Runner.Example:443/"),
        )
        assertEquals("https://runner.example", store.get(fp1)?.relay?.origin)

        val reloaded = LocalComputerStore(dir)
        assertNotNull(reloaded.get(fp1))
        assertFalse(File(dir, LocalComputerStore.BAD_FILE_NAME).exists())
    }
}

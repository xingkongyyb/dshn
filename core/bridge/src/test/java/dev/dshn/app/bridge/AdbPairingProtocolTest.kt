package dev.dshn.app.bridge

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class AdbPairingProtocolTest {

    @Test
    fun spake25519_aliceAndBobAgreeOnIdenticalSecret() {
        val password = ("123456".toByteArray(Charsets.UTF_8) + ByteArray(64) { (it * 7 + 3).toByte() })
        val alice = Spake25519(Spake25519.Role.ALICE, AdbPairingProtocol.CLIENT_NAME, AdbPairingProtocol.SERVER_NAME)
        val bob = Spake25519(Spake25519.Role.BOB, AdbPairingProtocol.SERVER_NAME, AdbPairingProtocol.CLIENT_NAME)

        val aliceMsg = alice.generateMsg(password)
        val bobMsg = bob.generateMsg(password)

        assertEquals(32, aliceMsg.size)
        assertEquals(32, bobMsg.size)

        val aliceSecret = alice.processMsg(bobMsg)
        val bobSecret = bob.processMsg(aliceMsg)

        assertEquals(64, aliceSecret.size)
        assertArrayEquals(aliceSecret, bobSecret)
    }

    @Test
    fun spake25519_mismatchedPasswordDerivesDifferentSecret() {
        val salt = ByteArray(64) { it.toByte() }
        val alice = Spake25519(Spake25519.Role.ALICE, AdbPairingProtocol.CLIENT_NAME, AdbPairingProtocol.SERVER_NAME)
        val bob = Spake25519(Spake25519.Role.BOB, AdbPairingProtocol.SERVER_NAME, AdbPairingProtocol.CLIENT_NAME)

        val aliceMsg = alice.generateMsg("123456".toByteArray() + salt)
        val bobMsg = bob.generateMsg("654321".toByteArray() + salt)

        val aliceSecret = alice.processMsg(bobMsg)
        val bobSecret = bob.processMsg(aliceMsg)

        assertFalse(aliceSecret.contentEquals(bobSecret))
    }

    @Test
    fun pairingCipher_encryptsAndDecryptsSequentialPackets() {
        val shared = ByteArray(64) { (0xA5 xor it).toByte() }
        val sender = AdbPairingCipher(shared)
        val receiver = AdbPairingCipher(shared)

        val msg1 = "first-peer-info-payload".toByteArray(Charsets.UTF_8)
        val msg2 = "second-peer-info-payload".toByteArray(Charsets.UTF_8)

        val ct1 = sender.encrypt(msg1)
        val ct2 = sender.encrypt(msg2)

        assertArrayEquals(msg1, receiver.decrypt(ct1))
        assertArrayEquals(msg2, receiver.decrypt(ct2))

        // Tampering with ciphertext must fail GCM authentication
        val bad = ct1.copyOf()
        bad[bad.lastIndex] = (bad[bad.lastIndex].toInt() xor 0x01).toByte()
        try {
            receiver.decrypt(bad)
            fail("Expected AEAD authentication failure on tampered packet")
        } catch (_: Exception) {
            // expected
        }
    }

    @Test
    fun pairingProtocol_clientServerRoundTripExchangesPubKeyAndGuid() {
        val exportedKey = ByteArray(64) { (it * 13 + 5).toByte() }
        val clientToServerIn = PipedInputStream(32768)
        val clientToServerOut = PipedOutputStream(clientToServerIn)
        val serverToClientIn = PipedInputStream(32768)
        val serverToClientOut = PipedOutputStream(serverToClientIn)

        val fakePubKey = "QAAAAFakeRsaPublicKeyPayload== dshn@android"
        val expectedGuid = "adb-dshn-device-guid-9876"

        val pool = Executors.newSingleThreadExecutor()
        try {
            val serverFuture = pool.submit<AdbPairingProtocol.PeerInfo> {
                AdbPairingProtocol.exchangeAsServer(
                    inp = clientToServerIn,
                    out = serverToClientOut,
                    pairingCode = "482910",
                    exportedKeyMaterial = exportedKey,
                    serverDeviceGuid = expectedGuid
                )
            }

            val serverPeerInfo = AdbPairingProtocol.exchangeAsClient(
                inp = serverToClientIn,
                out = clientToServerOut,
                pairingCode = "482910",
                exportedKeyMaterial = exportedKey,
                clientPublicKeyLine = fakePubKey
            )

            val clientPeerInfo = serverFuture.get(10, TimeUnit.SECONDS)

            assertEquals(AdbPairingProtocol.PEER_INFO_TYPE_DEVICE_GUID, serverPeerInfo.type)
            assertEquals(expectedGuid, serverPeerInfo.dataAsNullTerminatedString())
            assertEquals(AdbPairingProtocol.PEER_INFO_TYPE_RSA_PUB_KEY, clientPeerInfo.type)
            assertEquals(fakePubKey, clientPeerInfo.dataAsNullTerminatedString())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun pairingProtocol_wrongPairingCodeFailsAuthentication() {
        val exportedKey = ByteArray(64) { (it * 17 + 1).toByte() }
        val clientToServerIn = PipedInputStream(32768)
        val clientToServerOut = PipedOutputStream(clientToServerIn)
        val serverToClientIn = PipedInputStream(32768)
        val serverToClientOut = PipedOutputStream(serverToClientIn)

        val pool = Executors.newSingleThreadExecutor()
        try {
            pool.submit {
                runCatching {
                    AdbPairingProtocol.exchangeAsServer(
                        inp = clientToServerIn,
                        out = serverToClientOut,
                        pairingCode = "111111",
                        exportedKeyMaterial = exportedKey,
                        serverDeviceGuid = "guid-1"
                    )
                }.also {
                    runCatching { serverToClientOut.close() }
                }
            }

            try {
                AdbPairingProtocol.exchangeAsClient(
                    inp = serverToClientIn,
                    out = clientToServerOut,
                    pairingCode = "999999",
                    exportedKeyMaterial = exportedKey,
                    clientPublicKeyLine = "QAAAATestKey== dshn@android"
                )
                fail("Expected pairing failure with mismatched code")
            } catch (e: Exception) {
                assertTrue(e.message != null)
            }
        } finally {
            pool.shutdownNow()
        }
    }
}

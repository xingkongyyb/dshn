package dev.dshn.app.bridge

import android.net.ssl.SSLSockets
import android.os.Build
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.net.ssl.SSLSocket

data class AdbPairingResult(
    val host: String,
    val port: Int,
    val deviceGuid: String,
    val peerInfoType: Int
)

/**
 * Pure Kotlin implementation of Android 11+ Wireless Debugging pairing wire protocol
 * (`packages/modules/adb/pairing_connection/pairing_connection.cpp` + `pairing_auth.cpp`).
 *
 * Allows DSHN to pair directly with the phone's `adbd` Wireless Debugging daemon on-device
 * using a 6-digit pairing code without needing a PC.
 */
internal object AdbPairingProtocol {
    const val CURRENT_HEADER_VERSION: Byte = 1
    const val PACKET_TYPE_SPAKE2_MSG: Byte = 0
    const val PACKET_TYPE_PEER_INFO: Byte = 1

    const val PEER_INFO_TYPE_RSA_PUB_KEY: Byte = 0
    const val PEER_INFO_TYPE_DEVICE_GUID: Byte = 1

    const val HEADER_SIZE: Int = 6
    const val MAX_PEER_INFO_SIZE: Int = 8192
    const val MAX_PAYLOAD_SIZE: Int = MAX_PEER_INFO_SIZE * 2
    const val EXPORTED_KEY_SIZE: Int = 64

    // AOSP tls_connection.cpp: kExportedKeyLabel = "adb-label", length includes NUL terminator (10 bytes)
    const val EXPORTED_KEY_LABEL: String = "adb-label\u0000"

    // AOSP pairing_auth.cpp: kClientName / kServerName (UTF-8, including NUL terminator via sizeof)
    internal val CLIENT_NAME: ByteArray = "adb pair client\u0000".toByteArray(Charsets.US_ASCII)
    internal val SERVER_NAME: ByteArray = "adb pair server\u0000".toByteArray(Charsets.US_ASCII)

    data class PacketHeader(
        val version: Byte,
        val type: Byte,
        val payloadSize: Int
    )

    data class PeerInfo(
        val type: Byte,
        val data: ByteArray
    ) {
        fun dataAsNullTerminatedString(): String {
            val nulIdx = data.indexOf(0)
            val len = if (nulIdx >= 0) nulIdx else data.size
            return String(data, 0, len, Charsets.UTF_8).trim()
        }

        fun encode(): ByteArray {
            val out = ByteArray(MAX_PEER_INFO_SIZE)
            out[0] = type
            val copyLen = minOf(data.size, MAX_PEER_INFO_SIZE - 1)
            System.arraycopy(data, 0, out, 1, copyLen)
            return out
        }

        companion object {
            fun fromRsaPublicKeyLine(publicKeyLine: String): PeerInfo {
                val raw = (publicKeyLine + "\u0000").toByteArray(Charsets.UTF_8)
                require(raw.size <= MAX_PEER_INFO_SIZE - 1) { "ADB public key exceeds PeerInfo capacity" }
                return PeerInfo(PEER_INFO_TYPE_RSA_PUB_KEY, raw)
            }

            fun fromDeviceGuid(guid: String): PeerInfo {
                val raw = (guid + "\u0000").toByteArray(Charsets.UTF_8)
                require(raw.size <= MAX_PEER_INFO_SIZE - 1) { "Device GUID exceeds PeerInfo capacity" }
                return PeerInfo(PEER_INFO_TYPE_DEVICE_GUID, raw)
            }

            fun decode(raw: ByteArray): PeerInfo {
                require(raw.isNotEmpty()) { "Empty PeerInfo payload" }
                val type = raw[0]
                val data = raw.copyOfRange(1, raw.size)
                return PeerInfo(type, data)
            }
        }
    }

    fun writePacket(out: OutputStream, type: Byte, payload: ByteArray) {
        val header = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.BIG_ENDIAN).apply {
            put(CURRENT_HEADER_VERSION)
            put(type)
            putInt(payload.size)
        }.array()
        out.write(header)
        if (payload.isNotEmpty()) out.write(payload)
        out.flush()
    }

    fun readPacket(inp: InputStream): Pair<PacketHeader, ByteArray> {
        val hdrBytes = readExact(inp, HEADER_SIZE)
        val bb = ByteBuffer.wrap(hdrBytes).order(ByteOrder.BIG_ENDIAN)
        val version = bb.get()
        val type = bb.get()
        val payloadSize = bb.int
        if (version != CURRENT_HEADER_VERSION) {
            throw IllegalStateException("Unsupported ADB pairing header version: $version")
        }
        if (payloadSize < 0 || payloadSize > MAX_PAYLOAD_SIZE) {
            throw IllegalStateException("Invalid ADB pairing payload size: $payloadSize")
        }
        val payload = if (payloadSize > 0) readExact(inp, payloadSize) else ByteArray(0)
        return PacketHeader(version, type, payloadSize) to payload
    }

    /**
     * Exports 64-byte RFC 5705 TLS keying material using Android platform API (API 33+)
     * with Conscrypt reflection fallback for Android 11–12 (API 30–32).
     */
    fun exportTlsKeyingMaterial(sslSocket: SSLSocket): ByteArray {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val exported = runCatching {
                SSLSockets.exportKeyingMaterial(sslSocket, EXPORTED_KEY_LABEL, null, EXPORTED_KEY_SIZE)
            }.getOrNull()
            if (exported != null && exported.size == EXPORTED_KEY_SIZE) {
                return exported
            }
        }
        // Android 11-12 (API 30-32): platform Conscrypt exposes static Conscrypt.exportKeyingMaterial
        // or direct method on ConscryptSocketBase.
        val fromConscryptClass = runCatching {
            val cls = Class.forName("com.android.org.conscrypt.Conscrypt")
            val m = cls.getMethod(
                "exportKeyingMaterial",
                SSLSocket::class.java,
                String::class.java,
                ByteArray::class.java,
                Int::class.javaPrimitiveType
            )
            m.invoke(null, sslSocket, EXPORTED_KEY_LABEL, null, EXPORTED_KEY_SIZE) as? ByteArray
        }.getOrNull()
        if (fromConscryptClass != null && fromConscryptClass.size == EXPORTED_KEY_SIZE) {
            return fromConscryptClass
        }
        val fromSocketMethod = runCatching {
            val m = sslSocket.javaClass.getMethod(
                "exportKeyingMaterial",
                String::class.java,
                ByteArray::class.java,
                Int::class.javaPrimitiveType
            )
            m.invoke(sslSocket, EXPORTED_KEY_LABEL, null, EXPORTED_KEY_SIZE) as? ByteArray
        }.getOrNull()
        if (fromSocketMethod != null && fromSocketMethod.size == EXPORTED_KEY_SIZE) {
            return fromSocketMethod
        }
        throw IllegalStateException(
            "TLS exportKeyingMaterial is unavailable on this socket (${sslSocket.javaClass.name})"
        )
    }

    /**
     * Executes the client-side ADB wireless pairing exchange over an established TLS stream
     * once [exportedKeyMaterial] has been extracted.
     */
    fun exchangeAsClient(
        inp: InputStream,
        out: OutputStream,
        pairingCode: String,
        exportedKeyMaterial: ByteArray,
        clientPublicKeyLine: String
    ): PeerInfo {
        val codeBytes = pairingCode.trim().toByteArray(Charsets.UTF_8)
        require(codeBytes.isNotEmpty()) { "Pairing code must not be empty" }
        require(exportedKeyMaterial.size == EXPORTED_KEY_SIZE) {
            "Expected $EXPORTED_KEY_SIZE bytes of TLS keying material, got ${exportedKeyMaterial.size}"
        }
        val password = codeBytes + exportedKeyMaterial

        val spake = Spake25519(
            role = Spake25519.Role.ALICE,
            myName = CLIENT_NAME,
            theirName = SERVER_NAME
        )
        val ourSpakeMsg = spake.generateMsg(password)
        writePacket(out, PACKET_TYPE_SPAKE2_MSG, ourSpakeMsg)

        val (spakeHdr, theirSpakeMsg) = readPacket(inp)
        if (spakeHdr.type != PACKET_TYPE_SPAKE2_MSG) {
            throw IllegalStateException("Expected SPAKE2_MSG packet (0), got ${spakeHdr.type}")
        }
        val sharedKey = spake.processMsg(theirSpakeMsg)
        val cipher = AdbPairingCipher(sharedKey)

        val ourPeerInfo = PeerInfo.fromRsaPublicKeyLine(clientPublicKeyLine).encode()
        val encryptedPeerInfo = cipher.encrypt(ourPeerInfo)
        writePacket(out, PACKET_TYPE_PEER_INFO, encryptedPeerInfo)

        val (peerHdr, theirEncryptedPeerInfo) = readPacket(inp)
        if (peerHdr.type != PACKET_TYPE_PEER_INFO) {
            throw IllegalStateException("Expected PEER_INFO packet (1), got ${peerHdr.type}")
        }
        val decryptedPeerInfo = try {
            cipher.decrypt(theirEncryptedPeerInfo)
        } catch (t: Throwable) {
            throw IllegalStateException("配对码错误或加密校验失败 (Invalid pairing code)", t)
        }
        return PeerInfo.decode(decryptedPeerInfo)
    }

    /**
     * Server-side counterpart used for round-trip unit testing and live verification against `adb pair`.
     */
    internal fun exchangeAsServer(
        inp: InputStream,
        out: OutputStream,
        pairingCode: String,
        exportedKeyMaterial: ByteArray,
        serverDeviceGuid: String
    ): PeerInfo {
        val password = pairingCode.trim().toByteArray(Charsets.UTF_8) + exportedKeyMaterial
        val spake = Spake25519(
            role = Spake25519.Role.BOB,
            myName = SERVER_NAME,
            theirName = CLIENT_NAME
        )
        val ourSpakeMsg = spake.generateMsg(password)
        val (spakeHdr, theirSpakeMsg) = readPacket(inp)
        if (spakeHdr.type != PACKET_TYPE_SPAKE2_MSG) {
            throw IllegalStateException("Expected SPAKE2_MSG from client, got ${spakeHdr.type}")
        }
        writePacket(out, PACKET_TYPE_SPAKE2_MSG, ourSpakeMsg)

        val sharedKey = spake.processMsg(theirSpakeMsg)
        val cipher = AdbPairingCipher(sharedKey)

        val (peerHdr, theirEncryptedPeerInfo) = readPacket(inp)
        if (peerHdr.type != PACKET_TYPE_PEER_INFO) {
            throw IllegalStateException("Expected PEER_INFO from client, got ${peerHdr.type}")
        }
        val clientPeerInfo = PeerInfo.decode(cipher.decrypt(theirEncryptedPeerInfo))
        val serverPeerInfo = PeerInfo.fromDeviceGuid(serverDeviceGuid).encode()
        writePacket(out, PACKET_TYPE_PEER_INFO, cipher.encrypt(serverPeerInfo))
        return clientPeerInfo
    }

    private fun readExact(inp: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var off = 0
        while (off < count) {
            val n = inp.read(buf, off, count - off)
            if (n < 0) throw EOFException("Unexpected EOF during ADB wireless pairing")
            off += n
        }
        return buf
    }
}

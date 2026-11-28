package dev.dshn.app.bridge

import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * HKDF-SHA256 + AES-128-GCM session cipher matching AOSP `adb/pairing_auth/aes_128_gcm.cpp`.
 */
internal class AdbPairingCipher(sharedSecret: ByteArray) {
    private val keySpec: SecretKeySpec
    private var encSequence: Long = 0L
    private var decSequence: Long = 0L

    init {
        val keyBytes = hkdfSha256(
            ikm = sharedSecret,
            salt = ByteArray(0),
            info = HKDF_INFO,
            outputLen = AES_128_KEY_BYTES
        )
        keySpec = SecretKeySpec(keyBytes, "AES")
    }

    fun encrypt(plaintext: ByteArray): ByteArray {
        val nonce = buildSequenceNonce(encSequence)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, nonce))
        val out = cipher.doFinal(plaintext)
        encSequence += 1L
        return out
    }

    fun decrypt(ciphertext: ByteArray): ByteArray {
        val nonce = buildSequenceNonce(decSequence)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, nonce))
        val out = cipher.doFinal(ciphertext)
        decSequence += 1L
        return out
    }

    companion object {
        private const val AES_128_KEY_BYTES = 16
        private const val GCM_NONCE_BYTES = 12
        private const val GCM_TAG_BITS = 128

        // AOSP pairing_auth/aes_128_gcm.cpp:
        // uint8_t info[] = "adb pairing_auth aes-128-gcm key"; sizeof(info) - 1 = 32 bytes
        internal val HKDF_INFO: ByteArray = "adb pairing_auth aes-128-gcm key".toByteArray(Charsets.US_ASCII)

        internal fun buildSequenceNonce(sequence: Long): ByteArray {
            val nonce = ByteArray(GCM_NONCE_BYTES)
            ByteBuffer.wrap(nonce, 0, 8).order(ByteOrder.LITTLE_ENDIAN).putLong(sequence)
            return nonce
        }

        internal fun hkdfSha256(
            ikm: ByteArray,
            salt: ByteArray,
            info: ByteArray,
            outputLen: Int
        ): ByteArray {
            val effectiveSalt = if (salt.isEmpty()) ByteArray(32) else salt
            val prk = hmacSha256(effectiveSalt, ikm)
            val result = ByteArray(outputLen)
            var t = ByteArray(0)
            var offset = 0
            var counter = 1
            while (offset < outputLen) {
                val input = ByteArray(t.size + info.size + 1)
                System.arraycopy(t, 0, input, 0, t.size)
                System.arraycopy(info, 0, input, t.size, info.size)
                input[input.size - 1] = counter.toByte()
                t = hmacSha256(prk, input)
                val take = minOf(t.size, outputLen - offset)
                System.arraycopy(t, 0, result, offset, take)
                offset += take
                counter++
            }
            return result
        }

        private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            return mac.doFinal(data)
        }
    }
}

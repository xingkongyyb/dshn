package dev.dshn.app.bridge

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Pure Kotlin implementation of BoringSSL's SPAKE2 over Ed25519 (`crypto/curve25519/spake25519.cc`),
 * wire-compatible with AOSP `adb pair` (`pairing_auth.cpp`).
 *
 * Uses extended twisted Edwards coordinates `(X:Y:Z:T)` over `p = 2^255 - 19` with zero native
 * or third-party dependencies so both Android devices (API 30+) and JVM unit tests execute the
 * exact same implementation.
 */
internal class Spake25519(
    val role: Role,
    myName: ByteArray,
    theirName: ByteArray,
    private val random: SecureRandom = SecureRandom()
) {
    enum class Role { ALICE, BOB }

    private val myNameBytes = myName.copyOf()
    private val theirNameBytes = theirName.copyOf()

    private var state: State = State.INITIAL
    private var privateKey: ByteArray? = null
    private var passwordHash: ByteArray? = null
    private var passwordScalar: ByteArray? = null
    private var myMsg: ByteArray? = null

    private enum class State { INITIAL, MSG_GENERATED, DONE }

    fun generateMsg(password: ByteArray, fixedPrivateKeyForTest: ByteArray? = null): ByteArray {
        check(state == State.INITIAL) { "SPAKE2 message already generated" }

        val priv = if (fixedPrivateKeyForTest != null) {
            require(fixedPrivateKeyForTest.size == 32) { "private key must be 32 bytes" }
            fixedPrivateKeyForTest.copyOf()
        } else {
            ByteArray(32).also { random.nextBytes(it) }
        }
        // Standard BoringSSL/Ed25519 scalar clamping: multiple of cofactor 8, top bit set.
        priv[0] = (priv[0].toInt() and 248).toByte()
        priv[31] = ((priv[31].toInt() and 63) or 64).toByte()
        privateKey = priv

        val pwdHash = MessageDigest.getInstance("SHA-512").digest(password)
        val pwdScalar = reduceScalar64Le(pwdHash)
        passwordHash = pwdHash
        passwordScalar = pwdScalar

        val privInt = leBytesToUnsignedBigInt(priv)
        val pwdInt = leBytesToUnsignedBigInt(pwdScalar)

        val pub = EdPoint.BASE.scalarMul(privInt)
        val blindPoint = if (role == Role.ALICE) POINT_M else POINT_N
        val mask = blindPoint.scalarMul(pwdInt)
        val msg = pub.add(mask).encode()

        myMsg = msg
        state = State.MSG_GENERATED
        return msg.copyOf()
    }

    fun processMsg(theirMsg: ByteArray): ByteArray {
        check(state == State.MSG_GENERATED) { "SPAKE2 generateMsg must be called before processMsg" }
        require(theirMsg.size == 32) { "Invalid SPAKE2 message size: ${theirMsg.size}" }

        val priv = privateKey ?: error("Missing SPAKE2 private key")
        val pwdHash = passwordHash ?: error("Missing SPAKE2 password hash")
        val pwdScalar = passwordScalar ?: error("Missing SPAKE2 password scalar")
        val ownMsg = myMsg ?: error("Missing SPAKE2 local message")

        val theirPoint = EdPoint.decode(theirMsg)
            ?: throw IllegalArgumentException("Invalid Ed25519 point in SPAKE2 message")

        val pwdInt = leBytesToUnsignedBigInt(pwdScalar)
        val privInt = leBytesToUnsignedBigInt(priv)

        val peerBlindPoint = if (role == Role.ALICE) POINT_N else POINT_M
        val mask = peerBlindPoint.scalarMul(pwdInt)
        val unmasked = theirPoint.add(mask.negate())

        val sharedPoint = unmasked.scalarMul(privInt)
        val kBytes = sharedPoint.encode()

        val md = MessageDigest.getInstance("SHA-512")
        if (role == Role.ALICE) {
            updateWithLengthPrefix(md, myNameBytes)
            updateWithLengthPrefix(md, theirNameBytes)
            updateWithLengthPrefix(md, ownMsg)
            updateWithLengthPrefix(md, theirMsg)
        } else {
            updateWithLengthPrefix(md, theirNameBytes)
            updateWithLengthPrefix(md, myNameBytes)
            updateWithLengthPrefix(md, theirMsg)
            updateWithLengthPrefix(md, ownMsg)
        }
        updateWithLengthPrefix(md, kBytes)
        // BoringSSL spake25519.cc hashes the full 64-byte SHA-512(password) digest here.
        updateWithLengthPrefix(md, pwdHash)

        state = State.DONE
        return md.digest()
    }

    internal data class EdPoint(
        val x: BigInteger,
        val y: BigInteger,
        val z: BigInteger,
        val t: BigInteger
    ) {
        fun negate(): EdPoint = EdPoint(modP(P.subtract(x)), y, z, modP(P.subtract(t)))

        /** Unified complete addition on twisted Edwards curve `-x^2 + y^2 = 1 + d*x^2*y^2`. */
        fun add(other: EdPoint): EdPoint {
            val a = modP(modP(y.subtract(x)).multiply(modP(other.y.subtract(other.x))))
            val b = modP(modP(y.add(x)).multiply(modP(other.y.add(other.x))))
            val c = modP(TWO_D.multiply(t).multiply(other.t))
            val d = modP(TWO.multiply(z).multiply(other.z))
            val e = modP(b.subtract(a))
            val f = modP(d.subtract(c))
            val g = modP(d.add(c))
            val h = modP(b.add(a))
            return EdPoint(
                x = modP(e.multiply(f)),
                y = modP(g.multiply(h)),
                z = modP(f.multiply(g)),
                t = modP(e.multiply(h))
            )
        }

        fun scalarMul(scalar: BigInteger): EdPoint {
            var res = IDENTITY
            var addend = this
            val bits = scalar.bitLength()
            for (i in 0 until bits) {
                if (scalar.testBit(i)) {
                    res = res.add(addend)
                }
                addend = addend.add(addend)
            }
            return res
        }

        fun encode(): ByteArray {
            val zInv = z.modInverse(P)
            val ax = modP(x.multiply(zInv))
            val ay = modP(y.multiply(zInv))
            val out = unsignedBigIntToLe32(ay)
            if (ax.testBit(0)) {
                out[31] = (out[31].toInt() or 0x80).toByte()
            }
            return out
        }

        companion object {
            val IDENTITY = EdPoint(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)

            val BASE: EdPoint by lazy {
                val y = modP(BigInteger.valueOf(4).multiply(BigInteger.valueOf(5).modInverse(P)))
                val x = recoverX(y, sign = 0) ?: error("Failed to derive Ed25519 base point")
                EdPoint(x, y, BigInteger.ONE, modP(x.multiply(y)))
            }

            fun decode(bytes: ByteArray): EdPoint? {
                if (bytes.size != 32) return null
                val sign = (bytes[31].toInt() ushr 7) and 1
                val copy = bytes.copyOf()
                copy[31] = (copy[31].toInt() and 0x7F).toByte()
                val y = leBytesToUnsignedBigInt(copy)
                if (y >= P) return null
                val x = recoverX(y, sign) ?: return null
                return EdPoint(x, y, BigInteger.ONE, modP(x.multiply(y)))
            }

            private fun recoverX(y: BigInteger, sign: Int): BigInteger? {
                val y2 = modP(y.multiply(y))
                val u = modP(y2.subtract(BigInteger.ONE))
                val v = modP(D.multiply(y2).add(BigInteger.ONE))
                val v3 = modP(v.multiply(v).multiply(v))
                val v7 = modP(v3.multiply(v3).multiply(v))
                val uv3 = modP(u.multiply(v3))
                val uv7 = modP(u.multiply(v7))
                var x = modP(uv3.multiply(uv7.modPow(P_MINUS_5_DIV_8, P)))
                val vx2 = modP(v.multiply(modP(x.multiply(x))))
                if (vx2 != u) {
                    val negU = modP(P.subtract(u))
                    if (vx2 == negU) {
                        x = modP(x.multiply(SQRT_M1))
                    } else {
                        return null
                    }
                }
                if (x == BigInteger.ZERO && sign == 1) return null
                if ((if (x.testBit(0)) 1 else 0) != sign) {
                    x = modP(P.subtract(x))
                }
                return x
            }
        }
    }

    companion object {
        // Ed25519 prime p = 2^255 - 19
        private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
        private val TWO: BigInteger = BigInteger.valueOf(2)
        // Ed25519 subgroup order L = 2^252 + 27742317777372353535851937790883648493
        private val L: BigInteger = BigInteger.ONE.shiftLeft(252)
            .add(BigInteger("27742317777372353535851937790883648493"))
        // d = -121665 / 121666 mod p
        private val D: BigInteger = modP(
            BigInteger.valueOf(-121665).multiply(BigInteger.valueOf(121666).modInverse(P))
        )
        private val TWO_D: BigInteger = modP(D.shiftLeft(1))
        private val P_MINUS_5_DIV_8: BigInteger = P.subtract(BigInteger.valueOf(5)).shiftRight(3)
        private val SQRT_M1: BigInteger = TWO.modPow(P.subtract(BigInteger.ONE).shiftRight(2), P)

        // BoringSSL SPAKE2 Ed25519 generator constants M and N (`crypto/curve25519/spake25519.cc`)
        private val M_BYTES = hexToBytes("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e")
        private val N_BYTES = hexToBytes("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778")

        internal val POINT_M: EdPoint by lazy {
            EdPoint.decode(M_BYTES) ?: error("Invalid BoringSSL SPAKE2 M constant")
        }
        internal val POINT_N: EdPoint by lazy {
            EdPoint.decode(N_BYTES) ?: error("Invalid BoringSSL SPAKE2 N constant")
        }

        private fun modP(v: BigInteger): BigInteger {
            val r = v.remainder(P)
            return if (r.signum() < 0) r.add(P) else r
        }

        internal fun reduceScalar64Le(bytes64: ByteArray): ByteArray {
            val v = leBytesToUnsignedBigInt(bytes64).mod(L)
            return unsignedBigIntToLe32(v)
        }

        internal fun leBytesToUnsignedBigInt(le: ByteArray): BigInteger =
            BigInteger(1, le.reversedArray())

        internal fun unsignedBigIntToLe32(v: BigInteger): ByteArray {
            val be = v.toByteArray()
            val out = ByteArray(32)
            var outIdx = 0
            for (i in be.lastIndex downTo 0) {
                if (outIdx >= 32) break
                out[outIdx++] = be[i]
            }
            return out
        }

        private fun updateWithLengthPrefix(md: MessageDigest, data: ByteArray) {
            val lenLe = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(data.size.toLong()).array()
            md.update(lenLe)
            md.update(data)
        }

        private fun hexToBytes(hex: String): ByteArray {
            val len = hex.length / 2
            val out = ByteArray(len)
            for (i in 0 until len) {
                out[i] = ((Character.digit(hex[i * 2], 16) shl 4) or Character.digit(hex[i * 2 + 1], 16)).toByte()
            }
            return out
        }
    }
}

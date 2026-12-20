// Authenticated DESFire EV1 session with AES. The handshake follows the
// challenge-response described by NXP and implemented in the Proxmark3 client:
// the card sends E(RndB), the reader answers E(RndA || RndB') in the same CBC
// chain, and the card returns E(RndA'). The session key is 4-byte interleaved
// halves of the two random values.
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.farmacia.pm3android.nfc.inspect

import com.farmacia.pm3android.nfc.NfcErrorCode
import java.security.SecureRandom

/** Communication mode of a DESFire file, from GetFileSettings. */
enum class DesfireCommMode {
    PLAIN,
    MACED,
    ENCRYPTED,
}

/** The card refused the key or the handshake did not verify. */
class DesfireAuthException(
    message: String,
    override val errorCode: com.farmacia.pm3android.nfc.NfcErrorCode? = null,
    override val errorArgs: List<Any> = emptyList(),
) : Exception(message), com.farmacia.pm3android.nfc.CodedNfcError

class DesfireSession internal constructor(
    internal val sessionKey: ByteArray,
    initialIv: ByteArray,
    private val legacyDes: Boolean = false,
) {

    private var iv: ByteArray = initialIv.copyOf()

    /**
     * Sends one authenticated command. In MACed mode (AES) the response MAC is
     * verified and stripped; legacy DES/3DES sessions read plain/authenticated
     * payloads without AES-CMAC chaining.
     */
    fun command(
        client: DesfireClient,
        ins: Int,
        data: ByteArray,
        mode: DesfireCommMode,
    ): ByteArray {
        require(mode != DesfireCommMode.ENCRYPTED) {
            "encrypted files are not supported yet"
        }
        if (legacyDes && mode == DesfireCommMode.MACED) {
            // Never silently strip a legacy DES/3DES MAC without verifying it.
            throw DesfireException(
                0,
                "DESFire DES/3DES: legacy MAC verification not supported",
                errorCode = NfcErrorCode.DESFIRE_LEGACY_MAC_UNSUPPORTED,
            )
        }
        val useAesMac = mode == DesfireCommMode.MACED && !legacyDes
        val payload = if (useAesMac) {
            val commandMac = DesfireCrypto.cmac(
                sessionKey,
                iv,
                byteArrayOf(ins.toByte()) + data,
            )
            iv = commandMac.iv
            data + commandMac.mac.copyOf(MAC_LENGTH)
        } else {
            data
        }

        val frame = client.exchange(ins, payload)
        if (!frame.ok) {
            val hexStatus = "0x%02X".format(frame.status and 0xFF)
            throw DesfireException(
                frame.status,
                "DESFire: status $hexStatus",
                errorCode = NfcErrorCode.DESFIRE_STATUS_ERROR,
                errorArgs = listOf(hexStatus),
            )
        }
        if (!useAesMac) return frame.data
        if (frame.data.size < MAC_LENGTH) {
            throw DesfireException(
                0,
                "DESFire: response MAC too short (${frame.data.size} bytes)",
                errorCode = NfcErrorCode.DESFIRE_MAC_SHORT,
                errorArgs = listOf(frame.data.size),
            )
        }

        val body = frame.data.copyOfRange(0, frame.data.size - MAC_LENGTH)
        val received = frame.data.copyOfRange(frame.data.size - MAC_LENGTH, frame.data.size)
        val expected = DesfireCrypto.cmac(
            sessionKey,
            iv,
            body + byteArrayOf(0x00),
        )
        iv = expected.iv
        if (!expected.mac.copyOf(MAC_LENGTH).contentEquals(received)) {
            throw DesfireException(
                0,
                "DESFire: invalid response MAC",
                errorCode = NfcErrorCode.DESFIRE_MAC_INVALID,
            )
        }
        return body
    }

    companion object {

        const val MAC_LENGTH = 8

        private const val AUTH_LEGACY = 0x0A
        private const val AUTH_ISO_3DES = 0x1A
        private const val AUTH_AES = 0xAA
        private const val ADDITIONAL_FRAME = 0xAF

        private val ZERO = ByteArray(DesfireCrypto.BLOCK)
        private val ZERO_8 = ByteArray(8)
        private val RANDOM = SecureRandom()

        /**
         * Authenticates with a 16-byte AES key (or falls back to 2K3DES `0x1A` / `0x0A`
         * when the card rejects `0xAA`, and directly uses DES `0x0A` for 8-byte keys
         * such as factory `0000000000000000`).
         */
        fun authenticate(
            client: DesfireClient,
            keyNo: Int,
            key: ByteArray,
            randomSource: () -> ByteArray = { ByteArray(DesfireCrypto.BLOCK).also(RANDOM::nextBytes) },
        ): DesfireSession {
            if (key.size == 8) {
                return authenticateDes(client, keyNo, key + key, singleDes = true, randomSource = randomSource)
            }
            require(key.size == DesfireCrypto.BLOCK) { "key must be 8 or 16 bytes" }

            val first = client.exchange(AUTH_AES, byteArrayOf(keyNo.toByte()))
            if (!first.additional || first.data.size != DesfireCrypto.BLOCK) {
                if (first.authError) {
                    throw DesfireAuthException(
                        "DESFire: key rejected",
                        errorCode = NfcErrorCode.DESFIRE_KEY_REJECTED,
                    )
                }
                // Card may be configured for 2K3DES instead of AES on this application:
                val singleDes = key.copyOfRange(0, 8).contentEquals(key.copyOfRange(8, 16))
                return authenticateDes(client, keyNo, key, singleDes = singleDes, randomSource = randomSource)
            }

            val encRndB = first.data
            val rndB = DesfireCrypto.aesDecryptCbc(key, ZERO, encRndB)
            val rndA = randomSource()
            if (rndA.size != DesfireCrypto.BLOCK) {
                throw DesfireAuthException(
                    "DESFire: invalid RndA length",
                    errorCode = NfcErrorCode.DESFIRE_RNDA_LENGTH,
                )
            }

            val encBoth = DesfireCrypto.aesEncryptCbc(
                key,
                encRndB,
                rndA + DesfireCrypto.rotateLeft(rndB),
            )
            val second = client.exchange(ADDITIONAL_FRAME, encBoth)
            if (second.authError) {
                throw DesfireAuthException(
                    "DESFire: key rejected",
                    errorCode = NfcErrorCode.DESFIRE_KEY_REJECTED,
                )
            }
            if (!second.ok || second.data.size != DesfireCrypto.BLOCK) {
                throw DesfireAuthException(
                    "DESFire: reader verification failed",
                    errorCode = NfcErrorCode.DESFIRE_VERIFY_FAILED,
                )
            }

            val ivAfter = encBoth.copyOfRange(DesfireCrypto.BLOCK, DesfireCrypto.BLOCK * 2)
            val expected = DesfireCrypto.aesDecryptCbc(key, ivAfter, second.data)
            if (!expected.contentEquals(DesfireCrypto.rotateLeft(rndA))) {
                throw DesfireAuthException(
                    "DESFire: tag did not confirm key",
                    errorCode = NfcErrorCode.DESFIRE_TAG_NO_CONFIRM,
                )
            }

            val sessionKey = rndA.copyOfRange(0, 4) +
                rndB.copyOfRange(0, 4) +
                rndA.copyOfRange(12, 16) +
                rndB.copyOfRange(12, 16)
            return DesfireSession(sessionKey, ZERO)
        }

        private fun authenticateDes(
            client: DesfireClient,
            keyNo: Int,
            key16: ByteArray,
            singleDes: Boolean,
            randomSource: () -> ByteArray,
        ): DesfireSession {
            // Try ISO 2K3DES (0x1A) first, then native DESFire 0x0A.
            val isoFirst = client.exchange(AUTH_ISO_3DES, byteArrayOf(keyNo.toByte()))
            val useIso = isoFirst.additional && isoFirst.data.size == 8
            val first = if (useIso) isoFirst else client.exchange(AUTH_LEGACY, byteArrayOf(keyNo.toByte()))
            if (!first.additional || first.data.size != 8) {
                throw DesfireAuthException(
                    "DESFire DES/3DES: key rejected",
                    errorCode = NfcErrorCode.DESFIRE_KEY_REJECTED,
                )
            }
            val key24 = key16 + key16.copyOfRange(0, 8)
            val cipher = javax.crypto.Cipher.getInstance("DESede/CBC/NoPadding")
            val spec = javax.crypto.spec.SecretKeySpec(key24, "DESede")
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, spec, javax.crypto.spec.IvParameterSpec(ZERO_8))
            val rndB = cipher.doFinal(first.data)
            val rndARaw = randomSource()
            val rndA = if (rndARaw.size >= 8) rndARaw.copyOf(8) else ByteArray(8).also(RANDOM::nextBytes)
            val rndBRot = rndB.copyOfRange(1, 8) + rndB[0]

            val encBoth = if (useIso) {
                cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, spec, javax.crypto.spec.IvParameterSpec(first.data))
                cipher.doFinal(rndA + rndBRot)
            } else {
                // Native DESFire 0x0A uses "send mode" (decrypt operation with zero IV chaining)
                cipher.init(javax.crypto.Cipher.DECRYPT_MODE, spec, javax.crypto.spec.IvParameterSpec(ZERO_8))
                val b1 = cipher.doFinal(rndA)
                val xored = ByteArray(8) { i -> (rndBRot[i].toInt() xor b1[i].toInt()).toByte() }
                cipher.init(javax.crypto.Cipher.DECRYPT_MODE, spec, javax.crypto.spec.IvParameterSpec(ZERO_8))
                b1 + cipher.doFinal(xored)
            }

            val second = client.exchange(ADDITIONAL_FRAME, encBoth)
            if (second.authError) {
                throw DesfireAuthException(
                    "DESFire DES/3DES: key rejected",
                    errorCode = NfcErrorCode.DESFIRE_KEY_REJECTED,
                )
            }
            if (!second.ok || second.data.size != 8) {
                throw DesfireAuthException(
                    "DESFire DES/3DES: verification failed",
                    errorCode = NfcErrorCode.DESFIRE_VERIFY_FAILED,
                )
            }

            // Mutual authentication: verify RndA' returned by the card.
            val verifyIv = if (useIso) encBoth.copyOfRange(8, 16) else ZERO_8
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, spec, javax.crypto.spec.IvParameterSpec(verifyIv))
            val rndAPrime = cipher.doFinal(second.data)
            val expectedRndA = rndA.copyOfRange(1, 8) + rndA[0]
            if (!rndAPrime.contentEquals(expectedRndA)) {
                throw DesfireAuthException(
                    "DESFire DES/3DES: tag did not confirm key",
                    errorCode = NfcErrorCode.DESFIRE_TAG_NO_CONFIRM,
                )
            }

            val sessionKey = if (singleDes) {
                val half = rndA.copyOfRange(0, 4) + rndB.copyOfRange(0, 4)
                half + half
            } else {
                rndA.copyOfRange(0, 4) + rndB.copyOfRange(0, 4) +
                    rndA.copyOfRange(4, 8) + rndB.copyOfRange(4, 8)
            }
            return DesfireSession(sessionKey, ZERO_8, legacyDes = true)
        }
    }
}

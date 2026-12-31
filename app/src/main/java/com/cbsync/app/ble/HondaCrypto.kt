package com.cbsync.app.ble

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAKeyGenParameterSpec
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

class HondaCryptoException(message: String) : Exception(message)

data class KeyValidationResult(val counter: Int)

/**
 * Stack A security handshake:
 * - RSA-1024 raw modulus exchange (0x02 || 128-byte unsigned modulus)
 * - response decrypt RSA/ECB/NoPadding, split padding[0..110), key[110..126), CRC16[126..128)
 * - CRC-16/ARC reflected polynomial 0xA001, little-endian
 * - validation plaintext 0x03 || CRC16_LE(0x03), AES-128-ECB-PKCS7, write 0x01 0x00 || ciphertext
 * - response drop 2 bytes, decrypt, status 0x01 + 4-byte LE counter
 */
object HondaCrypto {
    private const val AES_KEY_SIZE = 16
    private const val RSA_MODULUS_SIZE = 128
    private const val VALIDATION_NONCE = 0x03

    fun crc16(data: ByteArray): Int {
        var crc = 0
        for (byte in data) {
            crc = crc xor (byte.toInt() and 0xFF)
            repeat(8) {
                crc = if ((crc and 1) != 0) {
                    (crc ushr 1) xor 0xA001
                } else {
                    crc ushr 1
                }
            }
        }
        return crc and 0xFFFF
    }

    fun crc16Le(data: ByteArray): ByteArray {
        val crc = crc16(data)
        return byteArrayOf((crc and 0xFF).toByte(), ((crc ushr 8) and 0xFF).toByte())
    }

    fun generateRsaKeyPair(): KeyPair {
        val generator = KeyPairGenerator.getInstance("RSA")
        generator.initialize(RSAKeyGenParameterSpec(1024, RSAKeyGenParameterSpec.F4))
        return generator.generateKeyPair()
    }

    fun buildRsaExchangeWrite(keyPair: KeyPair): ByteArray {
        val publicKey = keyPair.public as? RSAPublicKey
            ?: throw HondaCryptoException("Generated key is not RSA")
        val raw = publicKey.modulus.toByteArray()
        val unsigned = if (raw.size > 1 && raw[0] == 0.toByte()) {
            raw.copyOfRange(1, raw.size)
        } else {
            raw
        }
        if (unsigned.size > RSA_MODULUS_SIZE) {
            throw HondaCryptoException("Unexpected RSA modulus size ${unsigned.size}")
        }
        val modulus = ByteArray(RSA_MODULUS_SIZE)
        System.arraycopy(unsigned, 0, modulus, RSA_MODULUS_SIZE - unsigned.size, unsigned.size)
        val out = ByteArray(1 + RSA_MODULUS_SIZE)
        out[0] = 0x02
        System.arraycopy(modulus, 0, out, 1, RSA_MODULUS_SIZE)
        return out
    }

    fun parseSecureExchangeResponse(privateKey: PrivateKey, encrypted: ByteArray): ByteArray {
        if (encrypted.size != RSA_MODULUS_SIZE) {
            throw HondaCryptoException("Invalid RSA response length ${encrypted.size}")
        }
        val cipher = Cipher.getInstance("RSA/ECB/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, privateKey)
        val plain = cipher.doFinal(encrypted)
        if (plain.size != RSA_MODULUS_SIZE) {
            throw HondaCryptoException("Invalid decrypted RSA length ${plain.size}")
        }
        val aesKey = plain.copyOfRange(110, 126)
        val suppliedCrc = plain.copyOfRange(126, 128)
        val expectedCrc = crc16Le(aesKey)
        if (!MessageDigest.isEqual(expectedCrc, suppliedCrc)) {
            throw HondaCryptoException("AES key CRC mismatch")
        }
        return aesKey
    }

    fun buildValidationWrite(key: ByteArray, requestId: Int = 1): ByteArray {
        val plaintext = byteArrayOf(VALIDATION_NONCE.toByte()) + crc16Le(byteArrayOf(VALIDATION_NONCE.toByte()))
        val ciphertext = encryptAesEcbPkcs7(key, plaintext)
        val out = ByteArray(2 + ciphertext.size)
        out[0] = (requestId and 0xFF).toByte()
        out[1] = ((requestId ushr 8) and 0xFF).toByte()
        System.arraycopy(ciphertext, 0, out, 2, ciphertext.size)
        return out
    }

    fun parseValidationResponse(key: ByteArray, response: ByteArray): KeyValidationResult {
        if (response.size <= 2) {
            throw HondaCryptoException("Invalid validation response length ${response.size}")
        }
        val encrypted = response.copyOfRange(2, response.size)
        val plain = try {
            decryptAesEcb(key, encrypted, pkcs7 = true)
        } catch (_: Throwable) {
            decryptAesEcb(key, encrypted, pkcs7 = false)
        }
        if (plain.size < 5) {
            throw HondaCryptoException("Validation plaintext too short (${plain.size})")
        }
        val status = plain[0].toInt() and 0xFF
        if (status != 0x01) {
            throw HondaCryptoException("Key validation failed with status $status")
        }
        val counter = ByteBuffer.wrap(plain, 1, 4).order(ByteOrder.LITTLE_ENDIAN).int
        return KeyValidationResult(counter)
    }

    fun encryptAesEcbPkcs7(key: ByteArray, plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/ECB/PKCS7Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        return cipher.doFinal(plaintext)
    }

    fun decryptAesEcb(key: ByteArray, ciphertext: ByteArray, pkcs7: Boolean): ByteArray {
        val transformation = if (pkcs7) "AES/ECB/PKCS7Padding" else "AES/ECB/NoPadding"
        val cipher = Cipher.getInstance(transformation)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))
        return cipher.doFinal(ciphertext)
    }

    /** Exposed for tests/debug: unsigned modulus bytes without the leading command byte. */
    fun unsignedBigEndianModulus(value: BigInteger): ByteArray {
        val raw = value.toByteArray()
        return if (raw.size > 1 && raw[0] == 0.toByte()) raw.copyOfRange(1, raw.size) else raw
    }
}

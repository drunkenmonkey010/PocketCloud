package com.example.pocketcloudappforsharing.util

import android.util.Base64
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.IvParameterSpec
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object AESUtils {
    private const val AES_MODE = "AES/CBC/PKCS5Padding"
    private const val AES_KEY_SIZE_BITS = 256
    private const val IV_LENGTH_BYTES = 16

    fun generateKey(): SecretKey {
        val keyGen = KeyGenerator.getInstance("AES")
        keyGen.init(AES_KEY_SIZE_BITS)
        return keyGen.generateKey()
    }

    fun keyToBase64(key: SecretKey): String = Base64.encodeToString(key.encoded, Base64.NO_WRAP)

    fun base64ToKey(b64: String): SecretKey = javax.crypto.spec.SecretKeySpec(
        Base64.decode(b64, Base64.NO_WRAP),
        "AES"
    )

    fun deriveKeyFromPin(pin: String): SecretKey {
        // Simple KDF from 6-digit PIN; not high security but sufficient for pairing
        val salt = "PocketCloud-v1".toByteArray()
        val spec = PBEKeySpec(pin.toCharArray(), salt, 10000, AES_KEY_SIZE_BITS)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val bytes = factory.generateSecret(spec).encoded
        return SecretKeySpec(bytes, "AES")
    }

    fun encryptStream(plainIn: InputStream, cipherOut: OutputStream, key: SecretKey) {
        val iv = ByteArray(IV_LENGTH_BYTES)
        SecureRandom().nextBytes(iv)
        cipherOut.write(iv)
        val cipher = Cipher.getInstance(AES_MODE)
        cipher.init(Cipher.ENCRYPT_MODE, key, IvParameterSpec(iv))
        CipherInputStream(plainIn, cipher).use { cis ->
            cis.copyTo(cipherOut)
        }
    }

    fun decryptStream(cipherIn: InputStream, plainOut: OutputStream, key: SecretKey) {
        val iv = ByteArray(IV_LENGTH_BYTES)
        val read = cipherIn.read(iv)
        require(read == IV_LENGTH_BYTES) { "Invalid IV" }
        val cipher = Cipher.getInstance(AES_MODE)
        cipher.init(Cipher.DECRYPT_MODE, key, IvParameterSpec(iv))
        CipherInputStream(cipherIn, cipher).use { cis ->
            cis.copyTo(plainOut)
        }
    }
}


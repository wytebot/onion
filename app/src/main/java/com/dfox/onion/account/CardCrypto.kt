package com.dfox.onion.account

import android.util.Base64
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Client-side Flutterwave field encryption. The key is the public payment-encryption key, never a server secret. */
object CardCrypto {
    private val random = SecureRandom()
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghjkmnpqrstuvwxyz23456789"

    fun nonce(): String = buildString(12) { repeat(12) { append(ALPHABET[random.nextInt(ALPHABET.length)]) } }

    fun encrypt(value: String, nonce: String, base64Key: String): String {
        require(nonce.length == 12 && nonce.all { it.isLetterOrDigit() }) { "Invalid encryption nonce" }
        val key = Base64.decode(base64Key, Base64.DEFAULT)
        require(key.size == 16 || key.size == 24 || key.size == 32) { "Flutterwave encryption key must decode to 16, 24 or 32 bytes" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce.toByteArray(Charsets.UTF_8)))
        return Base64.encodeToString(cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }
}

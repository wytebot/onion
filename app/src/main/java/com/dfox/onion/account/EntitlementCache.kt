package com.dfox.onion.account

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Tamper-resistant, expiry-limited offline display cache. It never authorizes a premium export. */
class EntitlementCache(context: Context) {
    data class Entry(val expiresAt: Long, val plan: String?, val serverTime: Long, val usdNgnRate: Double)

    private val prefs = context.applicationContext.getSharedPreferences("onion_pro_entitlement", Context.MODE_PRIVATE)
    private val alias = "onion.pro.entitlement.v1"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build())
        return generator.generateKey()
    }

    @Synchronized fun read(): Entry? {
        val encoded = prefs.getString("blob", null) ?: return null
        return runCatching {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            require(bytes.size > 12)
            val iv = bytes.copyOfRange(0, 12)
            val encrypted = bytes.copyOfRange(12, bytes.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            val json = JSONObject(String(cipher.doFinal(encrypted), Charsets.UTF_8))
            val plan = json.optString("plan").takeIf { it.isNotBlank() && it != "null" }
            Entry(json.optLong("expiresAt"), plan, json.optLong("serverTime"), json.optDouble("usdNgnRate", 1500.0).takeIf { it > 0 } ?: 1500.0)
        }.getOrElse { clear(); null }
    }

    @Synchronized fun save(expiresAt: Long, plan: String?, serverTime: Long, rate: Double) {
        runCatching {
            val highWater = maxOf(serverTime, read()?.serverTime ?: 0L)
            val json = JSONObject().put("expiresAt", expiresAt).put("plan", plan ?: JSONObject.NULL)
                .put("serverTime", highWater).put("usdNgnRate", rate.takeIf { it > 0 } ?: 1500.0)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val blob = cipher.iv + cipher.doFinal(json.toString().toByteArray(Charsets.UTF_8))
            prefs.edit().putString("blob", Base64.encodeToString(blob, Base64.NO_WRAP)).apply()
        }
    }

    @Synchronized fun clear() { prefs.edit().clear().apply() }
}

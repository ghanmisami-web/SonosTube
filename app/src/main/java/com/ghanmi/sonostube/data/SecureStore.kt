package com.ghanmi.sonostube.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores secrets (the YouTube API key) encrypted with an AES-256-GCM key that lives in the
 * Android Keystore and never leaves secure hardware. No passwords are ever stored.
 */
class SecureStore(context: Context) {
    private val prefs = context.getSharedPreferences("secure", Context.MODE_PRIVATE)
    private val alias = "sonostube_master"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun put(name: String, value: String?) {
        if (value.isNullOrEmpty()) {
            prefs.edit().remove(name).apply(); return
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val enc = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val blob = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(enc, Base64.NO_WRAP)
        prefs.edit().putString(name, blob).apply()
    }

    fun get(name: String): String? {
        val blob = prefs.getString(name, null) ?: return null
        return try {
            val (ivB, encB) = blob.split(":", limit = 2)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(ivB, Base64.NO_WRAP)))
            String(cipher.doFinal(Base64.decode(encB, Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }

    fun clearAll() = prefs.edit().clear().apply()
}

/** Non-secret app settings. */
class AppPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("app", Context.MODE_PRIVATE)
    var lastSpeakerUuid: String?
        get() = prefs.getString("last_speaker", null)
        set(v) = prefs.edit().putString("last_speaker", v).apply()
    var lastSpeakerIp: String?
        get() = prefs.getString("last_ip", null)
        set(v) = prefs.edit().putString("last_ip", v).apply()
    var ytmSerial: String?
        get() = prefs.getString("ytm_sn", null)
        set(v) = prefs.edit().putString("ytm_sn", v).apply()
    var ytmTemplate: String?
        get() = prefs.getString("ytm_tpl", null)
        set(v) = prefs.edit().putString("ytm_tpl", v).apply()
    var ytmDesc: String?
        get() = prefs.getString("ytm_desc", null)
        set(v) = prefs.edit().putString("ytm_desc", v).apply()
    var ytmMetaTemplate: String?
        get() = prefs.getString("ytm_mdtpl", null)
        set(v) = prefs.edit().putString("ytm_mdtpl", v).apply()
    var recentSearches: List<String>
        get() = prefs.getString("recent", "").orEmpty().split('\n').filter { it.isNotBlank() }
        set(v) = prefs.edit().putString("recent", v.take(10).joinToString("\n")).apply()
}

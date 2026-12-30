package com.yt2txt.app.gemini

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores Gemini API key encrypted with Android Keystore AES-256-GCM,
 * plus cached Free Tier models, selected model, and per-session Free Tier consent.
 * Never logs secrets.
 */
class GeminiSettingsStore(context: Context) {

    companion object {
        private const val PREFS_NAME = "yt2txt_gemini_secure_prefs"
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "yt2txt_gemini_api_key_aes_v1"
        private const val KEY_API_KEY_ENC = "enc_api_key"
        private const val KEY_MODEL_CACHE = "cached_models_json"
        private const val KEY_SELECTED_MODEL = "selected_model_name"
        private const val KEY_LAYOUT_MODE = "ui_layout_mode"
        private const val KEY_THEME_MODE = "ui_theme_mode"
        private const val KEY_YTDLP_CHANNEL = "ytdlp_update_channel"
        private const val KEY_DATA_CONSENT_ACCEPTED = "gemini_data_consent_accepted"
        private const val KEY_FREE_TIER_CONFIRMED = "gemini_free_tier_confirmed"
        private const val GCM_TAG_BITS = 128
    }

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    // Persisted Free Tier confirmation across sessions (reset on key delete or key replacement)
    val freeTierConfirmedInSession: Boolean
        get() = prefs.getBoolean(KEY_FREE_TIER_CONFIRMED, false)

    fun confirmFreeTierForSession() {
        prefs.edit().putBoolean(KEY_FREE_TIER_CONFIRMED, true).apply()
    }

    fun revokeSessionConfirmation() {
        prefs.edit().putBoolean(KEY_FREE_TIER_CONFIRMED, false).apply()
    }

    fun isDataConsentAccepted(): Boolean = prefs.getBoolean(KEY_DATA_CONSENT_ACCEPTED, false)

    fun setDataConsentAccepted(accepted: Boolean) {
        prefs.edit().putBoolean(KEY_DATA_CONSENT_ACCEPTED, accepted).apply()
    }

    fun hasApiKey(): Boolean = !prefs.getString(KEY_API_KEY_ENC, null).isNullOrBlank()

    fun saveApiKey(rawApiKey: String) {
        val clean = rawApiKey.trim()
        require(clean.isNotEmpty()) { "API-ключ не може бути порожнім." }
        val encrypted = encrypt(clean)
        prefs.edit()
            .putString(KEY_API_KEY_ENC, encrypted)
            .putBoolean(KEY_FREE_TIER_CONFIRMED, false)
            .apply()
    }

    fun getApiKey(): String? {
        val enc = prefs.getString(KEY_API_KEY_ENC, null) ?: return null
        return try {
            decrypt(enc)
        } catch (_: Exception) {
            null
        }
    }

    fun saveModelCache(cache: CachedGeminiModels) {
        prefs.edit()
            .putString(KEY_MODEL_CACHE, json.encodeToString(cache))
            .apply()
    }

    fun loadModelCache(): CachedGeminiModels? {
        val raw = prefs.getString(KEY_MODEL_CACHE, null) ?: return null
        return try {
            json.decodeFromString<CachedGeminiModels>(raw)
        } catch (_: Exception) {
            null
        }
    }

    fun saveSelectedModel(modelName: String?) {
        prefs.edit()
            .apply {
                if (modelName.isNullOrBlank()) remove(KEY_SELECTED_MODEL)
                else putString(KEY_SELECTED_MODEL, modelName)
            }
            .apply()
    }

    fun getSelectedModel(): String? = prefs.getString(KEY_SELECTED_MODEL, null)

    /**
     * Wipes key, model cache, selected model, and Free Tier confirmation completely.
     */
    fun clearAllGeminiData() {
        prefs.edit()
            .remove(KEY_API_KEY_ENC)
            .remove(KEY_MODEL_CACHE)
            .remove(KEY_SELECTED_MODEL)
            .remove(KEY_DATA_CONSENT_ACCEPTED)
            .remove(KEY_FREE_TIER_CONFIRMED)
            .apply()
    }

    fun getLayoutMode(): String = prefs.getString(KEY_LAYOUT_MODE, "AUTO") ?: "AUTO"
    fun setLayoutMode(mode: String) {
        prefs.edit().putString(KEY_LAYOUT_MODE, mode).apply()
    }

    fun getThemeMode(): String = prefs.getString(KEY_THEME_MODE, "SYSTEM") ?: "SYSTEM"
    fun setThemeMode(mode: String) {
        prefs.edit().putString(KEY_THEME_MODE, mode).apply()
    }

    fun getYtDlpChannel(): String = prefs.getString(KEY_YTDLP_CHANNEL, "STABLE") ?: "STABLE"
    fun setYtDlpChannel(channel: String) {
        prefs.edit().putString(KEY_YTDLP_CHANNEL, channel).apply()
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey()
    }

    private fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(1 + iv.size + ciphertext.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(ciphertext, 0, combined, 1 + iv.size, ciphertext.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        val ivLen = combined[0].toInt() and 0xFF
        val iv = combined.copyOfRange(1, 1 + ivLen)
        val ciphertext = combined.copyOfRange(1 + ivLen, combined.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        val plain = cipher.doFinal(ciphertext)
        return String(plain, Charsets.UTF_8)
    }
}

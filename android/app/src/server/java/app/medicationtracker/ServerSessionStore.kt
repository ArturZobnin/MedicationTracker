package app.medicationtracker

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class ServerSessionStore(context: Context) {
    data class Saved(val token: String, val google: Boolean)
    private val prefs = context.getSharedPreferences("server_session", Context.MODE_PRIVATE)
    private val alias = "medication_tracker_server_session"

    suspend fun read(): Saved? = withContext(Dispatchers.IO) {
        val saved = prefs.getString("session", null) ?: return@withContext null
        try {
            val (iv, ciphertext) = saved.split('.', limit = 2)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keyStore().getKey(alias, null) as SecretKey,
                GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            val value = cipher.doFinal(Base64.decode(ciphertext, Base64.NO_WRAP)).toString(Charsets.UTF_8)
            Saved(value.removePrefix("yandex:"), !value.startsWith("yandex:"))
        } catch (_: Exception) {
            clearSaved()
            null
        }
    }

    suspend fun save(token: String, google: Boolean) = withContext(Dispatchers.IO) {
        val key = keyStore().getKey(alias, null) as? SecretKey ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build())
            }.generateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val value = if (google) token else "yandex:$token"
        val ciphertext = Base64.encodeToString(cipher.doFinal(value.toByteArray()), Base64.NO_WRAP)
        check(prefs.edit().putString("session", "$iv.$ciphertext").commit())
    }

    suspend fun clear() = withContext(Dispatchers.IO) { clearSaved() }

    private fun clearSaved() {
        check(prefs.edit().remove("session").commit())
    }

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
}

package com.ivy.sharedwallet.webdav

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Optional Basic Auth credentials for a WebDAV endpoint.
 */
class WebDavCredentials(
    val username: String,
    val password: String,
) {
    val isBlank: Boolean get() = username.isBlank() && password.isBlank()
}

/**
 * Stores WebDAV credentials in Android Keystore-backed [EncryptedSharedPreferences],
 * keyed by the SHA-256 hash of the normalized file URL.
 */
@Singleton
class WebDavCredentialStore @Inject constructor(
    @ApplicationContext
    private val context: Context,
) {
    private val prefs: SharedPreferences by lazy {
        val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
        EncryptedSharedPreferences.create(
            PREFS_NAME,
            masterKeyAlias,
            context,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    fun save(url: String, credentials: WebDavCredentials?) {
        val key = keyFor(url)
        val editor = prefs.edit()
        if (credentials == null || credentials.isBlank) {
            editor.remove(userKey(key)).remove(passKey(key))
        } else {
            editor.putString(userKey(key), credentials.username)
                .putString(passKey(key), credentials.password)
        }
        editor.apply()
    }

    fun load(url: String): WebDavCredentials? {
        val key = keyFor(url)
        val username = prefs.getString(userKey(key), null)
        val password = prefs.getString(passKey(key), null)
        return if (username != null && password != null) {
            WebDavCredentials(username = username, password = password)
        } else {
            null
        }
    }

    fun remove(url: String) {
        val key = keyFor(url)
        prefs.edit().remove(userKey(key)).remove(passKey(key)).apply()
    }

    private fun userKey(hash: String): String = "u_$hash"

    private fun passKey(hash: String): String = "p_$hash"

    private fun keyFor(url: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(url.trim().toByteArray(Charsets.UTF_8))
        return digest.joinToString(separator = "") { byte -> "%02x".format(byte) }
    }

    private companion object {
        const val PREFS_NAME = "shared_wallet_webdav_credentials"
    }
}

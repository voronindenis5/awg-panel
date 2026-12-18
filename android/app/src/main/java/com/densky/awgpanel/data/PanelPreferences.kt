@file:Suppress("DEPRECATION")

package com.densky.awgpanel.data

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.io.IOException

/** Where the settings live. The app stores them encrypted; a test can keep them in memory. */
interface PanelSettingsStore {
    fun load(): PanelSettings

    /** False when the values did not reach the storage. */
    fun save(settings: PanelSettings): Boolean
}

/**
 * The saved settings, encrypted with a key that never leaves the Android Keystore.
 *
 * Every call may touch the Keystore and the disk: keep them off the main thread.
 */
class PanelPreferences(context: Context) : PanelSettingsStore {
    private enum class Key { SERVER, LOGIN, PASSWORD }

    private val context = context.applicationContext
    private var store: SharedPreferences? = null

    @Synchronized
    override fun load(): PanelSettings = try {
        val prefs = store()
        PanelSettings(
            server = prefs.getString(Key.SERVER.name, null) ?: "",
            login = prefs.getString(Key.LOGIN.name, null) ?: "",
            password = prefs.getString(Key.PASSWORD.name, null) ?: "",
        )
    } catch (e: Exception) {
        // Decryption failed: the Keystore key is gone (a system restore, a broken Keystore). The
        // old settings cannot be brought back, but the app can start over instead of crashing at every launch.
        reset()
        PanelSettings("", "", "")
    }

    /**
     * False when the values did not reach the disk.
     *
     * EncryptedSharedPreferences is deprecated as a whole (docs/android-client.md, 6.8, knows it):
     * the alternative is DataStore with a Keystore key of one's own. It is still the shortest
     * well-trodden way to keep a password, so it stays until that is worth writing.
     */
    @SuppressLint("ApplySharedPref") // commit() on purpose: only it tells whether the write succeeded
    @Synchronized
    override fun save(settings: PanelSettings): Boolean = try {
        val editor = store().edit()
        for ((key, value) in listOf(Key.SERVER to settings.server, Key.LOGIN to settings.login, Key.PASSWORD to settings.password)) {
            editor.putString(key.name, value)
        }
        editor.commit()
    } catch (e: Exception) {
        reset()
        false
    }

    private fun store(): SharedPreferences = store ?: open().also { store = it }

    /** Throws [IOException] when the storage cannot be opened even after it was reset. */
    private fun open(): SharedPreferences = create() ?: run { reset(); create() }
        ?: throw IOException("Не удалось открыть защищённое хранилище настроек")

    private fun create(): SharedPreferences? = try {
        EncryptedSharedPreferences.create(
            context,
            FILE,
            MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    } catch (e: Exception) {
        null
    }

    private fun reset() {
        store = null
        context.deleteSharedPreferences(FILE)
        context.deleteSharedPreferences(KEYSET_FILE)
        context.deleteSharedPreferences(MASTER_KEYSET_FILE)
    }

    private companion object {
        const val FILE = "panel"

        // The two files EncryptedSharedPreferences keeps next to its own: the wrapped data key
        // and the reference to the master key. Deleting the data file alone would leave them behind.
        const val KEYSET_FILE = "__androidx_security_crypto_encrypted_prefs_file_keyset__"
        const val MASTER_KEYSET_FILE = "__androidx_security_crypto_encrypted_prefs_file_master_keyset__"
    }
}

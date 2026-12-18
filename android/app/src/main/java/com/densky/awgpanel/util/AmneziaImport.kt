package com.densky.awgpanel.util

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException

/**
 * The three ways to hand a client's config to AmneziaVPN (docs/android-client.md, 6.7).
 *
 * They are not in any documentation: they are read off the app's manifest and sources and
 * verified there on 16.12.2026 (and again against release 5.1.1.10). Check them again after a
 * major AmneziaVPN update; the QR code drawn from the same text works regardless.
 *
 * Each button does what its name says, which is why only the first goes straight into
 * AmneziaVPN: the other two open the system's sheet, where AmneziaVPN is one of the targets
 * when it is installed — but the config can also go somewhere else, as "поделиться" and
 * "через файл" promise.
 */
object AmneziaImport {
    const val PACKAGE = "org.amnezia.vpn"

    /** Folder in the cache where a `.conf` is written before another app is pointed at it. */
    const val CONFIGS_DIR = "configs"

    /** `ImportConfigActivity.ACTION_IMPORT_CONFIG`: the app's main activity has an intent filter for it. */
    private const val ACTION_IMPORT_CONFIG = "org.amnezia.vpn.IMPORT_CONFIG"

    /** `ImportConfigActivity.EXTRA_CONFIG`: the config itself, as text. */
    private const val EXTRA_CONFIG = "CONFIG"

    /**
     * Way 1: straight into AmneziaVPN, no dialogs.
     *
     * @return false when AmneziaVPN is not installed.
     */
    fun importDirect(context: Context, config: String): Boolean = launch(context, Intent(ACTION_IMPORT_CONFIG).apply {
        setPackage(PACKAGE)
        addCategory(Intent.CATEGORY_DEFAULT)
        putExtra(EXTRA_CONFIG, config)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    })

    /**
     * Way 2: the config as text, through the system's share sheet. AmneziaVPN's
     * `ImportConfigActivity` accepts `ACTION_SEND` with `text/plain`, so with it installed the
     * sheet lists it; without it the text can still be sent to another device.
     *
     * @return false when no sheet could be shown.
     */
    fun share(context: Context, config: String, title: CharSequence): Boolean {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, config)
        }
        return launch(context, Intent.createChooser(send, title))
    }

    /**
     * Way 3: the config as a `.conf` file, through the system's sheet — the user picks who gets
     * it: AmneziaVPN (its `ImportConfigActivity` takes both `ACTION_SEND`ed files and files
     * whose URI path ends in `.conf`), a file manager, a messenger. A FileProvider URI repeats
     * the file path, so the name of the file is what matters.
     *
     * @return false when the file could not be written or nothing could open it.
     */
    fun openFile(context: Context, name: String, config: String, title: CharSequence): Boolean {
        val uri = try {
            val dir = File(context.cacheDir, CONFIGS_DIR).apply { mkdirs() }
            val file = File(dir, "$name.conf").apply { writeText(config) }
            FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        } catch (e: IOException) {
            return false
        } catch (e: IllegalArgumentException) {
            // FileProvider refuses a path outside file_paths.xml.
            return false
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        // The chooser is what gets started, and the grant must ride on it too — with the flag
        // and the ClipData only on the inner intent, the app the user picks would be denied
        // reading the file that intent points at.
        val chooser = Intent.createChooser(send, title).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri("", uri)
        }
        return launch(context, chooser)
    }

    /** True when the system took the intent. `startActivity` throws when nothing can handle it. */
    private fun launch(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        // The activity is there but not exported: AmneziaVPN's import entry points all are.
        false
    }
}

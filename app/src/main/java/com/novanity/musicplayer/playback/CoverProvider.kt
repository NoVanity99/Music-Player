package com.novanity.musicplayer.playback

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.novanity.musicplayer.BuildConfig
import com.novanity.musicplayer.appContainer
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileNotFoundException

/**
 * Album covers as content:// addresses, for apps in other processes that show our artwork: Android
 * Auto, the lock screen and Bluetooth displays. They can't open our private files or fetch covers
 * from the music server (that needs the access key), so they ask here instead.
 *
 *  - `content://<app>.covers/cloud/<coverId>`: a music server cover (saved on the device, or fetched now)
 *  - `content://<app>.covers/local/<albumId>`: a song on this device (from MediaStore)
 *
 * Read-only, and it only ever hands out cover pictures.
 */
class CoverProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String = "image/jpeg"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Covers are read-only")
        val segments = uri.pathSegments
        val kind = segments.getOrNull(0)
        val id = segments.getOrNull(1) ?: throw FileNotFoundException(uri.toString())
        return when (kind) {
            "cloud" -> {
                if (!COVER_ID.matches(id)) throw FileNotFoundException(uri.toString())
                val file = CloudCovers.localFile(id)
                    ?: runBlocking { withTimeoutOrNull(15_000) { context?.appContainer?.cloud?.coverFile(id) } }?.let(::File)?.takeIf { it.isFile }
                    ?: throw FileNotFoundException(uri.toString())
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            "local" -> {
                val albumId = id.toLongOrNull() ?: throw FileNotFoundException(uri.toString())
                context?.contentResolver?.openFileDescriptor(Uri.parse("content://media/external/audio/albumart/$albumId"), "r")
                    ?: throw FileNotFoundException(uri.toString())
            }
            else -> throw FileNotFoundException(uri.toString())
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        const val AUTHORITY = BuildConfig.APPLICATION_ID + ".covers"
        private val COVER_ID = Regex("^[a-f0-9]{16,64}$")

        fun cloud(coverId: String): Uri = Uri.parse("content://$AUTHORITY/cloud/$coverId")
        fun local(albumId: Long): Uri = Uri.parse("content://$AUTHORITY/local/$albumId")
    }
}

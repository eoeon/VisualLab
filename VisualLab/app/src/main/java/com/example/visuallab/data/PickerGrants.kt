package com.example.visuallab.data

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import java.io.IOException

interface PhotoGrants {
    fun held(): Set<Uri>
    fun take(uri: Uri)
    fun release(uri: Uri)
    fun readable(uri: Uri): Boolean
}

class PickerGrants(private val resolver: ContentResolver) : PhotoGrants {
    override fun held(): Set<Uri> = resolver.persistedUriPermissions
        .filter { it.isReadPermission }.mapTo(mutableSetOf()) { it.uri }

    override fun take(uri: Uri) {
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    override fun release(uri: Uri) {
        resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    override fun readable(uri: Uri): Boolean = try {
        resolver.openInputStream(uri)?.use { it.read() >= 0 } ?: false
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

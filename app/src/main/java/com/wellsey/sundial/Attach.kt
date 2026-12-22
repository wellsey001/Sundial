package com.wellsey.sundial

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import android.widget.Toast
import java.io.File

/**
 * Files kept with an event: tickets, boarding passes, booking confirmations. Each file is copied into
 * Sundial's own storage, so it's there offline and doesn't vanish if the original is moved or deleted.
 * Kept by event, so every repeat of a repeating event shares them.
 */
object Attach {
    private const val PENDING = "new"
    @Volatile private var withFiles: Set<Long>? = null

    private fun root(ctx: Context) = File(ctx.filesDir, "attachments")
    private fun dir(ctx: Context, key: String) = File(root(ctx), key)
    private fun key(id: Long) = if (id < 0) PENDING else id.toString()

    fun list(ctx: Context, eventId: Long): List<File> =
        dir(ctx, key(eventId)).listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() }.orEmpty()

    /** Events that have files, for the paperclip on event rows. Cheap: one folder listing, kept until something changes. */
    fun has(ctx: Context, eventId: Long): Boolean {
        val set = withFiles ?: (root(ctx).listFiles()?.filter { d -> d.isDirectory && (d.listFiles()?.isNotEmpty() == true) }
            ?.mapNotNull { it.name.toLongOrNull() }?.toSet() ?: emptySet()).also { withFiles = it }
        return eventId in set
    }

    /** Copies a picked file in. Returns the copy, or null if it couldn't be read. */
    fun add(ctx: Context, eventId: Long, uri: Uri): File? = try {
        var name = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        name = name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim().ifEmpty { "file" }.take(120)
        val d = dir(ctx, key(eventId)).apply { mkdirs() }
        var f = File(d, name)
        var n = 2
        while (f.exists()) {
            val dot = name.lastIndexOf('.')
            f = File(d, if (dot > 0) "${name.substring(0, dot)} ($n)${name.substring(dot)}" else "$name ($n)")
            n++
        }
        ctx.contentResolver.openInputStream(uri)!!.use { input -> f.outputStream().use { input.copyTo(it) } }
        withFiles = null
        f
    } catch (e: Exception) {
        null
    }

    fun remove(f: File) {
        f.delete()
        withFiles = null
    }

    fun deleteAll(ctx: Context, eventId: Long) {
        dir(ctx, key(eventId)).deleteRecursively()
        withFiles = null
    }

    /** Files picked for an event that hadn't been saved yet move over once it has an id. */
    fun adoptPending(ctx: Context, eventId: Long) {
        val from = dir(ctx, PENDING)
        val files = from.listFiles() ?: return
        if (files.isEmpty()) return
        val to = dir(ctx, eventId.toString()).apply { mkdirs() }
        files.forEach { it.renameTo(File(to, it.name)) }
        from.deleteRecursively()
        withFiles = null
    }

    fun clearPending(ctx: Context) {
        dir(ctx, PENDING).deleteRecursively()
    }

    fun mime(f: File): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "application/octet-stream"

    fun uri(ctx: Context, f: File): Uri {
        val rel = f.relativeTo(root(ctx)).invariantSeparatorsPath
        return Uri.Builder().scheme("content").authority(ctx.packageName + ".attachments").encodedPath("/" + rel.split('/').joinToString("/") { Uri.encode(it) }).build()
    }

    fun open(ctx: Context, f: File) {
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri(ctx, f), mime(f))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            ctx.startActivity(view)
        } catch (e: Exception) {
            Toast.makeText(ctx, "No app on this phone can open ${f.extension.uppercase().ifEmpty { "this file" }}", Toast.LENGTH_SHORT).show()
        }
    }

    fun share(ctx: Context, f: File) {
        val send = Intent(Intent.ACTION_SEND).setType(mime(f)).putExtra(Intent.EXTRA_STREAM, uri(ctx, f))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** From an event row's paperclip: one file opens straight away, several ask which. */
    fun openFor(activity: Activity, eventId: Long) {
        val files = list(activity, eventId)
        when (files.size) {
            0 -> return
            1 -> open(activity, files[0])
            else -> AlertDialog.Builder(activity).setTitle("Open")
                .setItems(files.map { it.name }.toTypedArray()) { _, i -> open(activity, files[i]) }
                .show()
        }
    }

    fun size(f: File): String {
        val b = f.length()
        return when {
            b >= 1_000_000 -> String.format("%.1f MB", b / 1_000_000.0)
            b >= 1_000 -> "${b / 1_000} KB"
            else -> "$b bytes"
        }
    }

    internal fun fileFor(ctx: Context, uri: Uri): File? {
        val root = root(ctx).canonicalFile
        val f = File(root, uri.pathSegments.joinToString("/")).canonicalFile
        return if (f.path.startsWith(root.path + File.separator) && f.isFile) f else null
    }
}

/** Hands attachments to the app you open them in, read-only, only when Sundial grants it. */
class AttachProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r") throw SecurityException("Read only")
        val f = Attach.fileFor(context!!, uri) ?: throw java.io.FileNotFoundException()
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String? = Attach.fileFor(context!!, uri)?.let(Attach::mime)

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? {
        val f = Attach.fileFor(context!!, uri) ?: return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(cols).apply {
            addRow(cols.map { if (it == OpenableColumns.SIZE) f.length() else if (it == OpenableColumns.DISPLAY_NAME) f.name else null })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
}

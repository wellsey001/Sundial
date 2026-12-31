package com.wellsey.sundial

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.provider.OpenableColumns
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipInputStream

/** One line of text read from a page, and where it is on the page's picture. */
class PageLine(val text: String, val box: Rect?)

/** One page of a file: its picture (if it has one) and the text on it. */
class FilePage(val image: Bitmap?, val lines: List<PageLine>)

/** What a file held. */
class FileText(val name: String, val pages: List<FilePage>) {
    val lines: List<TextLine> get() = pages.flatMapIndexed { i, p -> p.lines.map { TextLine(it.text, i, it.box?.height()?.toFloat() ?: 0f) } }
    val isEmpty get() = pages.all { it.lines.isEmpty() }
}

/**
 * Reads the text out of a ticket or booking: PDFs and photos are read on the phone (Google's on-device text reader, so nothing
 * leaves the phone and it works offline), Apple Wallet passes are unpacked, and plain text is read as it is.
 */
object ReadFile {
    private const val MAX_PAGES = 6
    private const val WIDTH = 1400

    fun name(ctx: Context, uri: Uri): String = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"

    fun type(ctx: Context, uri: Uri): String {
        val t = ctx.contentResolver.getType(uri).orEmpty().lowercase()
        val n = name(ctx, uri).lowercase()
        return when {
            n.endsWith(".pkpass") || t.contains("pkpass") -> "pkpass"
            n.endsWith(".ics") || t.contains("calendar") || t.contains("ics") -> "ics"
            t == "application/pdf" || n.endsWith(".pdf") -> "pdf"
            t.startsWith("image/") || n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp") || n.endsWith(".heic") -> "image"
            t.startsWith("text/") || n.endsWith(".txt") || n.endsWith(".eml") -> "text"
            else -> t
        }
    }

    /** Reads [uri]. Slow (a second or two a page), so call it off the main thread. */
    fun read(ctx: Context, uri: Uri): FileText {
        val name = name(ctx, uri)
        val pages = when (type(ctx, uri)) {
            "pdf" -> pdf(ctx, uri)
            "image" -> listOfNotNull(image(ctx, uri)?.let { ocr(it) })
            "pkpass" -> listOf(pass(ctx, uri))
            "text" -> listOf(FilePage(null, ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }.decodeToString().take(20000)
                .lines().filter { it.isNotBlank() }.map { PageLine(it.trim(), null) }))
            else -> throw IllegalArgumentException("That kind of file can't be read. Try a PDF, a photo or screenshot, or a Wallet pass.")
        }
        return FileText(name, pages)
    }

    private fun pdf(ctx: Context, uri: Uri): List<FilePage> {
        // PdfRenderer needs a file it can seek in, so copy it first
        val tmp = File(ctx.cacheDir, "import.pdf")
        ctx.contentResolver.openInputStream(uri)!!.use { i -> tmp.outputStream().use { i.copyTo(it) } }
        return android.os.ParcelFileDescriptor.open(tmp, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { r ->
                (0 until minOf(r.pageCount, MAX_PAGES)).map { i ->
                    r.openPage(i).use { p ->
                        val scale = WIDTH.toFloat() / p.width
                        val bmp = Bitmap.createBitmap(WIDTH, (p.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        ocr(bmp)
                    }
                }
            }
        }.also { tmp.delete() }
    }

    private fun image(ctx: Context, uri: Uri): Bitmap? = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val w = info.size.width
            if (w > 2000) d.setTargetSize(2000, (info.size.height * 2000f / w).toInt())
        }
    }.getOrNull()

    private fun ocr(bmp: Bitmap): FilePage {
        val reader = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        return try {
            val text = Tasks.await(reader.process(InputImage.fromBitmap(bmp, 0)))
            FilePage(bmp, text.textBlocks.flatMap { b -> b.lines.map { PageLine(it.text, it.boundingBox) } })
        } finally { reader.close() }
    }

    /** An Apple Wallet pass is a zip with pass.json inside: the event's name, date, place and fields. */
    private fun pass(ctx: Context, uri: Uri): FilePage {
        var json: JSONObject? = null
        ZipInputStream(ctx.contentResolver.openInputStream(uri)!!).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.name == "pass.json") json = JSONObject(z.readBytes().decodeToString())
            }
        }
        val o = json ?: throw IllegalArgumentException("That pass couldn't be read.")
        val lines = ArrayList<String>()
        o.optString("description").takeIf { it.isNotBlank() }?.let(lines::add)
        for (k in listOf("eventTicket", "boardingPass", "generic", "coupon", "storeCard")) {
            val s = o.optJSONObject(k) ?: continue
            for (group in listOf("primaryFields", "secondaryFields", "auxiliaryFields", "headerFields", "backFields")) {
                val a = s.optJSONArray(group) ?: continue
                for (i in 0 until a.length()) {
                    val f = a.getJSONObject(i)
                    val label = f.optString("label").trim()
                    val value = f.optString("value").trim()
                    if (value.isEmpty()) continue
                    // Dates in passes are ISO, which the reader understands
                    lines += if (label.isNotEmpty()) "$label: $value" else value
                }
            }
        }
        o.optString("relevantDate").takeIf { it.isNotBlank() }?.let { lines += "Date: " + it.take(16).replace('T', ' ') }
        o.optJSONArray("locations")?.optJSONObject(0)?.optString("relevantText")?.takeIf { it.isNotBlank() }?.let { lines += "Venue: $it" }
        o.optString("organizationName").takeIf { it.isNotBlank() }?.let(lines::add)
        return FilePage(null, lines.map { PageLine(it, null) })
    }
}

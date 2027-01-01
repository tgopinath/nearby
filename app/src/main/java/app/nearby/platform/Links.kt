package app.nearby.platform

import com.baniantree.lang.tr
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.FileProvider
import app.nearby.core.model.GeoPoint
import java.io.File

/** Outbound links: official ticket pages, directions, share sheets and deep links. */
object Links {
    const val WEB = "https://nearby.app"
    fun event(id: String) = "$WEB/e/$id"
    fun activity(id: String) = "$WEB/a/$id"
    fun community(id: String) = "$WEB/c/$id"
    fun user(id: String) = "$WEB/u/$id"
    fun invite(code: String) = "$WEB/invite/$code"

    fun openExternal(context: Context, url: String) {
        runCatching { CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, Uri.parse(url)) }
            .onFailure { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    }

    /** Opens the user's maps app with directions to a public venue. */
    fun directions(context: Context, p: GeoPoint, label: String) {
        val uri = Uri.parse("geo:${p.latitude},${p.longitude}?q=${p.latitude},${p.longitude}(${Uri.encode(label)})")
        try { context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (_: ActivityNotFoundException) { openExternal(context, "https://www.google.com/maps/dir/?api=1&destination=${p.latitude},${p.longitude}") }
    }

    fun shareText(context: Context, text: String, image: File? = null, whatsapp: Boolean = false) {
        val send = Intent(Intent.ACTION_SEND).apply {
            putExtra(Intent.EXTRA_TEXT, tr(text))
            if (image != null) {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(context, "${context.packageName}.files", image))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } else type = "text/plain"
            if (whatsapp) setPackage("com.whatsapp")
        }
        try { context.startActivity(if (whatsapp) send.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) else Intent.createChooser(send, tr("Share via")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (_: ActivityNotFoundException) { if (whatsapp) shareText(context, text, image, whatsapp = false) }
    }

    /** Renders a branded 1080×1350 share card (title, when, where) — shared alongside the deep link. */
    fun shareCard(context: Context, title: String, whenText: String, whereText: String, tag: String): File {
        val w = 1080; val h = 1350
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), 0xFF2A1655.toInt(), 0xFF101114.toInt(), Shader.TileMode.CLAMP) })
        c.drawCircle(w * 0.85f, h * 0.12f, 360f, Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = RadialGradient(w * 0.85f, h * 0.12f, 360f, 0x66FF7A59, 0x00FF7A59, Shader.TileMode.CLAMP) })
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
        text.textSize = 44f; text.color = 0xFFFF7A59.toInt(); c.drawText(tr(tag).uppercase(), 90f, 200f, text)
        text.color = Color.WHITE; text.textSize = 92f
        var y = 330f
        wrap(title, text, w - 180f).take(4).forEach { c.drawText(it, 90f, y, text); y += 110f }
        val sub = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFA1A1AA.toInt(); textSize = 48f }
        y += 40f; c.drawText(tr(whenText), 90f, y, sub); y += 70f
        wrap(tr(whereText), sub, w - 180f).take(2).forEach { c.drawText(it, 90f, y, sub); y += 64f }
        val pill = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = LinearGradient(90f, 0f, 700f, 0f, 0xFF8B5CF6.toInt(), 0xFFFF7A59.toInt(), Shader.TileMode.CLAMP) }
        c.drawRoundRect(RectF(90f, h - 260f, 620f, h - 150f), 55f, 55f, pill)
        text.textSize = 52f; c.drawText(tr("Join on Nearby"), 140f, h - 188f, text)
        sub.textSize = 40f; c.drawText(tr("Your city. Your people. Your moments."), 90f, h - 70f, sub)
        val dir = File(context.cacheDir, "shares").apply { mkdirs() }
        return File(dir, "share-${System.currentTimeMillis()}.png").also { f -> f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    /**
     * The pass as a picture (QR code, code, event, when), to keep in the gallery or send to someone holding the door.
     * Made on the phone; nothing is uploaded. (Google Wallet passes need a Wallet issuer account and a signing key.)
     */
    fun passImage(context: Context, title: String, whenText: String, code: String, qr: Bitmap): File {
        val w = 1080; val h = 1500
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), 0xFF2A1655.toInt(), 0xFF101114.toInt(), Shader.TileMode.CLAMP) })
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF7A59.toInt(); typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD); textSize = 44f }
        c.drawText(tr("NEARBY PASS"), 90f, 150f, text)
        text.color = Color.WHITE; text.textSize = 72f
        var y = 260f
        wrap(title, text, w - 180f).take(3).forEach { c.drawText(it, 90f, y, text); y += 88f }
        val sub = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFA1A1AA.toInt(); textSize = 46f }
        c.drawText(tr(whenText), 90f, y + 10f, sub)
        val box = RectF(190f, y + 80f, w - 190f, y + 80f + (w - 380f))
        c.drawRoundRect(box, 40f, 40f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        val inset = 40f
        c.drawBitmap(qr, null, RectF(box.left + inset, box.top + inset, box.right - inset, box.bottom - inset), Paint().apply { isFilterBitmap = false })
        val mono = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; typeface = Typeface.MONOSPACE; textSize = 84f; textAlign = Paint.Align.CENTER; letterSpacing = 0.15f }
        c.drawText(if (code.length == 8) "${code.take(4)}-${code.drop(4)}" else code, w / 2f, box.bottom + 130f, mono)
        sub.textAlign = Paint.Align.CENTER; sub.textSize = 38f
        c.drawText(tr("Show this at the door"), w / 2f, box.bottom + 200f, sub)
        val dir = File(context.cacheDir, "shares").apply { mkdirs() }
        return File(dir, "pass-${System.currentTimeMillis()}.png").also { f -> f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    private fun wrap(s: String, p: Paint, max: Float): List<String> {
        val lines = mutableListOf<String>(); var cur = ""
        s.split(" ").forEach { word -> val t = if (cur.isEmpty()) word else "$cur $word"; if (p.measureText(t) > max && cur.isNotEmpty()) { lines += cur; cur = word } else cur = t }
        if (cur.isNotEmpty()) lines += cur
        return lines
    }
}

/** Parses incoming deep links into app destinations. */
sealed interface DeepLink {
    data class Event(val id: String) : DeepLink
    data class Activity(val id: String) : DeepLink
    data class Community(val id: String) : DeepLink
    data class User(val id: String) : DeepLink
    data class Invite(val code: String) : DeepLink
    data class Chat(val id: String) : DeepLink
    companion object {
        fun parse(uri: Uri?): DeepLink? {
            if (uri == null) return null
            val segs = if (uri.scheme == "nearby") listOfNotNull(uri.host) + uri.pathSegments else uri.pathSegments
            if (segs.size < 2) return null
            val id = segs[1]
            return when (segs[0]) { "e" -> Event(id); "a" -> Activity(id); "c" -> Community(id); "u" -> User(id); "invite" -> Invite(id); "chat" -> Chat(id); else -> null }
        }
    }
}

/** Downscales and JPEG-compresses picked images before upload (≤1600px, q80) to save data on slow networks. */
object ImageCompressor {
    fun compress(context: Context, uri: Uri, maxSide: Int = 1600, quality: Int = 80): ByteArray? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outWidth / sample > maxSide * 2 || bounds.outHeight / sample > maxSide * 2) sample *= 2
        val bmp = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) } ?: return null
        val scale = minOf(1f, maxSide.toFloat() / maxOf(bmp.width, bmp.height))
        val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
        java.io.ByteArrayOutputStream().use { out -> scaled.compress(Bitmap.CompressFormat.JPEG, quality, out); out.toByteArray() }   // EXIF (incl. GPS) is dropped
    }.getOrNull()
}

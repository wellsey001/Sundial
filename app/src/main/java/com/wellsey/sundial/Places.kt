package com.wellsey.sundial

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.location.Geocoder
import android.location.LocationManager
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

/** A place picked for an event's location. */
data class Place(
    val name: String,
    val address: String,
    val lat: Double = Double.NaN,
    val lon: Double = Double.NaN,
    /** Google place id, when the place came from Google. */
    val googleId: String? = null,
) {
    val hasCoords get() = !lat.isNaN() && !lon.isNaN()

    /** What goes in the event's location field: "Dishoom, 22 Kingly St, London W1B 5QP". */
    val text get() = when {
        address.isBlank() -> name
        name.isBlank() || address.startsWith(name) -> address
        else -> "$name, $address"
    }
}

/**
 * Place search and map previews. With a Google Maps API key in settings, results and maps come from
 * Google; without one, from OpenStreetMap (free, no key), falling back to the phone's own geocoder.
 */
object Places {
    private const val UA = "Sundial/1.0 (Android calendar; github.com/wellsey001/Sundial)"

    private fun key(ctx: Context) = Prefs(ctx).googleKey.trim().takeIf { it.isNotEmpty() }
    fun usingGoogle(ctx: Context) = key(ctx) != null

    // ---------------------------------------------------------------- search

    /** Suggestions for what's been typed so far. Call off the main thread. */
    fun search(ctx: Context, query: String): List<Place> {
        val q = query.trim()
        if (q.length < 3) return emptyList()
        val near = lastLocation(ctx)
        key(ctx)?.let { k ->
            try { return googleAutocomplete(k, q, near) } catch (_: Exception) {}
        }
        try {
            val r = photon(q, near, 6)
            if (r.isNotEmpty()) return r
        } catch (_: Exception) {}
        return geocoder(ctx, q, 5)
    }

    /** Fills in coordinates (and a Google id) for a suggestion before it's used. */
    fun resolve(ctx: Context, p: Place): Place {
        if (p.hasCoords) return p
        val k = key(ctx)
        if (k != null && p.googleId != null) {
            try { return googleDetails(k, p.googleId) } catch (_: Exception) {}
        }
        return find(ctx, p.text) ?: p
    }

    /** Finds where a typed or saved location is. Remembers answers so maps show instantly next time. */
    fun find(ctx: Context, text: String): Place? {
        val t = text.trim()
        if (t.isEmpty()) return null
        cached(ctx, t)?.let { return it }
        val near = lastLocation(ctx)
        var found: Place? = null
        key(ctx)?.let { k -> found = try { googleTextSearch(k, t, near) } catch (_: Exception) { null } }
        if (found == null) found = try { photon(t, near, 1).firstOrNull() } catch (_: Exception) { null }
        if (found == null) found = geocoder(ctx, t, 1).firstOrNull()
        found?.let { remember(ctx, t, it) }
        return found
    }

    fun remember(ctx: Context, text: String, p: Place) {
        if (!p.hasCoords) return
        val o = JSONObject().put("lat", p.lat).put("lon", p.lon).put("name", p.name).put("address", p.address)
        p.googleId?.let { o.put("gid", it) }
        cache(ctx).edit().putString(text.trim(), o.toString()).apply()
    }

    private fun cached(ctx: Context, text: String): Place? {
        val s = cache(ctx).getString(text, null) ?: return null
        return try {
            val o = JSONObject(s)
            Place(o.optString("name"), o.optString("address"), o.getDouble("lat"), o.getDouble("lon"),
                o.optString("gid").takeIf { it.isNotEmpty() })
        } catch (_: Exception) { null }
    }

    private fun cache(ctx: Context) = ctx.getSharedPreferences("places", Context.MODE_PRIVATE)

    @SuppressLint("MissingPermission")
    private fun lastLocation(ctx: Context): android.location.Location? {
        if (ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return null
        return try {
            lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
        } catch (_: Exception) { null }
    }

    // ---------------------------------------------------------------- OpenStreetMap (Photon)

    private fun photon(q: String, near: android.location.Location?, limit: Int): List<Place> {
        var url = "https://photon.komoot.io/api/?q=${enc(q)}&limit=$limit&lang=en"
        if (near != null) url += "&lat=${near.latitude}&lon=${near.longitude}"
        val json = JSONObject(get(url))
        val features = json.getJSONArray("features")
        val out = ArrayList<Place>()
        for (i in 0 until features.length()) {
            val f = features.getJSONObject(i)
            val c = f.getJSONObject("geometry").getJSONArray("coordinates")
            val p = f.getJSONObject("properties")
            val street = listOf(p.optString("housenumber"), p.optString("street")).filter { it.isNotEmpty() }.joinToString(" ")
            val town = p.optString("city").ifEmpty { p.optString("town").ifEmpty { p.optString("village").ifEmpty { p.optString("county") } } }
            val name = p.optString("name").ifEmpty { street }
            val parts = listOf(
                street.takeIf { it != name }, p.optString("district").takeIf { it.isNotEmpty() && street.isEmpty() },
                town, p.optString("postcode"),
                p.optString("country").takeIf { town.isEmpty() },
            ).filter { !it.isNullOrEmpty() && it != name }.map { it!! }.distinct()
            out += Place(name, parts.joinToString(", "), c.getDouble(1), c.getDouble(0))
        }
        return out.distinctBy { it.text }
    }

    // ---------------------------------------------------------------- phone geocoder

    @Suppress("DEPRECATION")
    private fun geocoder(ctx: Context, q: String, limit: Int): List<Place> {
        if (!Geocoder.isPresent()) return emptyList()
        return try {
            Geocoder(ctx, Locale.getDefault()).getFromLocationName(q, limit).orEmpty().map { a ->
                val lines = (0..a.maxAddressLineIndex).map { a.getAddressLine(it) }
                val full = lines.joinToString(", ")
                val name = a.featureName?.takeIf { it.isNotBlank() && !it.all { ch -> ch.isDigit() } && !full.startsWith(it) } ?: ""
                Place(name, full, a.latitude, a.longitude)
            }
        } catch (_: Exception) { emptyList() }
    }

    // ---------------------------------------------------------------- Google Places (New)

    private fun googleAutocomplete(key: String, q: String, near: android.location.Location?): List<Place> {
        val body = JSONObject().put("input", q)
        if (near != null) {
            body.put("locationBias", JSONObject().put("circle", JSONObject()
                .put("center", JSONObject().put("latitude", near.latitude).put("longitude", near.longitude))
                .put("radius", 50000.0)))
        }
        val json = JSONObject(post("https://places.googleapis.com/v1/places:autocomplete", body.toString(),
            mapOf("X-Goog-Api-Key" to key)))
        val list = json.optJSONArray("suggestions") ?: JSONArray()
        val out = ArrayList<Place>()
        for (i in 0 until list.length()) {
            val p = list.getJSONObject(i).optJSONObject("placePrediction") ?: continue
            val fmt = p.optJSONObject("structuredFormat")
            val main = fmt?.optJSONObject("mainText")?.optString("text") ?: p.optJSONObject("text")?.optString("text") ?: ""
            val second = fmt?.optJSONObject("secondaryText")?.optString("text") ?: ""
            out += Place(main, second, googleId = p.optString("placeId"))
        }
        return out
    }

    private fun googleDetails(key: String, id: String): Place {
        val json = JSONObject(get("https://places.googleapis.com/v1/places/${enc(id)}",
            mapOf("X-Goog-Api-Key" to key, "X-Goog-FieldMask" to "id,displayName,formattedAddress,location")))
        return googlePlace(json)
    }

    private fun googleTextSearch(key: String, q: String, near: android.location.Location?): Place? {
        val body = JSONObject().put("textQuery", q).put("pageSize", 1)
        if (near != null) {
            body.put("locationBias", JSONObject().put("circle", JSONObject()
                .put("center", JSONObject().put("latitude", near.latitude).put("longitude", near.longitude))
                .put("radius", 50000.0)))
        }
        val json = JSONObject(post("https://places.googleapis.com/v1/places:searchText", body.toString(),
            mapOf("X-Goog-Api-Key" to key,
                "X-Goog-FieldMask" to "places.id,places.displayName,places.formattedAddress,places.location")))
        val places = json.optJSONArray("places") ?: return null
        if (places.length() == 0) return null
        return googlePlace(places.getJSONObject(0))
    }

    private fun googlePlace(o: JSONObject): Place {
        val loc = o.getJSONObject("location")
        return Place(
            o.optJSONObject("displayName")?.optString("text") ?: "",
            o.optString("formattedAddress"),
            loc.getDouble("latitude"), loc.getDouble("longitude"),
            o.optString("id").takeIf { it.isNotEmpty() },
        )
    }

    // ---------------------------------------------------------------- maps

    /** A map image centred on [p], [w]×[h] pixels. Call off the main thread. */
    fun mapImage(ctx: Context, p: Place, w: Int, h: Int): Bitmap? {
        if (!p.hasCoords || w <= 0 || h <= 0) return null
        key(ctx)?.let { k ->
            try {
                val sw = (w / 2).coerceAtMost(640)
                val sh = (h / 2).coerceAtMost(640)
                val url = "https://maps.googleapis.com/maps/api/staticmap?center=${p.lat},${p.lon}&zoom=16" +
                    "&size=${sw}x$sh&scale=2&markers=color:0xF26A3D%7C${p.lat},${p.lon}&key=${enc(k)}" +
                    if (Pal.dark) "&style=element:geometry%7Ccolor:0x242f3e&style=element:labels.text.fill%7Ccolor:0x9aa3b2" +
                        "&style=feature:road%7Celement:geometry%7Ccolor:0x38414e&style=feature:water%7Ccolor:0x17263c" else ""
                val bytes = getBytes(url)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { return it }
            } catch (_: Exception) {}
        }
        return osmMap(ctx, p.lat, p.lon, w, h)
    }

    /** Stitches OpenStreetMap tiles around a point (drawn at 2× so labels are readable). */
    private fun osmMap(ctx: Context, lat: Double, lon: Double, w: Int, h: Int): Bitmap? {
        val z = 16
        val bw = w / 2
        val bh = h / 2
        val n = 256.0 * (1 shl z)
        val px = (lon + 180.0) / 360.0 * n
        val latR = Math.toRadians(lat)
        val py = (1.0 - ln(tan(latR) + 1.0 / cos(latR)) / PI) / 2.0 * n
        val left = px - bw / 2.0
        val top = py - bh / 2.0
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val tiles = 1 shl z
        var any = false
        for (tx in floor(left / 256).toInt()..floor((left + bw) / 256).toInt()) {
            for (ty in floor(top / 256).toInt()..floor((top + bh) / 256).toInt()) {
                if (ty < 0 || ty >= tiles) continue
                val tile = tile(ctx, z, ((tx % tiles) + tiles) % tiles, ty) ?: continue
                c.drawBitmap(tile, (tx * 256 - left).toFloat(), (ty * 256 - top).toFloat(), null)
                any = true
            }
        }
        return if (any) bmp else null
    }

    private fun tile(ctx: Context, z: Int, x: Int, y: Int): Bitmap? {
        val dir = File(ctx.cacheDir, "tiles").apply { mkdirs() }
        val f = File(dir, "${z}_${x}_$y.png")
        if (!f.exists() || System.currentTimeMillis() - f.lastModified() > 30L * 86_400_000) {
            try {
                f.writeBytes(getBytes("https://tile.openstreetmap.org/$z/$x/$y.png"))
            } catch (_: Exception) {
                if (!f.exists()) return null
            }
        }
        return BitmapFactory.decodeFile(f.path)
    }

    /** Opens the place in the Google Maps app (or the website if the app isn't installed). */
    fun openInMaps(ctx: Context, text: String, p: Place?) {
        var url = "https://www.google.com/maps/search/?api=1&query=${enc(text)}"
        p?.googleId?.let { url += "&query_place_id=${enc(it)}" }
        val i = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val maps = Intent(i).setPackage("com.google.android.apps.maps")
        try {
            ctx.startActivity(maps)
        } catch (_: Exception) {
            try { ctx.startActivity(i) } catch (_: Exception) {}
        }
    }

    // ---------------------------------------------------------------- http

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun open(url: String, headers: Map<String, String>): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 10000
            setRequestProperty("User-Agent", UA)
            for ((k, v) in headers) setRequestProperty(k, v)
        }

    private fun getBytes(url: String, headers: Map<String, String> = emptyMap()): ByteArray {
        val c = open(url, headers)
        try {
            if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }

    private fun get(url: String, headers: Map<String, String> = emptyMap()) = String(getBytes(url, headers))

    private fun post(url: String, body: String, headers: Map<String, String>): String {
        val c = open(url, headers + ("Content-Type" to "application/json"))
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.outputStream.use { it.write(body.toByteArray()) }
            if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
            return c.inputStream.use { String(it.readBytes()) }
        } finally {
            c.disconnect()
        }
    }
}

/** The map preview under an event's location: tap it to open Google Maps. */
class MapCard(ctx: Context) : android.widget.FrameLayout(ctx) {
    private val image = android.widget.ImageView(ctx).apply { scaleType = android.widget.ImageView.ScaleType.CENTER_CROP }
    private val pin = PinView(ctx)
    private val credit = ctx.label("© OpenStreetMap", 9f, 0xFF4A4A4A.toInt()).apply {
        setBackgroundColor(0xB3FFFFFF.toInt())
        setPadding(ctx.dp(4), ctx.dp(1), ctx.dp(4), ctx.dp(1))
    }
    var shown: Place? = null
        private set

    init {
        background = rounded(Pal.surface, ctx.dpf(16f))
        clipToOutline = true
        addView(image, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(pin, LayoutParams(ctx.dp(34), ctx.dp(44), android.view.Gravity.CENTER).apply { bottomMargin = ctx.dp(44) })
        val open = ctx.hbox().apply {
            glass(ctx.dpf(14f), Pal.glassStrong)
            setPadding(ctx.dp(10), ctx.dp(6), ctx.dp(12), ctx.dp(6))
            addView(Icon(ctx, Icon.Kind.PIN, Pal.accent), lp(ctx.dp(16), ctx.dp(16)).apply { rightMargin = ctx.dp(6) })
            addView(ctx.label("Open in Google Maps", 13f, Pal.text, bold = true))
        }
        addView(open, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
            android.view.Gravity.BOTTOM or android.view.Gravity.START).apply { setMargins(ctx.dp(8), 0, 0, ctx.dp(8)) })
        addView(credit, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
            android.view.Gravity.BOTTOM or android.view.Gravity.END))
        pressable(ctx.dpf(16f))
        contentDescription = "Open in Google Maps"
    }

    fun show(p: Place, bmp: Bitmap, fromGoogle: Boolean) {
        shown = p
        image.setImageBitmap(bmp)
        if (Pal.dark && !fromGoogle) {
            // Dim the light map tiles a little in dark mode
            image.colorFilter = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setScale(0.8f, 0.8f, 0.85f, 1f) })
        }
        // Google's map already has its own marker; OpenStreetMap tiles need ours and a credit
        pin.visibility = if (fromGoogle) GONE else VISIBLE
        credit.visibility = if (fromGoogle) GONE else VISIBLE
        if (visibility != VISIBLE) {
            visibility = VISIBLE
            alpha = 0f
            animate().alpha(1f).setDuration(220).start()
        }
    }
}

/** A map pin whose tip sits at the bottom centre of the view. */
class PinView(ctx: Context) : android.view.View(ctx) {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val path = android.graphics.Path()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = w / 2 * 0.86f
        val cx = w / 2
        val cy = r + w * 0.07f
        path.reset()
        path.addCircle(cx, cy, r, android.graphics.Path.Direction.CW)
        path.moveTo(cx - r * 0.62f, cy + r * 0.78f)
        path.quadTo(cx, h * 0.86f, cx, h)
        path.quadTo(cx, h * 0.86f, cx + r * 0.62f, cy + r * 0.78f)
        path.close()
        // Shadow, body, white centre
        paint.color = 0x40000000
        c.save(); c.translate(0f, w * 0.05f); c.drawPath(path, paint); c.restore()
        paint.color = Pal.accent
        c.drawPath(path, paint)
        paint.color = android.graphics.Color.WHITE
        c.drawCircle(cx, cy, r * 0.4f, paint)
    }
}

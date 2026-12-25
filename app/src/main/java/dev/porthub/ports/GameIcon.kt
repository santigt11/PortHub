package dev.porthub.ports

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import dev.porthub.diagnostics.Log
import dev.porthub.steam.SteamManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File

/** Launcher icons for the game apps PortHub builds, from the game's Steam art. */
class GameIcon(private val steam: SteamManager, private val http: OkHttpClient, private val kept: File) {

    /**
     * A [SIZE]x[SIZE] PNG for Steam app [appId]: its Steam client icon, the one from an earlier time (Steam doesn't always send a game's
     * details again), or else the middle of its store header. Null if none can be had (the game app then keeps PortHub's placeholder).
     */
    suspend fun forSteamApp(appId: Int): ByteArray? = withContext(Dispatchers.IO) {
        val file = File(kept, "$appId.png")
        val icon = steam.clientIconUrl(appId)?.let(::fetchBitmap)?.let(::squarePng)
        if (icon != null) return@withContext icon.also { runCatching { kept.mkdirs(); file.writeBytes(it) } }
        if (file.length() > 0) return@withContext file.readBytes()
        fetchBitmap("https://shared.cloudflare.steamstatic.com/store_item_assets/steam/apps/$appId/header.jpg")?.let(::squarePng)
    }

    /** Android decodes .ico files too, taking the largest image in them. */
    private fun fetchBitmap(url: String): Bitmap? = runCatching {
        http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            check(r.isSuccessful) { "HTTP ${r.code}" }
            val bytes = r.body!!.bytes()
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }
    }.onFailure { Log.w(TAG, "icon $url: ${it.message}") }.getOrNull()

    private fun squarePng(src: Bitmap): ByteArray {
        val side = minOf(src.width, src.height)
        val from = Rect((src.width - side) / 2, (src.height - side) / 2, (src.width + side) / 2, (src.height + side) / 2)
        val out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(src, from, Rect(0, 0, SIZE, SIZE), Paint(Paint.FILTER_BITMAP_FLAG))
        return ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    companion object {
        private const val TAG = "GameIcon"
        const val SIZE = 192
    }
}

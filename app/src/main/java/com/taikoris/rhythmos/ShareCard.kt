package com.taikoris.rhythmos

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.net.URL
import kotlin.concurrent.thread

/**
 * Share-a-song card: a beautiful on-device image card plus one short,
 * clean link. The link opens the track in Rhythmos when the app is
 * installed and a friendly download page when it is not (docs/track/).
 * No encoded parameters ever appear in the shared text.
 */
internal object ShareCard {
    const val RELEASE_URL = "https://github.com/sakibulhasannirob/Rhythmos/releases/latest"

    fun deepLink(track: Track): String =
        "https://sakibulhasannirob.github.io/Rhythmos/track/?id=${track.id}"

    fun share(context: Context, track: Track) {
        val appContext = context.applicationContext
        thread(name = "rhythmos-share-card") {
            val file = runCatching { renderCard(appContext, track) }.getOrNull()
            Handler(Looper.getMainLooper()).post {
                val text = "🎵 ${track.title} — ${track.artist}\n" +
                    "Listen on Rhythmos: ${deepLink(track)}"
                val intent = Intent(Intent.ACTION_SEND).apply {
                    if (file != null) {
                        type = "image/png"
                        val uri = FileProvider.getUriForFile(
                            appContext, "${appContext.packageName}.updates", file,
                        )
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } else {
                        type = "text/plain"
                    }
                    putExtra(Intent.EXTRA_TEXT, text)
                    putExtra(Intent.EXTRA_SUBJECT, "${track.title} — ${track.artist}")
                }
                runCatching {
                    context.startActivity(
                        Intent.createChooser(intent, "Share song").apply {
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        },
                    )
                }.onFailure {
                    Toast.makeText(appContext, "Couldn't share this track", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun renderCard(context: Context, track: Track): File {
        val width = 1080
        val height = 1350
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val background = Paint().apply {
            shader = LinearGradient(
                0f, 0f, width.toFloat(), height.toFloat(),
                intArrayOf(Color.rgb(33, 19, 11), Color.rgb(12, 10, 18), Color.rgb(58, 32, 10)),
                null, Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), background)

        // Artwork, centre-cropped into a rounded square.
        val artSize = 820f
        val artLeft = (width - artSize) / 2f
        val artTop = 110f
        val artRect = RectF(artLeft, artTop, artLeft + artSize, artTop + artSize)
        val artwork = track.artwork?.let { url ->
            runCatching {
                URL(hdArtworkUrl(url)).openStream().use { BitmapFactory.decodeStream(it) }
            }.getOrNull()
        }
        if (artwork != null) {
            canvas.save()
            val clip = android.graphics.Path().apply {
                addRoundRect(artRect, 48f, 48f, android.graphics.Path.Direction.CW)
            }
            canvas.clipPath(clip)
            if (artwork.width > artwork.height * 1.2f) {
                // Wide video thumbnail: never cut the sides off. A blurred,
                // darkened fill (tiny copy scaled up) sits behind the full
                // 16:9 image fitted inside the square.
                val tiny = Bitmap.createScaledBitmap(artwork, 24, 14, true)
                val side = minOf(tiny.width, tiny.height)
                val tinySrc = Rect(
                    (tiny.width - side) / 2, (tiny.height - side) / 2,
                    (tiny.width + side) / 2, (tiny.height + side) / 2,
                )
                canvas.drawBitmap(tiny, tinySrc, artRect, Paint(Paint.FILTER_BITMAP_FLAG))
                canvas.drawRect(artRect, Paint().apply { color = Color.argb(110, 0, 0, 0) })
                val fitHeight = artSize * artwork.height / artwork.width
                val fitRect = RectF(
                    artLeft, artTop + (artSize - fitHeight) / 2f,
                    artLeft + artSize, artTop + (artSize + fitHeight) / 2f,
                )
                canvas.drawBitmap(artwork, null, fitRect, Paint(Paint.FILTER_BITMAP_FLAG))
                tiny.recycle()
            } else {
                val side = minOf(artwork.width, artwork.height)
                val src = Rect(
                    (artwork.width - side) / 2, (artwork.height - side) / 2,
                    (artwork.width + side) / 2, (artwork.height + side) / 2,
                )
                canvas.drawBitmap(artwork, src, artRect, Paint(Paint.FILTER_BITMAP_FLAG))
            }
            canvas.restore()
        } else {
            canvas.drawRoundRect(artRect, 48f, 48f, Paint().apply {
                color = Color.rgb(52, 36, 22)
            })
            val note = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(245, 180, 84)
                textSize = 320f
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText("♪", width / 2f, artTop + artSize / 2f + 110f, note)
        }

        fun textPaint(size: Float, color: Int, bold: Boolean = false) =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                textSize = size
                textAlign = Paint.Align.CENTER
                typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }

        fun ellipsize(value: String, paint: Paint, maxWidth: Float): String {
            if (paint.measureText(value) <= maxWidth) return value
            var cut = value
            while (cut.isNotEmpty() && paint.measureText("$cut…") > maxWidth) {
                cut = cut.dropLast(1)
            }
            return "$cut…"
        }

        val titlePaint = textPaint(64f, Color.WHITE, bold = true)
        canvas.drawText(
            ellipsize(track.title, titlePaint, width - 140f),
            width / 2f, artTop + artSize + 105f, titlePaint,
        )
        val artistPaint = textPaint(46f, Color.rgb(220, 205, 190))
        canvas.drawText(
            ellipsize(track.artist, artistPaint, width - 140f),
            width / 2f, artTop + artSize + 175f, artistPaint,
        )
        val brandPaint = textPaint(44f, Color.rgb(245, 180, 84), bold = true)
        canvas.drawText("♪ Rhythmos", width / 2f, height - 120f, brandPaint)
        val creditPaint = textPaint(32f, Color.rgb(170, 155, 140))
        canvas.drawText(
            "Free music player · Original idea: Sakibul Hasan Nirob",
            width / 2f, height - 62f, creditPaint,
        )

        val dir = File(context.cacheDir, "share-cards").apply { mkdirs() }
        val file = File(dir, "rhythmos-${track.id}.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bitmap.recycle()
        return file
    }
}

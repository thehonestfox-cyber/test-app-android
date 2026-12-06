package it.pez8

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.PaintDrawable
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.RectShape
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.toBitmap
import kotlin.math.max
import kotlin.math.min

/**
 * Sfumatura superiore con grana copiata fedelmente da Echo Expressive 4.1.2
 * (`dev.brahmkshatriya.echo.utils.ui.GradientDrawable.createBlurred`),
 * sia per la Home (con il colore `glowColor`) sia per le schermate evento/media
 * (con la copertina/thumb sfocata `createBlurred`).
 */
object EchoHomeGradient {
    private const val RATIO = 0.33f
    private val maxColor = Color.argb(128, 0, 0, 0)

    fun create(context: Context, backgroundColor: Int, glowColor: Int): Drawable {
        val solidBmp = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply {
            eraseColor(glowColor)
        }
        return buildShaderDrawable(context, backgroundColor, glowColor, solidBmp)
    }

    /**
     * Porting diretto di `GradientDrawable.createBlurred(view, toBlur)` + `BlurTransformation.blurred(radius = 20)`
     * di Echo Expressive 4.1.2: sfoca il bitmap della thumb della partita e lo applica dietro la barra superiore
     * sfumando gradualmente verso `backgroundColor` con la texture `grain_noise`.
     */
    fun createBlurred(
        context: Context,
        backgroundColor: Int,
        primaryColor: Int,
        source: Bitmap?
    ): Drawable {
        if (source == null || source.width <= 0 || source.height <= 0) {
            return ColorDrawable(backgroundColor)
        }
        val blurred = fastBlur(downscaleForBlur(source), radius = 18)
        return buildShaderDrawable(context, backgroundColor, primaryColor, blurred)
    }

    /** Mantiene tutte le fasce della bandiera nella zona sfumata, anche su schermi larghi. */
    fun createFlag(context: Context, backgroundColor: Int, flagRes: Int): Drawable {
        val flag = ResourcesCompat.getDrawable(context.resources, flagRes, context.theme)
            ?: return ColorDrawable(backgroundColor)
        val bitmap = flag.toBitmap(144, 96, Bitmap.Config.ARGB_8888)
        return buildShaderDrawable(context, backgroundColor, Color.TRANSPARENT, fastBlur(bitmap, 12), fitFlag = true)
    }

    private fun buildShaderDrawable(
        context: Context,
        backgroundColor: Int,
        overlayColor: Int,
        bitmap: Bitmap,
        fitFlag: Boolean = false
    ): Drawable {
        val noiseDrawable = ResourcesCompat.getDrawable(
            context.resources, R.drawable.grain_noise, context.theme
        ) ?: return ColorDrawable(backgroundColor)
        val noise: Bitmap = noiseDrawable.toBitmap()

        return PaintDrawable().apply {
            shape = RectShape()
            paint.shader = null
            shaderFactory = object : ShapeDrawable.ShaderFactory() {
                override fun resize(width: Int, height: Int): Shader {
                    val w = width.coerceAtLeast(1)
                    val h = height.coerceAtLeast(1)
                    val tileMode = if (fitFlag) Shader.TileMode.CLAMP else Shader.TileMode.MIRROR
                    val bitmapShader = BitmapShader(bitmap, tileMode, tileMode)
                    val cropHeight = (h * RATIO).toInt().coerceAtLeast(1)
                    val scale = maxOf(
                        w.toFloat() / bitmap.width.coerceAtLeast(1),
                        cropHeight.toFloat() / bitmap.height.coerceAtLeast(1)
                    )
                    val matrix = Matrix().apply {
                        if (fitFlag) setScale(w.toFloat() / bitmap.width, cropHeight * 0.55f / bitmap.height)
                        else setScale(scale, scale)
                    }
                    bitmapShader.setLocalMatrix(matrix)

                    val primaryOverlay = LinearGradient(
                        0f, 0f, 0f, h.toFloat(),
                        intArrayOf(
                            if (overlayColor == Color.TRANSPARENT) Color.TRANSPARENT
                            else ColorUtils.setAlphaComponent(overlayColor, 84),
                            Color.TRANSPARENT
                        ),
                        floatArrayOf(0f, 1f),
                        Shader.TileMode.CLAMP
                    )
                    val blurredWithPrimary = ComposeShader(
                        bitmapShader,
                        primaryOverlay,
                        PorterDuff.Mode.SRC_OVER
                    )
                    val composed = ComposeShader(
                        blurredWithPrimary,
                        LinearGradient(
                            0f, 0f, 0f, h.toFloat(),
                            intArrayOf(maxColor, Color.TRANSPARENT, Color.TRANSPARENT),
                            floatArrayOf(0f, RATIO, 1f),
                            Shader.TileMode.CLAMP
                        ),
                        PorterDuff.Mode.DST_IN
                    )
                    val withNoise = ComposeShader(
                        composed,
                        BitmapShader(noise, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT),
                        PorterDuff.Mode.DST_IN
                    )
                    val backgroundShader = LinearGradient(
                        0f, 0f, 0f, h.toFloat(),
                        intArrayOf(backgroundColor, backgroundColor),
                        null,
                        Shader.TileMode.CLAMP
                    )
                    return ComposeShader(
                        backgroundShader,
                        withNoise,
                        PorterDuff.Mode.SRC_OVER
                    )
                }
            }
        }
    }

    private fun downscaleForBlur(input: Bitmap): Bitmap {
        val maxW = 160
        val w = input.width.coerceAtLeast(1)
        val h = input.height.coerceAtLeast(1)
        val outW = min(w, maxW).coerceAtLeast(1)
        val outH = max(1, (h.toFloat() * outW / w).toInt())
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.scale(outW.toFloat() / w, outH.toFloat() / h)
        canvas.drawBitmap(input, 0f, 0f, paint)
        return out
    }

    /**
     * Stack/box blur a 3 passaggi in puro Kotlin (equivalente visivo a ScriptIntrinsicBlur radius ~20f,
     * senza dipendere da RenderScript deprecato e istantaneo su 160px).
     */
    private fun fastBlur(bmp: Bitmap, radius: Int): Bitmap {
        val w = bmp.width
        val h = bmp.height
        if (w <= 1 || h <= 1 || radius < 1) return bmp
        val pix = IntArray(w * h)
        bmp.getPixels(pix, 0, w, 0, 0, w, h)
        val tmp = IntArray(w * h)
        val div = radius * 2 + 1

        repeat(3) {
            // Orizzontale
            for (y in 0 until h) {
                var rSum = 0
                var gSum = 0
                var bSum = 0
                var aSum = 0
                val row = y * w
                for (i in -radius..radius) {
                    val p = pix[row + i.coerceIn(0, w - 1)]
                    aSum += (p ushr 24) and 0xFF
                    rSum += (p ushr 16) and 0xFF
                    gSum += (p ushr 8) and 0xFF
                    bSum += p and 0xFF
                }
                for (x in 0 until w) {
                    tmp[row + x] = ((aSum / div) shl 24) or
                        ((rSum / div) shl 16) or
                        ((gSum / div) shl 8) or
                        (bSum / div)
                    val pOut = pix[row + (x - radius).coerceAtLeast(0)]
                    val pIn = pix[row + (x + radius + 1).coerceAtMost(w - 1)]
                    aSum += ((pIn ushr 24) and 0xFF) - ((pOut ushr 24) and 0xFF)
                    rSum += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
                    gSum += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
                    bSum += (pIn and 0xFF) - (pOut and 0xFF)
                }
            }
            // Verticale
            for (x in 0 until w) {
                var rSum = 0
                var gSum = 0
                var bSum = 0
                var aSum = 0
                for (i in -radius..radius) {
                    val p = tmp[i.coerceIn(0, h - 1) * w + x]
                    aSum += (p ushr 24) and 0xFF
                    rSum += (p ushr 16) and 0xFF
                    gSum += (p ushr 8) and 0xFF
                    bSum += p and 0xFF
                }
                for (y in 0 until h) {
                    pix[y * w + x] = ((aSum / div) shl 24) or
                        ((rSum / div) shl 16) or
                        ((gSum / div) shl 8) or
                        (bSum / div)
                    val pOut = tmp[(y - radius).coerceAtLeast(0) * w + x]
                    val pIn = tmp[(y + radius + 1).coerceAtMost(h - 1) * w + x]
                    aSum += ((pIn ushr 24) and 0xFF) - ((pOut ushr 24) and 0xFF)
                    rSum += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
                    gSum += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
                    bSum += (pIn and 0xFF) - (pOut and 0xFF)
                }
            }
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(pix, 0, w, 0, 0, w, h)
        return out
    }
}

package it.mio.iptv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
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

/**
 * Sfumatura superiore con grana copiata fedelmente da Echo Expressive 4.1.2
 * (`dev.brahmkshatriya.echo.utils.ui.GradientDrawable.createBlurred`),
 * usando il colore del selettore del telecomando TV (`R.color.pez_focus`) al posto del celeste.
 */
object EchoHomeGradient {
    private const val RATIO = 0.33f
    private val maxColor = Color.argb(128, 0, 0, 0)

    fun create(context: Context, backgroundColor: Int, glowColor: Int): Drawable {
        val noiseDrawable = ResourcesCompat.getDrawable(
            context.resources, R.drawable.grain_noise, context.theme
        ) ?: return ColorDrawable(backgroundColor)
        val noise: Bitmap = noiseDrawable.toBitmap()
        val solidBmp = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply {
            eraseColor(glowColor)
        }

        return PaintDrawable().apply {
            shape = RectShape()
            paint.shader = null
            shaderFactory = object : ShapeDrawable.ShaderFactory() {
                override fun resize(width: Int, height: Int): Shader {
                    val w = width.coerceAtLeast(1)
                    val h = height.coerceAtLeast(1)
                    val bitmapShader =
                        BitmapShader(solidBmp, Shader.TileMode.MIRROR, Shader.TileMode.MIRROR)
                    val cropHeight = (h * RATIO).toInt().coerceAtLeast(1)
                    val scale = maxOf(
                        w.toFloat() / solidBmp.width,
                        cropHeight.toFloat() / solidBmp.height
                    )
                    val matrix = Matrix().apply { setScale(scale, scale) }
                    bitmapShader.setLocalMatrix(matrix)

                    val primaryOverlay = LinearGradient(
                        0f, 0f, 0f, h.toFloat(),
                        intArrayOf(ColorUtils.setAlphaComponent(glowColor, 84), Color.TRANSPARENT),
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
}

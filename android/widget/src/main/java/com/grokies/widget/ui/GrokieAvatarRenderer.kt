package com.grokies.widget.ui

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.CornerPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import com.grokies.widget.model.AvatarColor
import com.grokies.widget.model.AvatarShape
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Renders crisp, high-DPI Grokie avatars onto a [Bitmap] for Jetpack Glance:
 * - Uses a real captured/picked bot avatar [Bitmap] when available (clean circular crop)
 * - Falls back to the iOS-style geometric Grokie character on a pastel circular backdrop
 *   with smooth gradients, soft depth shadow, and refined tilted white pill eyes.
 */
object GrokieAvatarRenderer {

    private data class Palette(
        val circleBg: Int,
        val bodyStart: Int,
        val bodyEnd: Int,
        val shadowColor: Int,
    )

    private fun paletteFor(color: AvatarColor): Palette = when (color) {
        AvatarColor.ORANGE -> Palette(
            circleBg = Color.parseColor("#F6D4B8"),
            bodyStart = Color.parseColor("#FAA85F"),
            bodyEnd = Color.parseColor("#E86525"),
            shadowColor = Color.argb(42, 180, 70, 15),
        )
        AvatarColor.CORAL -> Palette(
            circleBg = Color.parseColor("#F4BCC4"),
            bodyStart = Color.parseColor("#F3808B"),
            bodyEnd = Color.parseColor("#E33647"),
            shadowColor = Color.argb(42, 170, 30, 48),
        )
        AvatarColor.BROWN -> Palette(
            circleBg = Color.parseColor("#D8CEC4"),
            bodyStart = Color.parseColor("#C0AE9A"),
            bodyEnd = Color.parseColor("#846240"),
            shadowColor = Color.argb(42, 90, 62, 34),
        )
        AvatarColor.SKY -> Palette(
            circleBg = Color.parseColor("#C7E3F8"),
            bodyStart = Color.parseColor("#75C4FC"),
            bodyEnd = Color.parseColor("#2A80D8"),
            shadowColor = Color.argb(40, 25, 95, 175),
        )
        AvatarColor.MINT -> Palette(
            circleBg = Color.parseColor("#C4EEDB"),
            bodyStart = Color.parseColor("#72E9BA"),
            bodyEnd = Color.parseColor("#109868"),
            shadowColor = Color.argb(40, 14, 118, 82),
        )
        AvatarColor.VIOLET -> Palette(
            circleBg = Color.parseColor("#DDD0F8"),
            bodyStart = Color.parseColor("#B998FA"),
            bodyEnd = Color.parseColor("#7B4BFF"),
            shadowColor = Color.argb(40, 92, 52, 195),
        )
    }

    fun render(
        shape: AvatarShape,
        color: AvatarColor,
        customAvatar: Bitmap? = null,
        sizePx: Int = 200,
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val palette = paletteFor(color)

        val cx = sizePx / 2f
        val cy = sizePx / 2f
        val radius = sizePx * 0.485f

        if (customAvatar != null) {
            drawCircularBitmap(canvas, customAvatar, cx, cy, radius)
            return bitmap
        }

        // 1) Pastel circular badge
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            this.color = palette.circleBg
        }
        canvas.drawCircle(cx, cy, radius, bgPaint)

        // 2) Subtle soft contact shadow under the geometric character for tactile depth
        val path = buildBodyPath(shape, cx, cy, radius)
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            this.color = palette.shadowColor
            pathEffect = CornerPathEffect(sizePx * 0.13f)
        }
        canvas.save()
        canvas.translate(0f, sizePx * 0.022f)
        canvas.drawPath(path, shadowPaint)
        canvas.restore()

        // 3) Smooth gradient geometric Grokie body
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                cx - radius * 0.55f,
                cy - radius * 0.65f,
                cx + radius * 0.60f,
                cy + radius * 0.65f,
                palette.bodyStart,
                palette.bodyEnd,
                Shader.TileMode.CLAMP,
            )
            pathEffect = CornerPathEffect(sizePx * 0.13f)
        }
        canvas.drawPath(path, bodyPaint)

        // 4) Signature tilted white pill eyes
        drawEyes(canvas, shape, cx, cy, sizePx.toFloat())

        return bitmap
    }

    private fun drawCircularBitmap(
        canvas: Canvas,
        src: Bitmap,
        cx: Float,
        cy: Float,
        radius: Float,
    ) {
        val diameter = radius * 2f
        val scale = maxOf(diameter / src.width.toFloat(), diameter / src.height.toFloat())
        val matrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate(
                cx - (src.width * scale) / 2f,
                cy - (src.height * scale) / 2f,
            )
        }
        val shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(matrix)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.shader = shader
        }
        canvas.drawCircle(cx, cy, radius, paint)
    }

    private fun buildBodyPath(shape: AvatarShape, cx: Float, cy: Float, r: Float): Path {
        val path = Path()
        when (shape) {
            AvatarShape.TRIANGLE -> {
                // Playful rounded triangle character
                path.moveTo(cx - r * 0.36f, cy - r * 0.66f)
                path.lineTo(cx + r * 0.72f, cy + r * 0.06f)
                path.lineTo(cx - r * 0.46f, cy + r * 0.68f)
                path.close()
            }
            AvatarShape.HEXAGON -> {
                // Soft tilted hexagon character
                val hexR = r * 0.72f
                for (i in 0 until 6) {
                    val angle = (i * 60.0 - 16.0) * PI / 180.0
                    val x = cx + (hexR * cos(angle)).toFloat()
                    val y = cy + (hexR * sin(angle)).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
            }
            AvatarShape.DROPLET -> {
                // Smooth teardrop character
                path.moveTo(cx - r * 0.24f, cy - r * 0.70f)
                path.cubicTo(
                    cx + r * 0.46f, cy - r * 0.50f,
                    cx + r * 0.70f, cy + r * 0.04f,
                    cx + r * 0.44f, cy + r * 0.48f,
                )
                path.cubicTo(
                    cx + r * 0.16f, cy + r * 0.76f,
                    cx - r * 0.50f, cy + r * 0.64f,
                    cx - r * 0.60f, cy + r * 0.14f,
                )
                path.cubicTo(
                    cx - r * 0.64f, cy - r * 0.24f,
                    cx - r * 0.46f, cy - r * 0.58f,
                    cx - r * 0.24f, cy - r * 0.70f,
                )
                path.close()
            }
            AvatarShape.DIAMOND -> {
                val d = r * 0.72f
                path.moveTo(cx, cy - d)
                path.lineTo(cx + d * 0.92f, cy)
                path.lineTo(cx, cy + d)
                path.lineTo(cx - d * 0.92f, cy)
                path.close()
            }
            AvatarShape.BLOB -> {
                val b = r * 0.62f
                path.addRoundRect(
                    RectF(cx - b, cy - b * 0.92f, cx + b, cy + b * 0.92f),
                    b * 0.60f,
                    b * 0.60f,
                    Path.Direction.CW,
                )
            }
            AvatarShape.PILL -> {
                val w = r * 0.50f
                val h = r * 0.68f
                path.addRoundRect(
                    RectF(cx - w, cy - h, cx + w, cy + h),
                    w,
                    w,
                    Path.Direction.CW,
                )
            }
        }
        return path
    }

    private fun drawEyes(
        canvas: Canvas,
        shape: AvatarShape,
        cx: Float,
        cy: Float,
        size: Float,
    ) {
        val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }

        val (offsetX, offsetY, tiltDeg) = when (shape) {
            AvatarShape.TRIANGLE -> Triple(size * 0.08f, -size * 0.07f, -40f)
            AvatarShape.HEXAGON -> Triple(size * 0.02f, -size * 0.01f, -24f)
            AvatarShape.DROPLET -> Triple(size * 0.09f, -size * 0.07f, -22f)
            else -> Triple(size * 0.02f, -size * 0.03f, -18f)
        }

        val eyeW = size * 0.052f
        val eyeH = size * 0.132f
        val spacing = size * 0.125f

        canvas.save()
        canvas.translate(cx + offsetX, cy + offsetY)
        canvas.rotate(tiltDeg)

        val leftEye = RectF(-spacing / 2f - eyeW / 2f, -eyeH / 2f, -spacing / 2f + eyeW / 2f, eyeH / 2f)
        val rightEye = RectF(spacing / 2f - eyeW / 2f, -eyeH / 2f, spacing / 2f + eyeW / 2f, eyeH / 2f)
        canvas.drawRoundRect(leftEye, eyeW / 2f, eyeW / 2f, eyePaint)
        canvas.drawRoundRect(rightEye, eyeW / 2f, eyeW / 2f, eyePaint)
        canvas.restore()
    }
}

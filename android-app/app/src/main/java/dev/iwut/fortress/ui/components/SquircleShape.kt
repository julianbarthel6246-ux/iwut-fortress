package dev.iwut.fortress.ui.components

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

const val DEFAULT_CORNER_SMOOTHING: Float = 0.6f

/**
 * Apple-style G1 continuous softened-curvature ("squircle") shape using a symmetric
 * 2-cubic Bezier transition per corner. Softens the abrupt curvature jump of standard
 * circular `RoundedCornerShape` corners while staying 100% GPU-friendly.
 */
@Immutable
class SquircleShape(
    topStart: CornerSize,
    topEnd: CornerSize,
    bottomEnd: CornerSize,
    bottomStart: CornerSize,
    val smoothing: Float = DEFAULT_CORNER_SMOOTHING,
) : CornerBasedShape(topStart, topEnd, bottomEnd, bottomStart) {

    override fun createOutline(
        size: Size,
        topStart: Float,
        topEnd: Float,
        bottomEnd: Float,
        bottomStart: Float,
        layoutDirection: LayoutDirection,
    ): Outline {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) {
            return Outline.Rectangle(size.toRect())
        }
        val tlRaw = (if (layoutDirection == LayoutDirection.Ltr) topStart else topEnd).coerceAtLeast(0f)
        val trRaw = (if (layoutDirection == LayoutDirection.Ltr) topEnd else topStart).coerceAtLeast(0f)
        val brRaw = (if (layoutDirection == LayoutDirection.Ltr) bottomEnd else bottomStart).coerceAtLeast(0f)
        val blRaw = (if (layoutDirection == LayoutDirection.Ltr) bottomStart else bottomEnd).coerceAtLeast(0f)

        if (tlRaw <= 0f && trRaw <= 0f && brRaw <= 0f && blRaw <= 0f) {
            return Outline.Rectangle(size.toRect())
        }

        val s = smoothing.coerceIn(0f, 1f)

        fun budget(r: Float, adj: Float, span: Float): Float {
            if (r <= 0f) return 0f
            val sum = r + adj
            return if (sum > 0f) (span * (r / sum)).coerceAtLeast(0f) else 0f
        }

        data class CornerMetrics(val p: Float, val d: Float, val x1: Float, val t: Float)

        fun metrics(rRaw: Float, availH: Float, availV: Float): CornerMetrics {
            if (rRaw <= 0f || availH <= 0f || availV <= 0f) {
                return CornerMetrics(0f, 0f, 0f, 0f)
            }
            val rEff = minOf(rRaw, availH, availV)
            val p = minOf(rEff * (1f + 0.528665f * s), availH, availV)
            val d = 0.29289322f * rEff
            val x1 = (p - 0.48f * (p - 2f * d)).coerceIn(d, p)
            val t = ((x1 - d) * 0.36f).coerceIn(0f, d * 0.95f)
            return CornerMetrics(p, d, x1, t)
        }

        val tl = metrics(tlRaw, budget(tlRaw, trRaw, w), budget(tlRaw, blRaw, h))
        val tr = metrics(trRaw, budget(trRaw, tlRaw, w), budget(trRaw, brRaw, h))
        val br = metrics(brRaw, budget(brRaw, blRaw, w), budget(brRaw, trRaw, h))
        val bl = metrics(blRaw, budget(blRaw, brRaw, w), budget(blRaw, tlRaw, h))

        val path = Path().apply {
            // Start on top edge after top-left corner
            moveTo(tl.p, 0f)

            // Top edge -> Top-Right corner
            lineTo(w - tr.p, 0f)
            if (tr.p > 0f) {
                cubicTo(
                    x1 = w - tr.x1, y1 = 0f,
                    x2 = w - tr.d - tr.t, y2 = tr.d - tr.t,
                    x3 = w - tr.d, y3 = tr.d,
                )
                cubicTo(
                    x1 = w - tr.d + tr.t, y1 = tr.d + tr.t,
                    x2 = w, y2 = tr.x1,
                    x3 = w, y3 = tr.p,
                )
            }

            // Right edge -> Bottom-Right corner
            lineTo(w, h - br.p)
            if (br.p > 0f) {
                cubicTo(
                    x1 = w, y1 = h - br.x1,
                    x2 = w - br.d + br.t, y2 = h - br.d - br.t,
                    x3 = w - br.d, y3 = h - br.d,
                )
                cubicTo(
                    x1 = w - br.d - br.t, y1 = h - br.d + br.t,
                    x2 = w - br.x1, y2 = h,
                    x3 = w - br.p, y3 = h,
                )
            }

            // Bottom edge -> Bottom-Left corner
            lineTo(bl.p, h)
            if (bl.p > 0f) {
                cubicTo(
                    x1 = bl.x1, y1 = h,
                    x2 = bl.d + bl.t, y2 = h - bl.d + bl.t,
                    x3 = bl.d, y3 = h - bl.d,
                )
                cubicTo(
                    x1 = bl.d - bl.t, y1 = h - bl.d - bl.t,
                    x2 = 0f, y2 = h - bl.x1,
                    x3 = 0f, y3 = h - bl.p,
                )
            }

            // Left edge -> Top-Left corner
            lineTo(0f, tl.p)
            if (tl.p > 0f) {
                cubicTo(
                    x1 = 0f, y1 = tl.x1,
                    x2 = tl.d - tl.t, y2 = tl.d + tl.t,
                    x3 = tl.d, y3 = tl.d,
                )
                cubicTo(
                    x1 = tl.d + tl.t, y1 = tl.d - tl.t,
                    x2 = tl.x1, y2 = 0f,
                    x3 = tl.p, y3 = 0f,
                )
            }

            close()
        }

        return Outline.Generic(path)
    }

    override fun copy(
        topStart: CornerSize,
        topEnd: CornerSize,
        bottomEnd: CornerSize,
        bottomStart: CornerSize,
    ): SquircleShape = SquircleShape(
        topStart = topStart,
        topEnd = topEnd,
        bottomEnd = bottomEnd,
        bottomStart = bottomStart,
        smoothing = smoothing,
    )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SquircleShape) return false
        return topStart == other.topStart &&
            topEnd == other.topEnd &&
            bottomEnd == other.bottomEnd &&
            bottomStart == other.bottomStart &&
            smoothing == other.smoothing
    }

    override fun hashCode(): Int {
        var result = topStart.hashCode()
        result = 31 * result + topEnd.hashCode()
        result = 31 * result + bottomEnd.hashCode()
        result = 31 * result + bottomStart.hashCode()
        result = 31 * result + smoothing.hashCode()
        return result
    }

    override fun toString(): String =
        "SquircleShape(topStart=$topStart, topEnd=$topEnd, bottomEnd=$bottomEnd, bottomStart=$bottomStart, smoothing=$smoothing)"
}

fun SquircleShape(
    radius: Dp,
    smoothing: Float = DEFAULT_CORNER_SMOOTHING,
): SquircleShape = SquircleShape(
    topStart = CornerSize(radius),
    topEnd = CornerSize(radius),
    bottomEnd = CornerSize(radius),
    bottomStart = CornerSize(radius),
    smoothing = smoothing,
)

fun SquircleShape(
    topStart: Dp = 0.dp,
    topEnd: Dp = 0.dp,
    bottomEnd: Dp = 0.dp,
    bottomStart: Dp = 0.dp,
    smoothing: Float = DEFAULT_CORNER_SMOOTHING,
): SquircleShape = SquircleShape(
    topStart = CornerSize(topStart),
    topEnd = CornerSize(topEnd),
    bottomEnd = CornerSize(bottomEnd),
    bottomStart = CornerSize(bottomStart),
    smoothing = smoothing,
)

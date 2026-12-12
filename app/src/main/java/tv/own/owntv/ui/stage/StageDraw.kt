package tv.own.owntv.ui.stage

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.runtime.remember
import tv.own.owntv.core.theme.BackgroundStyle
import tv.own.owntv.ui.theme.GlassPositionElement
import tv.own.owntv.ui.theme.GlassPositionState
import tv.own.owntv.ui.theme.LocalBackground
import tv.own.owntv.ui.theme.LocalBlurredBackdrop
import tv.own.owntv.ui.theme.LocalGlass
import tv.own.owntv.ui.theme.drawBackdropSlice
import tv.own.owntv.ui.theme.LocalStagePalette
import tv.own.owntv.ui.theme.drawEllipticalGlow
import tv.own.owntv.ui.theme.gradientWash
import tv.own.owntv.ui.theme.drawGradientWash
import tv.own.owntv.ui.theme.mpx

/*
 * The CSS effects the Stage design uses, drawn the same way: `box-shadow` glows and outer rings,
 * the page background, and the glass panel.
 */

private fun roundRect(bounds: Rect, inflate: Float, radius: Float, dy: Float = 0f) = RoundRect(
    left = bounds.left - inflate, top = bounds.top - inflate + dy,
    right = bounds.right + inflate, bottom = bounds.bottom + inflate + dy,
    cornerRadius = CornerRadius((radius + inflate).coerceAtLeast(0f)),
)

private fun roundRectPath(rect: RoundRect) = Path().apply { addRoundRect(rect) }

/**
 * CSS `box-shadow: 0 <dy> <blur> <spread> <color>` outside this element's rounded box. Like the browser,
 * nothing is drawn under the element itself, so a translucent fill never shows the glow through it.
 *
 * A browser blurs with sigma = blur / 2; Android's shadow layer takes a radius that Skia turns into
 * sigma = 0.57735 × radius + 0.5, hence the conversion. Hardware shadow layers need API 28, which every
 * TV this app supports has. [bounds] is the box, when it is not the element itself.
 */
fun DrawScope.drawBoxShadow(
    color: Color,
    blur: Float,
    radius: Float,
    dy: Float = 0f,
    spread: Float = 0f,
    bounds: Rect = size.toRect(),
) {
    if (color.alpha <= 0f) return
    // A blurred shadow (setShadowLayer) recomputed for every card on every frame was the biggest
    // draw cost on TV boxes. The shadow only depends on its size and style, so it is rendered once
    // into a bitmap (with the element's own area already cut out) and then simply blitted.
    val bmp = ShadowCache.get(bounds.width, bounds.height, color.toArgb(), blur, radius, dy, spread) ?: return
    drawIntoCanvas { canvas ->
        if (bmp.scale == 1f) {
            canvas.nativeCanvas.drawBitmap(bmp.bitmap, bounds.left - bmp.pad, bounds.top - bmp.pad, null)
        } else {
            val l = bounds.left - bmp.pad; val t = bounds.top - bmp.pad
            canvas.nativeCanvas.drawBitmap(
                bmp.bitmap, null,
                android.graphics.RectF(l, t, l + bmp.bitmap.width * bmp.scale, t + bmp.bitmap.height * bmp.scale),
                ShadowPaint,
            )
        }
    }
}

private val ShadowPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)

private object ShadowCache {
    /** [scale]: the bitmap is drawn [scale] times its own size (a wide blur is rendered at half size). */
    class Entry(val bitmap: android.graphics.Bitmap, val pad: Float, val scale: Float)
    private data class Key(val w: Int, val h: Int, val argb: Int, val blur: Float, val radius: Float, val dy: Float, val spread: Float)
    // tcTV: 16 MB, and wide blurs at half size. At 6 MB the Live list's preview-pane shadow (~5.4 MB at
    // full size) and the focused row's glow pushed each other out on every frame, so both were blurred
    // again in software on every ▼ — about a tenth of the main thread while scrolling.
    private const val MAX_BYTES = 16 * 1024 * 1024
    private val cache = object : android.util.LruCache<Key, Entry>(MAX_BYTES) {
        override fun sizeOf(key: Key, value: Entry) = value.bitmap.allocationByteCount
    }
    fun get(w: Float, h: Float, argb: Int, blur: Float, radius: Float, dy: Float, spread: Float): Entry? {
        if (w < 1f || h < 1f) return null
        val key = Key(w.toInt(), h.toInt(), argb, blur, radius, dy, spread)
        cache.get(key)?.let { return it }
        val shadowRadius = ((blur / 2f - 0.5f) / 0.57735f).coerceAtLeast(0.1f)
        val pad = (shadowRadius * 3f + kotlin.math.abs(dy) + kotlin.math.abs(spread) + 2f)
        // A wide blur has no detail to lose at half size; its bitmap is a quarter of the memory and blur.
        val sc = if (blur >= 40f) 2f else 1f
        val bw = kotlin.math.ceil((w + pad * 2) / sc).toInt().coerceIn(1, 4096)
        val bh = kotlin.math.ceil((h + pad * 2) / sc).toInt().coerceIn(1, 4096)
        val bitmap = runCatching { android.graphics.Bitmap.createBitmap(bw, bh, android.graphics.Bitmap.Config.ARGB_8888) }.getOrNull() ?: return null
        val c = android.graphics.Canvas(bitmap)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            this.color = android.graphics.Color.argb(1, android.graphics.Color.red(argb), android.graphics.Color.green(argb), android.graphics.Color.blue(argb))
            setShadowLayer((shadowRadius / sc).coerceAtLeast(0.1f), 0f, 0f, argb)
        }
        c.drawRoundRect(
            (pad - spread) / sc, (pad - spread + dy) / sc, (pad + w + spread) / sc, (pad + h + spread + dy) / sc,
            (radius + spread) / sc, (radius + spread) / sc, paint,
        )
        // The element covers its own area: cut it out, as the old clipPath(Difference) did.
        val clear = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR) }
        c.drawRoundRect(pad / sc, pad / sc, (pad + w) / sc, (pad + h) / sc, radius / sc, radius / sc, clear)
        val entry = Entry(bitmap, pad, sc)
        // One shadow bigger than half the cache would only push everything else out: draw it uncached.
        if (bitmap.allocationByteCount <= MAX_BYTES / 2) cache.put(key, entry)
        return entry
    }
}

/** CSS `box-shadow: 0 0 0 <width> <color>`: a solid ring just outside the element, starting at [inset] out. */
fun DrawScope.drawOuterRing(color: Color, width: Float, radius: Float, inset: Float = 0f) {
    val half = width / 2f
    val r = roundRect(size.toRect(), inset + half, radius)
    drawRoundRect(
        color = color,
        topLeft = Offset(r.left, r.top),
        size = Size(r.width, r.height),
        cornerRadius = r.topLeftCornerRadius,
        style = Stroke(width),
    )
}

/** CSS `box-shadow: inset 0 0 0 <width> <color>`: a ring inside the element's edge. */
fun DrawScope.drawInnerRing(color: Color, width: Float, radius: Float) {
    val half = width / 2f
    val r = roundRect(size.toRect(), -half, radius)
    drawRoundRect(
        color = color,
        topLeft = Offset(r.left, r.top),
        size = Size(r.width, r.height),
        cornerRadius = r.topLeftCornerRadius,
        style = Stroke(width),
    )
}

/**
 * The page behind a Stage screen (`.mine .bg`), following Glass & background:
 * - Stage colours: three soft lights over a dark 160° wash (the accent light is the switchable one);
 * - Plain: #070B0A, with Accent light a faint 7% accent light (today's Glass-off page);
 * - Picture: nothing here — MainActivity draws the picture under the whole app — except the Accent
 *   light, drawn over the picture (`wp-soft`).
 * Each light is a cached texture (see GradientTextures), never a brush. The 160° wash runs between
 * three near-black stops that differ by at most 5 per channel, so it is drawn as a vertical fade.
 */
@Composable
fun Modifier.stageBackground(accent: Color): Modifier {
    val bg = LocalBackground.current
    // `.mine.light .bg`: the same lights over paper (#F8FAF9 → #F1F5F3 → #EEF1F6); Plain is #F4F7F5.
    val isLight = LocalStagePalette.current.isLight
    return when {
        bg.showsPicture -> if (bg.accentLight) drawBehindLights { w, h ->
            light(accent, 0.22f, Offset(w * 0.08f, h * 0.04f), 900.mpx.toPx(), 620.mpx.toPx(), 0.62f)
        } else this
        bg.style == BackgroundStyle.PLAIN -> this
            .drawBehind { drawRect(if (isLight) Color(0xFFF4F7F5) else Color(0xFF070B0A)) }
            .then(if (bg.accentLight) Modifier.drawBehindLights { _, _ ->
                light(accent, if (isLight) 0.06f else 0.07f, Offset.Zero, 1200.mpx.toPx(), 700.mpx.toPx(), 0.60f)
            } else Modifier)
        isLight && !tv.own.owntv.ui.perf.TcPerf.on(tv.own.owntv.ui.perf.TcPerf.BAKED_STAGE) -> this
            .gradientWash(true, 0f to Color(0xFFF8FAF9), 0.55f to Color(0xFFF1F5F3), 1f to Color(0xFFEEF1F6))
            .drawBehindLights { w, h ->
                light(Color(255, 160, 120), 0.10f, Offset(w * 0.70f, h * 0.18f), 700.mpx.toPx(), 500.mpx.toPx(), 0.60f)
                light(Color(96, 120, 255), 0.10f, Offset(w, h), 1100.mpx.toPx(), 760.mpx.toPx(), 0.60f)
                if (bg.accentLight) light(accent, 0.15f, Offset(w * 0.08f, h * 0.04f), 900.mpx.toPx(), 620.mpx.toPx(), 0.62f)
            }
        !isLight && !tv.own.owntv.ui.perf.TcPerf.on(tv.own.owntv.ui.perf.TcPerf.BAKED_STAGE) -> this
            .gradientWash(true, 0f to Color(0xFF0B1216), 0.55f to Color(0xFF06090B), 1f to Color(0xFF070A10))
            .drawBehindLights { w, h ->
                light(Color(255, 160, 120), 0.07f, Offset(w * 0.70f, h * 0.18f), 700.mpx.toPx(), 500.mpx.toPx(), 0.60f)
                light(Color(96, 120, 255), 0.16f, Offset(w, h), 1100.mpx.toPx(), 760.mpx.toPx(), 0.60f)
                if (bg.accentLight) light(accent, 0.20f, Offset(w * 0.08f, h * 0.04f), 900.mpx.toPx(), 620.mpx.toPx(), 0.62f)
            }
        isLight -> this
            .bakedStage(accent, true, bg.accentLight, 1.mpx) { w, h ->
                drawGradientWash(true, 0f to Color(0xFFF8FAF9), 0.55f to Color(0xFFF1F5F3), 1f to Color(0xFFEEF1F6))
                light(Color(255, 160, 120), 0.10f, Offset(w * 0.70f, h * 0.18f), 700.mpx.toPx(), 500.mpx.toPx(), 0.60f)
                light(Color(96, 120, 255), 0.10f, Offset(w, h), 1100.mpx.toPx(), 760.mpx.toPx(), 0.60f)
                if (bg.accentLight) light(accent, 0.15f, Offset(w * 0.08f, h * 0.04f), 900.mpx.toPx(), 620.mpx.toPx(), 0.62f)
            }
        else -> this
            .bakedStage(accent, false, bg.accentLight, 1.mpx) { w, h ->
                drawGradientWash(true, 0f to Color(0xFF0B1216), 0.55f to Color(0xFF06090B), 1f to Color(0xFF070A10))
                light(Color(255, 160, 120), 0.07f, Offset(w * 0.70f, h * 0.18f), 700.mpx.toPx(), 500.mpx.toPx(), 0.60f)
                light(Color(96, 120, 255), 0.16f, Offset(w, h), 1100.mpx.toPx(), 760.mpx.toPx(), 0.60f)
                if (bg.accentLight) light(accent, 0.20f, Offset(w * 0.08f, h * 0.04f), 900.mpx.toPx(), 620.mpx.toPx(), 0.62f)
            }
    }
}

/** True when [stageBackground] paints every pixel itself (no picture shows through): whatever is drawn
 *  under it is never seen, so callers can skip their own page fill. */
@Composable
fun stageBackgroundOpaque(): Boolean = tv.own.owntv.ui.perf.TcPerf.on(tv.own.owntv.ui.perf.TcPerf.NO_HIDDEN_FILLS) && !LocalBackground.current.showsPicture

/**
 * tcTV: the Stage page — its wash and its lights — rendered once into a GPU layer and then drawn as one
 * opaque texture. Drawn live it was four full-screen passes (wash + three glows) on top of the page fill,
 * every frame, and the onn boxes' Mali GPU is fill-rate bound: with those under the guide, a scroll frame
 * spent ~25 ms on the GPU. (A software bitmap was tried first: it cost ~250 ms of cold start.)
 * Repainted only when the size, the accent, the palette or the light setting changes.
 */
@Composable
private fun Modifier.bakedStage(vararg keys: Any?, paint: DrawScope.(Float, Float) -> Unit): Modifier {
    // A GPU layer, recorded once and composited as one texture: HWUI keeps an offscreen layer's pixels
    // until its display list changes, so every other frame draws the page as a single quad. Kept across
    // recompositions (the shell recomposes on every focus move); re-recorded only for a new size or key.
    val layer = androidx.compose.ui.graphics.rememberGraphicsLayer()
    val state = remember(*keys) { BakedStage() }
    state.paint = paint
    return drawBehind {
        if (state.recordedFor != size || state.recordedInto !== layer) {
            layer.compositingStrategy = androidx.compose.ui.graphics.layer.CompositingStrategy.Offscreen
            val p = state.paint
            // The standalone overload, with a plain copy of the density: recording through this DrawScope
            // makes the layer's scope ask this one for its density, which asks the layer's, and so on.
            layer.record(
                androidx.compose.ui.unit.Density(density, fontScale),
                layoutDirection,
                androidx.compose.ui.unit.IntSize(kotlin.math.ceil(size.width).toInt(), kotlin.math.ceil(size.height).toInt()),
            ) {
                drawRect(Color.Black)
                p(size.width, size.height)
            }
            state.recordedFor = size
            state.recordedInto = layer
        }
        drawLayer(layer)
    }
}

private class BakedStage {
    var paint: DrawScope.(Float, Float) -> Unit = { _, _ -> }
    var recordedFor = Size.Unspecified
    var recordedInto: androidx.compose.ui.graphics.layer.GraphicsLayer? = null
}

private fun Modifier.drawBehindLights(lights: DrawScope.(Float, Float) -> Unit) = drawWithCache {
    onDrawBehind { lights(size.width, size.height) }
}

private fun DrawScope.light(color: Color, alpha: Float, center: Offset, rx: Float, ry: Float, end: Float) =
    drawEllipticalGlow(
        colors = listOf(color.copy(alpha = alpha), color.copy(alpha = 0f)),
        positions = listOf(0f, end),
        center = center,
        radiusX = rx,
        radiusY = ry,
    )

/**
 * The Stage glass panel (`.mine .glass`), for chrome only: rail, sheets, menus, pills, cards.
 *
 * Glass on: the #121A1E tint at the user's Glass opacity (56% by default), a 1 px top highlight
 * (white 10%), a 1 px rim (white 7%) and the drop shadow `0 24 60` black 45%. Over a picture the panel
 * first draws the matching slice of the blurred picture — a `backdrop-filter`, without a live
 * blur pass (the G10 cannot afford one): the picture is blurred once when it is chosen.
 * Glass off: solid #121A1C, rim white 5%, shadow black 50%.
 *
 * [overContent] chrome — the rail, menus and popups, which float over text — keeps at least 80% so the
 * words behind it are never readable through it; above that the user's opacity applies.
 */
@Composable
fun Modifier.stageGlass(designRadius: Dp, overContent: Boolean = false): Modifier {
    val radius = tv.own.owntv.ui.theme.corner(designRadius)
    val config = LocalGlass.current
    val on = config.enabled
    // Over content (sheets, the rail, menus) the opacity is scaled into 55-100% rather than floored at 80%:
    // the floor made every setting below 80% look the same; the scale keeps text
    // readable and still answers each step (50% -> 78%).
    val palette = LocalStagePalette.current
    // Light glass is white 74% at the 56% default, so the flat opacity is lifted (0.3 + 0.8 x).
    val flat = if (palette.isLight) (0.3f + 0.8f * config.alpha).coerceIn(0f, 1f) else config.alpha
    val fill = if (on) palette.glassTint.copy(alpha = if (overContent) 0.55f + 0.45f * config.alpha.coerceIn(0f, 1f) else flat) else palette.glassOff
    // `.mine.light .glass`: highlight white 90%, rim ink 7% (8% glass off), shadow rgb(20,40,32) 16% (14% off, 0 20 50).
    val shadow = if (palette.isLight) Color(20, 40, 32).copy(alpha = if (on) 0.16f else 0.14f) else Color.Black.copy(alpha = if (on) 0.45f else 0.5f)
    val shadowBlur = if (palette.isLight && !on) 50 else 60
    val shadowDy = if (palette.isLight && !on) 20 else 24
    val highlight = Color.White.copy(alpha = if (palette.isLight) 0.9f else 0.10f)
    val rim = palette.ink.copy(alpha = if (palette.isLight) (if (on) 0.07f else 0.08f) else (if (on) 0.07f else 0.05f))
    val blurred = if (on && LocalBackground.current.showsPicture) LocalBlurredBackdrop.current else null
    val frost = blurred?.frostFor(0.9f)
    val position = if (frost != null) remember { GlassPositionState() } else null
    return (if (position != null) this.then(GlassPositionElement(position)) else this).drawWithCache {
        val r = radius.toPx()
        val px = 1.mpx.toPx()
        val shape = roundRectPath(roundRect(size.toRect(), 0f, r))
        val shifted = roundRectPath(roundRect(size.toRect(), 0f, r, dy = px))
        onDrawBehind {
            drawBoxShadow(shadow, shadowBlur.mpx.toPx(), r, dy = shadowDy.mpx.toPx())
            if (blurred != null && frost != null && position != null) {
                clipPath(shape) { drawBackdropSlice(blurred, frost, position.bounds) }
            }
            drawPath(shape, fill)
            if (on) {
                // inset 0 1px 0: the sliver of the box its own copy, moved 1 px down, does not cover.
                clipPath(shape) {
                    clipPath(shifted, ClipOp.Difference) { drawRect(highlight) }
                }
            }
            drawInnerRing(rim, px, r)
        }
    }
}


/**
 * The left wash a backdrop photo fades into the page with, at the dark theme's [darkStops] (position to
 * alpha). Light fades into the paper sooner (`.mine.light .fadeimg`: 0 → 25% at 30% → 100% at 62%), so a
 * dark title never sits on the middle of a photo.
 */
@Composable
fun Modifier.backdropLeftWash(vararg darkStops: Pair<Float, Float>): Modifier {
    val palette = LocalStagePalette.current
    val stops = if (palette.isLight) arrayOf(0f to 1f, 0.30f to 0.75f, 0.62f to 0f, 1f to 0f) else darkStops
    return gradientWash(false, *stops.map { (x, alpha) -> x to palette.wash.copy(alpha = alpha) }.toTypedArray())
}

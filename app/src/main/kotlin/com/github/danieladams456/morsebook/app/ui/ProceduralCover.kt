package com.github.danieladams456.morsebook.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import java.security.MessageDigest
import java.text.Normalizer
import morsebook.v1.Book as Metadata

internal const val PROCEDURAL_HERO_THRESHOLD_DP = 96

internal enum class ProceduralCoverTier {
    Compact,
    Hero,
}

@Immutable
internal data class BookclothTone(
    val name: String,
    val top: Color,
    val bottom: Color,
    val seedColor: Color,
)

@Immutable
internal data class ProceduralCoverSpec(
    val initial: Char?,
    val morsePattern: String,
    val tone: BookclothTone,
)

/**
 * Curated dark literary bookcloth palette paired with Antique Gilt (`#DDA85B`) monograms and
 * borders; each tone's [BookclothTone.seedColor] feeds [calibrateCoverTint] directly for
 * single-book atmospheric backdrop washes without Palette quantization.
 */
internal val BookclothPalette: List<BookclothTone> = listOf(
    BookclothTone(
        name = "Navy",
        top = Color(0xFF1F3350),
        bottom = Color(0xFF132035),
        seedColor = Color(0xFF1F4270),
    ),
    BookclothTone(
        name = "Forest",
        top = Color(0xFF1D3B30),
        bottom = Color(0xFF12251E),
        seedColor = Color(0xFF1D5A40),
    ),
    BookclothTone(
        name = "Oxblood",
        top = Color(0xFF472028),
        bottom = Color(0xFF2B1318),
        seedColor = Color(0xFF6E2532),
    ),
    BookclothTone(
        name = "Umber",
        top = Color(0xFF433021),
        bottom = Color(0xFF291D14),
        seedColor = Color(0xFF6B482B),
    ),
    BookclothTone(
        name = "SlateTeal",
        top = Color(0xFF1B3A42),
        bottom = Color(0xFF11242A),
        seedColor = Color(0xFF1F5866),
    ),
    BookclothTone(
        name = "Plum",
        top = Color(0xFF362244),
        bottom = Color(0xFF21142B),
        seedColor = Color(0xFF4F2B68),
    ),
    BookclothTone(
        name = "Olive",
        top = Color(0xFF333822),
        bottom = Color(0xFF202315),
        seedColor = Color(0xFF4C572C),
    ),
)

internal val ProceduralMorseCodes: Map<Char, String> = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    .toList()
    .zip(
        ".- -... -.-. -.. . ..-. --. .... .. .--- -.- .-.. -- -. --- .--. --.- .-. ... - ..- ...- .-- -..- -.-- --.. ----- .---- ..--- ...-- ....- ..... -.... --... ---.. ----."
            .split(' '),
    )
    .toMap()

private const val FALLBACK_MORSE_ORNAMENT = ".-."
private val LEADING_ARTICLE_REGEX = Regex("^(?:the|an|a)[\\s\\u00A0]+", RegexOption.IGNORE_CASE)

internal fun proceduralCoverSpec(book: Metadata): ProceduralCoverSpec =
    proceduralCoverSpec(bookId = book.id, title = book.title)

internal fun proceduralCoverSpec(bookId: String, title: String): ProceduralCoverSpec {
    val initial = extractMonogramInitial(title)
    val pattern = initial?.let(ProceduralMorseCodes::get) ?: FALLBACK_MORSE_ORNAMENT
    val seedKey = bookId.ifBlank { title }
    val tone = BookclothPalette[bookclothPaletteIndex(seedKey)]
    return ProceduralCoverSpec(initial = initial, morsePattern = pattern, tone = tone)
}

internal fun bookclothPaletteIndex(seedKey: String): Int {
    if (seedKey.isEmpty()) return 0
    val digest = MessageDigest.getInstance("SHA-256").digest(seedKey.toByteArray(Charsets.UTF_8))
    val bits = ((digest[0].toInt() and 0xFF) shl 24) or
        ((digest[1].toInt() and 0xFF) shl 16) or
        ((digest[2].toInt() and 0xFF) shl 8) or
        (digest[3].toInt() and 0xFF)
    return Integer.remainderUnsigned(bits, BookclothPalette.size)
}

/**
 * Picks the deterministic Morse monogram initial for [title], stripping leading quotes/punctuation
 * and English articles (`The`, `A`, `An` followed by whitespace) when a playable letter or digit
 * follows, and folding accented Latin characters / common ligatures to ASCII `A-Z` or `0-9`.
 */
internal fun extractMonogramInitial(title: String): Char? {
    val stripped = title.dropWhile { !it.isLetterOrDigit() }
    if (stripped.isEmpty()) return null

    val articleMatch = LEADING_ARTICLE_REGEX.find(stripped)
    if (articleMatch != null) {
        val afterArticle = stripped.substring(articleMatch.range.last + 1)
        firstPlayableAscii(afterArticle)?.let { return it }
    }
    return firstPlayableAscii(stripped)
}

private fun firstPlayableAscii(text: String): Char? {
    for (ch in text) {
        val expanded = expandLatinLigature(ch)
        if (expanded != null) return expanded
        val normalized = Normalizer.normalize(ch.toString(), Normalizer.Form.NFKD)
        for (part in normalized) {
            if (Character.getType(part) == Character.NON_SPACING_MARK.toInt()) continue
            val upper = if (part in 'a'..'z') part.uppercaseChar() else part
            if (upper in ProceduralMorseCodes) return upper
        }
    }
    return null
}

private fun expandLatinLigature(ch: Char): Char? = when (ch) {
    'Æ', 'æ' -> 'A'
    'Œ', 'œ' -> 'O'
    'ß' -> 'S'
    'Ł', 'ł' -> 'L'
    'Ø', 'ø' -> 'O'
    'Đ', 'đ', 'Ð', 'ð' -> 'D'
    'Þ', 'þ' -> 'T'
    else -> null
}

/**
 * Pure Compose Canvas renderer for deterministic 2:3 procedural Morse monogram covers:
 * vector-sharp at any DPI with zero [CoverBitmapCache] memory allocation.
 */
@Composable
internal fun ProceduralCoverArt(
    book: Metadata,
    size: CoverArtSize,
    modifier: Modifier = Modifier,
) {
    val spec = remember(book.id, book.title) { proceduralCoverSpec(book) }
    val tier = if (size.width >= PROCEDURAL_HERO_THRESHOLD_DP.dp) {
        ProceduralCoverTier.Hero
    } else {
        ProceduralCoverTier.Compact
    }
    Canvas(modifier = modifier.fillMaxSize()) {
        drawIntoCanvas { canvas ->
            drawProceduralCover(
                canvas = canvas.nativeCanvas,
                width = this.size.width,
                height = this.size.height,
                spec = spec,
                tier = tier,
            )
        }
    }
}

/**
 * Renders a deterministic procedural cover directly onto an `ARGB_8888` [Bitmap] for off-Compose
 * surfaces such as lock-screen / MediaSession artwork (`#103`).
 */
internal fun renderProceduralCoverBitmap(
    book: Metadata,
    widthPx: Int,
    heightPx: Int,
    tier: ProceduralCoverTier = if (widthPx >= 240) ProceduralCoverTier.Hero else ProceduralCoverTier.Compact,
): Bitmap = renderProceduralCoverBitmap(proceduralCoverSpec(book), widthPx, heightPx, tier)

internal fun renderProceduralCoverBitmap(
    spec: ProceduralCoverSpec,
    widthPx: Int,
    heightPx: Int,
    tier: ProceduralCoverTier = if (widthPx >= 240) ProceduralCoverTier.Hero else ProceduralCoverTier.Compact,
): Bitmap {
    require(widthPx > 0 && heightPx > 0) { "Cover bitmap dimensions must be positive" }
    return Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888).also { bitmap ->
        drawProceduralCover(
            canvas = AndroidCanvas(bitmap),
            width = widthPx.toFloat(),
            height = heightPx.toFloat(),
            spec = spec,
            tier = tier,
        )
    }
}

internal fun drawProceduralCover(
    canvas: AndroidCanvas,
    width: Float,
    height: Float,
    spec: ProceduralCoverSpec,
    tier: ProceduralCoverTier,
) {
    if (width <= 0f || height <= 0f) return
    val gilt = MorsebookPalette.Primary

    // Bookcloth vertical base + subtle warm radial depth behind centerpiece
    val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            0f,
            0f,
            0f,
            height,
            spec.tone.top.toArgb(),
            spec.tone.bottom.toArgb(),
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawRect(0f, 0f, width, height, bgPaint)

    val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            width * 0.5f,
            height * 0.44f,
            maxOf(width * 0.7f, 1f),
            gilt.copy(alpha = 0.08f).toArgb(),
            Color.Transparent.toArgb(),
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawRect(0f, 0f, width, height, glowPaint)

    when (tier) {
        ProceduralCoverTier.Compact -> drawCompactEdition(canvas, width, height, spec, gilt)
        ProceduralCoverTier.Hero -> drawHeroEdition(canvas, width, height, spec, gilt)
    }
}

private fun drawCompactEdition(
    canvas: AndroidCanvas,
    w: Float,
    h: Float,
    spec: ProceduralCoverSpec,
    gilt: Color,
) {
    // Delicate single gilt rule frame
    val inset = w * 0.10f
    val borderStroke = maxOf(1f, w * 0.018f)
    val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = borderStroke
        color = gilt.copy(alpha = 0.42f).toArgb()
    }
    val frameRadius = w * 0.04f
    canvas.drawRoundRect(
        RectF(inset, inset, w - inset, h - inset),
        frameRadius,
        frameRadius,
        framePaint,
    )

    // Centered serif initial (or symmetrical gilt diamond emblem when non-Latin/symbol-only)
    if (spec.initial != null) {
        drawCenteredSerifGlyph(
            canvas = canvas,
            glyph = spec.initial.toString(),
            cx = w * 0.5f,
            cy = h * 0.45f,
            textSize = w * 0.44f,
            color = gilt.toArgb(),
        )
    } else {
        drawDiamond(canvas, w * 0.5f, h * 0.45f, w * 0.11f, gilt.copy(alpha = 0.85f).toArgb())
    }

    // Crisp Morse dots & dashes below monogram
    drawMorsePattern(
        canvas = canvas,
        pattern = spec.morsePattern,
        cx = w * 0.5f,
        cy = h * 0.72f,
        maxWidth = w * 0.62f,
        preferredUnit = w * 0.072f,
        color = gilt.copy(alpha = 0.90f).toArgb(),
    )
}

private fun drawHeroEdition(
    canvas: AndroidCanvas,
    w: Float,
    h: Float,
    spec: ProceduralCoverSpec,
    gilt: Color,
) {
    // Refined title-less monogram edition: outer + inner gilt double-rule frame with corner accents
    val outerInset = w * 0.072f
    val innerInset = w * 0.112f
    val outerStroke = maxOf(1.2f, w * 0.008f)
    val innerStroke = maxOf(1f, w * 0.0055f)

    val outerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = outerStroke
        color = gilt.copy(alpha = 0.48f).toArgb()
    }
    canvas.drawRoundRect(
        RectF(outerInset, outerInset, w - outerInset, h - outerInset),
        w * 0.025f,
        w * 0.025f,
        outerPaint,
    )

    val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = innerStroke
        color = gilt.copy(alpha = 0.28f).toArgb()
    }
    canvas.drawRoundRect(
        RectF(innerInset, innerInset, w - innerInset, h - innerInset),
        w * 0.015f,
        w * 0.015f,
        innerPaint,
    )

    // Subtle corner diamonds at the four inner frame corners
    val cornerOffset = innerInset + w * 0.032f
    val cornerRadius = maxOf(1.5f, w * 0.013f)
    val cornerColor = gilt.copy(alpha = 0.52f).toArgb()
    drawDiamond(canvas, cornerOffset, cornerOffset, cornerRadius, cornerColor)
    drawDiamond(canvas, w - cornerOffset, cornerOffset, cornerRadius, cornerColor)
    drawDiamond(canvas, cornerOffset, h - cornerOffset, cornerRadius, cornerColor)
    drawDiamond(canvas, w - cornerOffset, h - cornerOffset, cornerRadius, cornerColor)

    // Top subtle filigree divider
    drawFiligreeDivider(
        canvas = canvas,
        cx = w * 0.5f,
        cy = h * 0.23f,
        halfSpan = w * 0.22f,
        strokeWidth = innerStroke,
        color = gilt.copy(alpha = 0.36f).toArgb(),
    )

    // Prominent centered serif monogram
    if (spec.initial != null) {
        drawCenteredSerifGlyph(
            canvas = canvas,
            glyph = spec.initial.toString(),
            cx = w * 0.5f,
            cy = h * 0.46f,
            textSize = w * 0.38f,
            color = gilt.toArgb(),
        )
    } else {
        drawDiamond(canvas, w * 0.5f, h * 0.46f, w * 0.09f, gilt.copy(alpha = 0.88f).toArgb())
    }

    // Centerpiece divider between monogram and Morse pattern
    drawFiligreeDivider(
        canvas = canvas,
        cx = w * 0.5f,
        cy = h * 0.64f,
        halfSpan = w * 0.16f,
        strokeWidth = innerStroke,
        color = gilt.copy(alpha = 0.32f).toArgb(),
    )

    // Prominent centered Morse code dots & dashes
    drawMorsePattern(
        canvas = canvas,
        pattern = spec.morsePattern,
        cx = w * 0.5f,
        cy = h * 0.74f,
        maxWidth = w * 0.56f,
        preferredUnit = w * 0.050f,
        color = gilt.copy(alpha = 0.92f).toArgb(),
    )

    // Bottom quiet symmetrical accent pip
    drawDiamond(canvas, w * 0.5f, h * 0.85f, maxOf(1.5f, w * 0.011f), gilt.copy(alpha = 0.32f).toArgb())
}

private fun drawCenteredSerifGlyph(
    canvas: AndroidCanvas,
    glyph: String,
    cx: Float,
    cy: Float,
    textSize: Float,
    color: Int,
) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        typeface = Typeface.SERIF
        textAlign = Paint.Align.CENTER
        this.textSize = textSize
    }
    val metrics = paint.fontMetrics
    val baseline = cy - (metrics.ascent + metrics.descent) / 2f
    canvas.drawText(glyph, cx, baseline, paint)
}

private fun drawMorsePattern(
    canvas: AndroidCanvas,
    pattern: String,
    cx: Float,
    cy: Float,
    maxWidth: Float,
    preferredUnit: Float,
    color: Int,
) {
    if (pattern.isEmpty()) return
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = color
    }
    // Width in "dot-diameter" units: dot = 1.0, dash = 2.6, intra-gap = 0.85
    val dashUnits = 2.6f
    val gapUnits = 0.85f
    var totalUnits = 0f
    for ((i, c) in pattern.withIndex()) {
        if (i > 0) totalUnits += gapUnits
        totalUnits += if (c == '-') dashUnits else 1f
    }
    val unit = minOf(preferredUnit, maxWidth / totalUnits).coerceAtLeast(0.5f)
    val totalWidth = totalUnits * unit
    var x = cx - totalWidth / 2f
    val radius = unit / 2f
    val dashHeight = unit * 0.86f
    val dashRadius = dashHeight / 2f

    for ((i, c) in pattern.withIndex()) {
        if (i > 0) x += gapUnits * unit
        if (c == '-') {
            val dashWidth = dashUnits * unit
            canvas.drawRoundRect(
                RectF(x, cy - dashRadius, x + dashWidth, cy + dashRadius),
                dashRadius,
                dashRadius,
                paint,
            )
            x += dashWidth
        } else {
            canvas.drawCircle(x + radius, cy, radius, paint)
            x += unit
        }
    }
}

private fun drawFiligreeDivider(
    canvas: AndroidCanvas,
    cx: Float,
    cy: Float,
    halfSpan: Float,
    strokeWidth: Float,
    color: Int,
) {
    val gap = maxOf(4f, halfSpan * 0.14f)
    val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        this.strokeWidth = strokeWidth
        strokeCap = Paint.Cap.ROUND
        this.color = color
    }
    canvas.drawLine(cx - halfSpan, cy, cx - gap, cy, linePaint)
    canvas.drawLine(cx + gap, cy, cx + halfSpan, cy, linePaint)
    drawDiamond(canvas, cx, cy, maxOf(1.5f, strokeWidth * 2.2f), color)
}

private fun drawDiamond(
    canvas: AndroidCanvas,
    cx: Float,
    cy: Float,
    radius: Float,
    color: Int,
) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = color
    }
    val path = Path().apply {
        moveTo(cx, cy - radius)
        lineTo(cx + radius, cy)
        lineTo(cx, cy + radius)
        lineTo(cx - radius, cy)
        close()
    }
    canvas.drawPath(path, paint)
}

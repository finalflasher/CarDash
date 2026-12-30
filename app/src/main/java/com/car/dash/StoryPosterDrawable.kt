package com.car.dash

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import kotlin.math.abs

/**
 * Ported from Kino TV v4.9.0:
 * Generates 9 story/genre-themed cinematic typographic fallback posters whenever an item
 * has no online poster yet (completely eliminating blank dark cards or black 00:00 frames).
 */
class StoryPosterDrawable(
    private val title: String,
    private val subtitleTag: String = ""
) : Drawable() {

    private enum class StoryTheme(
        val topColor: Int,
        val midColor: Int,
        val botColor: Int,
        val glowColor: Int,
        val accentColor: Int,
        val motifType: Int
    ) {
        SCI_FI(0xFF061529.toInt(), 0xFF0B2948.toInt(), 0xFF030A14.toInt(), 0x5538BDF8.toInt(), 0xFF38BDF8.toInt(), 0),
        HORROR(0xFF1F060A.toInt(), 0xFF3A0B14.toInt(), 0xFF090204.toInt(), 0x55EF4444.toInt(), 0xFFF87171.toInt(), 1),
        CRIME_NOIR(0xFF111827.toInt(), 0xFF1F2937.toInt(), 0xFF030712.toInt(), 0x44F59E0B.toInt(), 0xFFFBBF24.toInt(), 2),
        FANTASY(0xFF1E1038.toInt(), 0xFF3B1D6E.toInt(), 0xFF0C0618.toInt(), 0x55C084FC.toInt(), 0xFFC084FC.toInt(), 3),
        ACTION(0xFF2B1205.toInt(), 0xFF522008.toInt(), 0xFF0F0602.toInt(), 0x55F97316.toInt(), 0xFFFB923C.toInt(), 4),
        ROMANCE(0xFF330D24.toInt(), 0xFF5C163E.toInt(), 0xFF14050E.toInt(), 0x55F472B6.toInt(), 0xFFF472B6.toInt(), 3),
        COMEDY(0xFF072B26.toInt(), 0xFF0E4D43.toInt(), 0xFF041412.toInt(), 0x552DD4BF.toInt(), 0xFF2DD4BF.toInt(), 3),
        ANIMATION(0xFF0C2244.toInt(), 0xFF1B3F7A.toInt(), 0xFF061022.toInt(), 0x5560A5FA.toInt(), 0xFF93C5FD.toInt(), 0),
        CINEMA_DRAMA(0xFF161C2E.toInt(), 0xFF26314D.toInt(), 0xFF080B14.toInt(), 0x4494A3B8.toInt(), 0xFFCBD5E1.toInt(), 2)
    }

    private val theme: StoryTheme = pickTheme(title)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val motifPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val accentLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = theme.accentColor
    }
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val tagPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = theme.accentColor
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    // Cached geometry/shaders/text layout (zero allocations inside draw())
    private var cachedW = -1f
    private var cachedH = -1f
    private var cachedLayout: StaticLayout? = null
    private var cachedTextW = 0
    private var cachedTagWidth = 0f

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return
        if (w == cachedW && h == cachedH) return
        cachedW = w
        cachedH = h

        bgPaint.shader = LinearGradient(
            0f, 0f, w * 0.35f, h,
            intArrayOf(theme.topColor, theme.midColor, theme.botColor),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        glowPaint.shader = RadialGradient(
            w * 0.5f, h * 0.34f, (w.coerceAtLeast(h) * 0.62f).coerceAtLeast(10f),
            intArrayOf(theme.glowColor, Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        val cleanTitle = title.trim().ifBlank { "Kino" }
        titlePaint.textSize = (w * 0.085f).coerceIn(13f, 26f)
        cachedTextW = (w * 0.82f).toInt().coerceAtLeast(40)
        cachedLayout = StaticLayout.Builder
            .obtain(cleanTitle, 0, cleanTitle.length, titlePaint, cachedTextW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(3)
            .setLineSpacing(2f, 1.05f)
            .build()
        if (subtitleTag.isNotBlank()) {
            tagPaint.textSize = (w * 0.055f).coerceIn(10f, 16f)
            cachedTagWidth = tagPaint.measureText(subtitleTag)
        }
    }

    override fun draw(canvas: Canvas) {
        val b: Rect = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        if (w <= 0f || h <= 0f) return
        if (w != cachedW || h != cachedH || cachedLayout == null) {
            onBoundsChange(b)
        }

        canvas.drawRect(b, bgPaint)
        canvas.drawRect(b, glowPaint)

        // Subtle genre motif
        motifPaint.color = (theme.accentColor and 0x00FFFFFF) or 0x26000000
        when (theme.motifType) {
            0 -> {
                canvas.drawCircle(w * 0.5f, h * 0.34f, w * 0.28f, motifPaint)
                canvas.drawCircle(w * 0.5f, h * 0.34f, w * 0.42f, motifPaint)
            }
            1 -> {
                canvas.drawLine(0f, h * 0.25f, w, h * 0.68f, motifPaint)
                canvas.drawLine(w * 0.15f, 0f, w * 0.85f, h * 0.8f, motifPaint)
            }
            2 -> {
                val step = w / 6f
                for (i in 1..5) {
                    canvas.drawLine(step * i, h * 0.08f, step * i, h * 0.55f, motifPaint)
                }
            }
            3 -> {
                canvas.drawCircle(w * 0.24f, h * 0.26f, w * 0.14f, motifPaint)
                canvas.drawCircle(w * 0.76f, h * 0.38f, w * 0.18f, motifPaint)
            }
            else -> {
                canvas.drawLine(w * 0.1f, h * 0.48f, w * 0.5f, h * 0.18f, motifPaint)
                canvas.drawLine(w * 0.5f, h * 0.18f, w * 0.9f, h * 0.48f, motifPaint)
            }
        }

        // Accent bar & centered title
        val barW = w * 0.26f
        val barY = h * 0.22f
        canvas.drawRoundRect(
            (w - barW) * 0.5f, barY, (w + barW) * 0.5f, barY + (h * 0.018f).coerceAtLeast(3f),
            4f, 4f, accentLinePaint
        )

        val layout = cachedLayout ?: return
        canvas.save()
        val textY = (h * 0.30f).coerceAtLeast(barY + 12f)
        canvas.translate((w - cachedTextW) * 0.5f, textY)
        layout.draw(canvas)
        canvas.restore()

        if (subtitleTag.isNotBlank()) {
            canvas.drawText(
                subtitleTag,
                (w - cachedTagWidth) * 0.5f,
                (textY + layout.height + tagPaint.textSize * 1.4f).coerceAtMost(h * 0.78f),
                tagPaint
            )
        }
    }

    override fun setAlpha(alpha: Int) {
        bgPaint.alpha = alpha
        titlePaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        bgPaint.colorFilter = colorFilter
        titlePaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE

    companion object {
        private val rxSciFi = Regex("\\b(robot|sci|space|dune|matrix|cyber|alien|interstellar|blade|tron|star|mars|quantum|future|time|love\\s*,?\\s*death)\\b")
        private val rxHorror = Regex("\\b(horror|conjuring|ghost|dead|evil|nightmare|haunt|scream|demon|zombie|bhoot|stree|tumbbad|annabelle|insidious)\\b")
        private val rxCrime = Regex("\\b(prison|jail|cage|bandar|monkey|gang|mafia|narcos|breaking|crime|murder|detective|mirzapur|sacred|scam|godfather|heist|dark|joker)\\b")
        private val rxFantasy = Regex("\\b(harry|potter|lord|ring|dragon|witcher|throne|magic|stranger|arcane|avatar|kingdom|chronicle)\\b")
        private val rxAction = Regex("\\b(wick|fast|furious|mission|impossible|avengers|batman|spider|top\\s*gun|mad\\s*max|war|fighter|pathaan|jawan|kgf|rrr|pushpa|animal)\\b")
        private val rxRomance = Regex("\\b(love|romance|dil|pyaar|ishq|notebook|titanic|la\\s*la|before|wedding|heart)\\b")
        private val rxComedy = Regex("\\b(comedy|office|friends|brooklyn|panchayat|hera\\s*pheri|golmaal|dhamaal|hangover|ted|superbad)\\b")
        private val rxAnim = Regex("\\b(anime|spider-verse|pixar|disney|toy|shrek|kung\\s*fu|frozen|inside\\s*out|spirited|your\\s*name|arcane)\\b")

        private fun pickTheme(rawTitle: String): StoryTheme {
            val t = rawTitle.lowercase()
            return when {
                rxSciFi.containsMatchIn(t) -> StoryTheme.SCI_FI
                rxHorror.containsMatchIn(t) -> StoryTheme.HORROR
                rxCrime.containsMatchIn(t) -> StoryTheme.CRIME_NOIR
                rxFantasy.containsMatchIn(t) -> StoryTheme.FANTASY
                rxAction.containsMatchIn(t) -> StoryTheme.ACTION
                rxRomance.containsMatchIn(t) -> StoryTheme.ROMANCE
                rxComedy.containsMatchIn(t) -> StoryTheme.COMEDY
                rxAnim.containsMatchIn(t) -> StoryTheme.ANIMATION
                else -> {
                    val pool = StoryTheme.entries
                    pool[Math.floorMod(t.hashCode(), pool.size)]
                }
            }
        }
    }
}

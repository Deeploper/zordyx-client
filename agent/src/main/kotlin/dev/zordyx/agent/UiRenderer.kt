package dev.zordyx.agent

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.GradientPaint
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.Shape
import java.awt.geom.Arc2D
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import kotlin.math.roundToInt

/**
 * Paints the whole overlay UI (logical 960 x 600 units) into an ARGB image
 * with Java2D. The image is uploaded once as a single RGBA texture and drawn
 * as one quad by [InternalOverlay], so text uses the system font rasterizer
 * instead of a hand-packed glyph atlas.
 */
class UiRenderer(
    private val session: Session,
    private val config: Config,
    private val skin: BufferedImage?,
    private val capturing: Boolean,
    private val detachHovered: Boolean
) {
    fun render(scale: Double): BufferedImage {
        val w = (LOGICAL_W * scale).roundToInt().coerceAtLeast(1)
        val h = (LOGICAL_H * scale).roundToInt().coerceAtLeast(1)
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
            g.scale(w / LOGICAL_W, h / LOGICAL_H)
            paintScene(g)
        } finally {
            g.dispose()
        }
        return img
    }

    private fun paintScene(g: Graphics2D) {
        // Soft layered shadow inside the transparent margin.
        for (i in 6 downTo 1) {
            val alpha = 6 + (6 - i) * 4
            roundRect(
                g,
                16.0 - i,
                16.0 - i + 3.0,
                928.0 + i * 2.0,
                568.0 + i * 2.0,
                28.0 + i,
                Color(0, 0, 0, alpha)
            )
        }

        // Outer rounded shell.
        roundRect(
            g, 16.0, 16.0, 928.0, 568.0, 28.0,
            Color(15, 15, 18, 252), Color(255, 255, 255, 24), 1f
        )

        // Three panels.
        roundRect(g, 28.0, 28.0, 192.0, 544.0, 20.0, Color(24, 24, 28, 240), Color(255, 255, 255, 12), 1f)
        roundRect(g, 232.0, 28.0, 312.0, 544.0, 20.0, Color(21, 21, 25, 238), Color(255, 255, 255, 12), 1f)
        roundRect(g, 556.0, 28.0, 378.0, 544.0, 20.0, Color(21, 21, 25, 238), Color(255, 255, 255, 12), 1f)

        paintSidebar(g)
        paintModuleColumn(g)
        paintDetailColumn(g)
    }

    private fun paintSidebar(g: Graphics2D) {
        drawAvatar(g, 70.0, 72.0, 27.0)

        val name = session.username.ifBlank { "Player" }
        drawText(g, name, 108.0, 67.0, 15f, TEXT, bold = true, maxWidth = 100.0)
        drawText(g, "UID  ${session.uid}", 108.0, 85.0, 10f, MUTED, maxWidth = 100.0)

        drawLine(g, 44.0, 114.0, 204.0, 114.0, Color(255, 255, 255, 18))

        drawText(g, config.sectionName.uppercase(), 44.0, 138.0, 10f, DIM, bold = true)

        // The single section, selected.
        roundRect(
            g, 40.0, 150.0, 168.0, 40.0, 12.0,
            Color(45, 40, 68, 238), Color(139, 124, 246, 90), 1f
        )
        g.color = ACCENT
        g.fill(Ellipse2D.Double(54.0, 166.0, 7.0, 7.0))
        drawText(g, config.sectionName, 70.0, 175.0, 12.5f, TEXT, bold = true, maxWidth = 104.0)
        g.color = Color(255, 255, 255, 50)
        g.fill(Ellipse2D.Double(188.0, 168.0, 4.0, 4.0))

        // Bottom action: detach the overlay without closing Minecraft.
        roundRect(
            g, 40.0, 518.0, 168.0, 42.0, 12.0,
            if (detachHovered) Color(74, 32, 40, 246) else Color(32, 32, 39, 235),
            if (detachHovered) Color(248, 113, 113, 165) else Color(255, 255, 255, 14),
            1f
        )
        val iconColor = if (detachHovered) Color(254, 202, 202) else Color(226, 132, 132)
        g.color = iconColor
        g.stroke = BasicStroke(1.6f)
        g.draw(Arc2D.Double(53.0, 532.0, 14.0, 14.0, 55.0, 250.0, Arc2D.OPEN))
        g.drawLine(60, 530, 60, 538)
        drawText(
            g, "Detach", 76.0, 537.0, 11.5f,
            if (detachHovered) Color(254, 226, 226) else TEXT, bold = true
        )
        drawText(g, "Keeps Minecraft running", 76.0, 550.0, 8.5f, MUTED)

        drawText(g, config.moduleName, 44.0, 506.0, 10f, Color(255, 255, 255, 48))
    }

    private fun paintModuleColumn(g: Graphics2D) {
        // Search field.
        roundRect(g, 244.0, 40.0, 288.0, 34.0, 12.0, FIELD, Color(255, 255, 255, 18), 1f)
        drawText(g, "Search placeholder...", 262.0, 61.0, 11.5f, DIM)
        drawSearchIcon(g, 514.0, 57.0)

        // Category header.
        drawText(g, config.sectionName, 248.0, 103.0, 12.5f, TEXT, bold = true)
        drawGearIcon(g, 521.0, 97.0)
        drawLine(g, 244.0, 117.0, 532.0, 117.0, Color(255, 255, 255, 14))

        // The single module, selected.
        roundRect(
            g, 244.0, 128.0, 288.0, 54.0, 13.0,
            Color(38, 36, 52, 245), Color(139, 124, 246, 110), 1f
        )
        roundRect(g, 244.0, 143.0, 3.5, 24.0, 2.0, ACCENT)
        drawText(g, config.moduleName, 260.0, 152.0, 13.5f, TEXT, bold = true, maxWidth = 170.0)
        drawText(g, "Placeholder", 260.0, 169.0, 10.5f, MUTED)
        drawKeybindPill(g, 522.0, 144.0, config.keybind)

        // Quiet footer placeholder.
        drawText(g, "Placeholder", 256.0, 544.0, 10f, Color(255, 255, 255, 48))
    }

    private fun paintDetailColumn(g: Graphics2D) {
        // Header.
        drawText(g, config.moduleName, 572.0, 66.0, 20f, TEXT, bold = true, maxWidth = 348.0)
        drawText(g, "Placeholder", 572.0, 86.0, 11.5f, MUTED)
        drawLine(g, 572.0, 102.0, 922.0, 102.0, Color(255, 255, 255, 14))

        // Toggle row.
        roundRect(g, 572.0, 122.0, 26.0, 26.0, 8.0, ACCENT_SOFT, Color(139, 124, 246, 80), 1f)
        drawBolt(g, 585.0, 135.0, ACCENT)
        drawText(g, "Placeholder", 608.0, 135.0, 12.5f, TEXT, bold = true)
        drawText(g, "Placeholder", 608.0, 151.0, 10f, DIM)
        drawToggle(g, 882.0, 128.0, config.placeholderToggle)

        // Slider row.
        drawText(g, "Placeholder", 572.0, 194.0, 12.5f, TEXT, bold = true)
        drawRightText(g, "${config.placeholderSlider}%", 922.0, 194.0, 11f, MUTED, bold = true)
        drawSlider(g, 572.0, 208.0, 350.0, config.placeholderSlider)

        // Mode row (decorative placeholder value from config).
        drawText(g, "Placeholder", 572.0, 252.0, 12.5f, TEXT, bold = true)
        drawText(g, "Placeholder", 572.0, 268.0, 10f, DIM)
        roundRect(g, 820.0, 244.0, 102.0, 26.0, 8.0, FIELD, Color(255, 255, 255, 18), 1f)
        drawText(g, config.placeholderMode, 832.0, 261.0, 10.5f, MUTED, maxWidth = 70.0)
        drawChevron(g, 908.0, 257.0, MUTED)

        drawLine(g, 572.0, 292.0, 922.0, 292.0, Color(255, 255, 255, 14))

        // Keybind row.
        roundRect(g, 572.0, 310.0, 26.0, 26.0, 8.0, ACCENT_SOFT, Color(139, 124, 246, 70), 1f)
        drawKeyIcon(g, 585.0, 323.0, ACCENT)
        drawText(g, "Keybind", 608.0, 323.0, 12.5f, TEXT, bold = true)
        drawText(g, "Open / close the overlay", 608.0, 339.0, 10f, DIM)

        val label = if (capturing) "Press a key..." else config.keybind
        roundRect(
            g, 806.0, 310.0, 116.0, 28.0, 9.0,
            if (capturing) Color(52, 45, 86, 248) else FIELD,
            if (capturing) Color(139, 124, 246, 185) else Color(255, 255, 255, 20),
            1f
        )
        drawCentered(
            g, label, 864.0, 324.0, 10.5f,
            if (capturing) Color(216, 208, 255) else MUTED,
            bold = true
        )

        drawLine(g, 572.0, 360.0, 922.0, 360.0, Color(255, 255, 255, 14))

        // Decorative placeholder rows (all named Placeholder).
        val rows = doubleArrayOf(382.0, 418.0, 454.0, 490.0)
        for ((index, y) in rows.withIndex()) {
            roundRect(g, 572.0, y, 22.0, 22.0, 7.0, Color(255, 255, 255, 14))
            g.color = Color(255, 255, 255, 70)
            g.fill(Ellipse2D.Double(580.0, y + 8.0, 6.0, 6.0))
            drawText(g, "Placeholder", 604.0, y + 15.0, 11.5f, MUTED)
            when (index) {
                1 -> drawToggle(g, 880.0, y, false)
                else -> drawRightText(g, "Placeholder", 922.0, y + 15.0, 10.5f, DIM)
            }
            if (index < rows.size - 1) {
                drawLine(g, 572.0, y + 32.0, 922.0, y + 32.0, Color(255, 255, 255, 10))
            }
        }
    }

    // ------------------------------------------------------------------
    // Drawing helpers
    // ------------------------------------------------------------------

    private fun roundRect(
        g: Graphics2D,
        x: Double,
        y: Double,
        w: Double,
        h: Double,
        radius: Double,
        fill: Color?,
        stroke: Color? = null,
        strokeWidth: Float = 1f
    ) {
        if (w <= 0.0 || h <= 0.0) return
        val shape = RoundRectangle2D.Double(x, y, w, h, radius * 2.0, radius * 2.0)
        if (fill != null) {
            g.color = fill
            g.fill(shape)
        }
        if (stroke != null) {
            g.color = stroke
            g.stroke = BasicStroke(strokeWidth)
            g.draw(shape)
        }
    }

    private fun drawLine(g: Graphics2D, x1: Double, y1: Double, x2: Double, y2: Double, color: Color) {
        g.color = color
        g.stroke = BasicStroke(1f)
        g.drawLine(x1.roundToInt(), y1.roundToInt(), x2.roundToInt(), y2.roundToInt())
    }

    private fun setFont(g: Graphics2D, size: Float, bold: Boolean) {
        g.font = Font("Segoe UI", if (bold) Font.BOLD else Font.PLAIN, 12).deriveFont(size)
    }

    private fun textWidth(g: Graphics2D, value: String): Double =
        g.fontMetrics.getStringBounds(value, g).width

    private fun fitText(g: Graphics2D, value: String, maxWidth: Double?): String {
        if (maxWidth == null || textWidth(g, value) <= maxWidth) return value
        var candidate = value
        while (candidate.length > 1 && textWidth(g, "$candidate…") > maxWidth) {
            candidate = candidate.dropLast(1)
        }
        return "$candidate…"
    }

    private fun drawText(
        g: Graphics2D,
        value: String,
        x: Double,
        baseline: Double,
        size: Float,
        color: Color,
        bold: Boolean = false,
        maxWidth: Double? = null
    ) {
        setFont(g, size, bold)
        g.color = color
        val text = fitText(g, value, maxWidth)
        g.drawString(text, x.toFloat(), baseline.toFloat())
    }

    private fun drawRightText(
        g: Graphics2D,
        value: String,
        right: Double,
        baseline: Double,
        size: Float,
        color: Color,
        bold: Boolean = false
    ) {
        setFont(g, size, bold)
        g.color = color
        val width = textWidth(g, value)
        g.drawString(value, (right - width).toFloat(), baseline.toFloat())
    }

    private fun drawCentered(
        g: Graphics2D,
        value: String,
        centerX: Double,
        centerY: Double,
        size: Float,
        color: Color,
        bold: Boolean = false
    ) {
        setFont(g, size, bold)
        g.color = color
        val metrics = g.fontMetrics
        val width = metrics.getStringBounds(value, g).width
        val baseline = centerY + (metrics.ascent - metrics.descent) / 2.0
        g.drawString(value, (centerX - width / 2.0).toFloat(), baseline.toFloat())
    }

    private fun drawAvatar(g: Graphics2D, cx: Double, cy: Double, radius: Double) {
        val circle = Ellipse2D.Double(cx - radius, cy - radius, radius * 2.0, radius * 2.0)
        val oldClip = g.clip
        val oldPaint = g.paint
        val oldStroke = g.stroke

        g.clip = circle
        g.paint = GradientPaint(
            (cx - radius).toFloat(), (cy - radius).toFloat(), Color(139, 124, 246),
            (cx + radius).toFloat(), (cy + radius).toFloat(), Color(82, 62, 172)
        )
        g.fill(circle)

        val skinImage = skin
        if (skinImage != null && skinImage.width >= 64 && skinImage.height >= 32) {
            val x1 = (cx - radius).toInt()
            val y1 = (cy - radius).toInt()
            val x2 = (cx + radius).toInt()
            val y2 = (cy + radius).toInt()
            g.drawImage(skinImage, x1, y1, x2, y2, 8, 8, 16, 16, null)
            if (skinImage.height >= 64) {
                g.drawImage(skinImage, x1, y1, x2, y2, 40, 8, 48, 16, null)
            }
        } else {
            val letter = session.username.firstOrNull()?.uppercaseChar()?.toString() ?: "P"
            drawCentered(g, letter, cx, cy, 22f, Color.WHITE, bold = true)
        }

        g.paint = oldPaint
        g.clip = oldClip
        g.color = Color(139, 124, 246, 215)
        g.stroke = BasicStroke(2f)
        g.draw(circle)
        g.stroke = oldStroke
    }

    private fun drawToggle(g: Graphics2D, x: Double, y: Double, on: Boolean) {
        val track = RoundRectangle2D.Double(x, y, 40.0, 22.0, 22.0, 22.0)
        if (on) {
            g.paint = GradientPaint(x.toFloat(), y.toFloat(), Color(158, 142, 255), (x + 40.0).toFloat(), y.toFloat(), Color(124, 104, 240))
        } else {
            g.paint = Color(56, 57, 68)
        }
        g.fill(track)
        g.paint = Color(20, 20, 25)
        g.stroke = BasicStroke(1f)
        g.draw(track)
        val knobX = if (on) x + 29.0 else x + 11.0
        val knobY = y + 11.0
        g.color = if (on) Color.WHITE else Color(178, 181, 194)
        g.fill(Ellipse2D.Double(knobX - 7.0, knobY - 7.0, 14.0, 14.0))
    }

    private fun drawSlider(g: Graphics2D, x: Double, y: Double, width: Double, value: Int) {
        val pct = value.coerceIn(0, 100) / 100.0
        roundRect(g, x, y, width, 5.0, 2.5, TRACK)
        if (pct > 0.0) {
            roundRect(g, x, y, (width * pct).coerceAtLeast(5.0), 5.0, 2.5, ACCENT)
        }
        val knobX = x + width * pct
        val knobY = y + 2.5
        g.color = Color(139, 124, 246, 70)
        g.fill(Ellipse2D.Double(knobX - 9.5, knobY - 9.5, 19.0, 19.0))
        g.color = ACCENT
        g.fill(Ellipse2D.Double(knobX - 7.0, knobY - 7.0, 14.0, 14.0))
        g.color = Color.WHITE
        g.fill(Ellipse2D.Double(knobX - 2.5, knobY - 2.5, 5.0, 5.0))
    }

    private fun drawKeybindPill(g: Graphics2D, right: Double, y: Double, label: String) {
        setFont(g, 10f, true)
        val labelWidth = textWidth(g, label)
        val pillWidth = labelWidth + 20.0
        val x = right - pillWidth
        roundRect(g, x, y, pillWidth, 22.0, 11.0, Color(255, 255, 255, 18), Color(255, 255, 255, 24), 1f)
        drawCentered(g, label, x + pillWidth / 2.0, y + 11.0, 10f, MUTED, bold = true)
    }

    private fun drawSearchIcon(g: Graphics2D, cx: Double, cy: Double) {
        g.color = MUTED
        g.stroke = BasicStroke(1.4f)
        g.draw(Ellipse2D.Double(cx - 5.0, cy - 5.5, 9.0, 9.0))
        g.drawLine((cx + 3.0).roundToInt(), (cy + 3.0).roundToInt(), (cx + 7.0).roundToInt(), (cy + 7.0).roundToInt())
    }

    private fun drawGearIcon(g: Graphics2D, cx: Double, cy: Double) {
        g.color = MUTED
        g.stroke = BasicStroke(1.4f)
        g.draw(Ellipse2D.Double(cx - 6.0, cy - 6.0, 12.0, 12.0))
        g.draw(Ellipse2D.Double(cx - 2.2, cy - 2.2, 4.4, 4.4))
        for (i in 0 until 8) {
            val angle = Math.PI * 2.0 * i / 8.0
            val dx = Math.cos(angle)
            val dy = Math.sin(angle)
            g.drawLine(
                (cx + dx * 6.0).roundToInt(), (cy + dy * 6.0).roundToInt(),
                (cx + dx * 8.2).roundToInt(), (cy + dy * 8.2).roundToInt()
            )
        }
    }

    private fun drawBolt(g: Graphics2D, cx: Double, cy: Double, color: Color) {
        val path = Path2D.Double()
        path.moveTo(cx + 2.0, cy - 7.0)
        path.lineTo(cx - 4.0, cy + 1.0)
        path.lineTo(cx + 0.5, cy + 1.0)
        path.lineTo(cx - 2.0, cy + 7.0)
        path.lineTo(cx + 4.0, cy - 1.5)
        path.lineTo(cx - 0.5, cy - 1.5)
        path.closePath()
        g.color = color
        g.fill(path)
    }

    private fun drawKeyIcon(g: Graphics2D, cx: Double, cy: Double, color: Color) {
        g.color = color
        g.stroke = BasicStroke(1.4f)
        g.draw(Ellipse2D.Double(cx - 7.0, cy - 5.5, 7.5, 7.5))
        g.drawLine((cx + 0.5).roundToInt(), cy.roundToInt(), (cx + 7.0).roundToInt(), cy.roundToInt())
        g.drawLine((cx + 5.0).roundToInt(), cy.roundToInt(), (cx + 5.0).roundToInt(), (cy + 3.0).roundToInt())
        g.drawLine((cx + 2.0).roundToInt(), cy.roundToInt(), (cx + 2.0).roundToInt(), (cy + 2.5).roundToInt())
    }

    private fun drawChevron(g: Graphics2D, cx: Double, cy: Double, color: Color) {
        g.color = color
        g.stroke = BasicStroke(1.4f)
        g.drawLine((cx - 3.0).roundToInt(), (cy - 1.5).roundToInt(), cx.roundToInt(), (cy + 1.5).roundToInt())
        g.drawLine(cx.roundToInt(), (cy + 1.5).roundToInt(), (cx + 3.0).roundToInt(), (cy - 1.5).roundToInt())
    }

    companion object {
        const val LOGICAL_W = 960.0
        const val LOGICAL_H = 600.0

        // Palette
        private val TEXT = Color(244, 245, 249)
        private val MUTED = Color(160, 164, 178)
        private val DIM = Color(112, 116, 132)
        private val ACCENT = Color(139, 124, 246)
        private val ACCENT_SOFT = Color(139, 124, 246, 42)
        private val FIELD = Color(32, 32, 39)
        private val TRACK = Color(52, 53, 64)
    }
}

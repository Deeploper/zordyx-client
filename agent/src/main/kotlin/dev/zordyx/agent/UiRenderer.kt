package dev.zordyx.agent

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.GradientPaint
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Arc2D
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import kotlin.math.min
import kotlin.math.roundToInt

/** Hover and drag state passed from the overlay input code to the painter. */
data class UiVisualState(
    val hoverNav: String? = null,
    val hoverModule: String? = null,
    val hoverDetach: Boolean = false,
    val hoverSetting: String? = null,
    val activeSetting: String? = null,
    val moduleScroll: Float = 0f,
    val scrollbarActive: Boolean = false,
    val capturingKeybind: Boolean = false,
    val hoverFriend: Int = -1,
    /** Non-null while the Friends page is capturing a new friend's name. */
    val friendInput: String? = null,
    /** Current module search text and whether the search field has keyboard focus. */
    val searchQuery: String = "",
    val searchFocused: Boolean = false,
    /** Transient message shown at the bottom of the overlay (e.g. "Config saved"). */
    val notice: String? = null,
    /** Scroll offset of the settings list in the detail panel. */
    val detailScroll: Float = 0f
)

/**
 * Paints the whole glass overlay (logical 980 x 620 units, see [UiLayout])
 * with Java2D into one ARGB image. [InternalOverlay] uploads it as a single
 * texture and draws it as one quad.
 *
 * Layout, from the supplied reference images:
 *  - left sidebar: fitted blue key logo tile, player card (skin head,
 *    username, account type), Main / General navigation and the Detach button
 *  - middle column: selected section title, working search field and its
 *    searchable module list
 *  - right column: selected module title, keybind hint and its settings
 */
class UiRenderer(
    private val session: Session,
    private val config: Config,
    private val skin: BufferedImage?,
    private val state: UiVisualState
) {
    private val section = ModuleCatalog.section(config.section) ?: ModuleCatalog.sections.first()
    private val module = ModuleCatalog.module(section.id, config.module) ?: section.modules.first()

    // Settings / Themes backing values used to style the whole overlay.
    private val settingsModule = ModuleCatalog.module("general", "settings")
    private val themesModule = ModuleCatalog.module("general", "themes")
    private val glassSetting = (settingsModule?.settings?.firstOrNull { it.id == "glass" }) as? Setting.Toggle
    private val themeSetting = (themesModule?.settings?.firstOrNull { it.id == "theme" }) as? Setting.Dropdown
    private val accentSetting = (themesModule?.settings?.firstOrNull { it.id == "accent" }) as? Setting.Swatch
    private val opacitySetting = (themesModule?.settings?.firstOrNull { it.id == "opacity" }) as? Setting.Slider

    private fun themeName(): String {
        val m = themesModule ?: return "Glass Blue"
        val s = themeSetting ?: return "Glass Blue"
        return s.options.getOrElse(config.optionIndex(m, s)) { "Glass Blue" }
    }

    private fun glassEnabled(): Boolean {
        val m = settingsModule ?: return true
        val s = glassSetting ?: return true
        return config.bool(m, s)
    }

    private fun opacityFactor(): Float {
        val m = themesModule ?: return 0.9f
        val s = opacitySetting ?: return 0.9f
        return (config.number(m, s) / 100f).coerceIn(0.2f, 1f)
    }

    private fun accentRgb(): Int {
        val m = themesModule ?: return 0x38BDF8
        val s = accentSetting ?: return 0x38BDF8
        return ModuleCatalog.swatches.getOrElse(config.swatchIndex(m, s)) { 0x38BDF8 }
    }

    // ---- Live values from Settings / Themes --------------------------------

    private val opacity: Float = opacityFactor()
    private val glass: Boolean = glassEnabled()
    private val theme: String = themeName()

    private fun rgbColor(rgb: Int, alpha: Int): Color = Color(
        (rgb shr 16) and 0xFF,
        (rgb shr 8) and 0xFF,
        rgb and 0xFF,
        alpha.coerceIn(0, 255)
    )

    private fun alphaScale(alpha: Int, extra: Float = 1f): Int =
        (alpha * opacity * extra).roundToInt().coerceIn(0, 255)

    private fun withOpacity(color: Color, extra: Float = 1f): Color =
        Color(color.red, color.green, color.blue, alphaScale(color.alpha, extra))

    private fun accent(alpha: Int): Color = rgbColor(accentRgb(), alpha)

    private fun accentDark(alpha: Int): Color {
        val rgb = accentRgb()
        return Color(
            (((rgb shr 16) and 0xFF) * 70) / 100,
            (((rgb shr 8) and 0xFF) * 70) / 100,
            ((rgb and 0xFF) * 70) / 100,
            alpha.coerceIn(0, 255)
        )
    }

    private fun accentLight(alpha: Int): Color {
        val rgb = accentRgb()
        fun channel(value: Int): Int = value + ((255 - value) * 52) / 100
        return Color(
            channel((rgb shr 16) and 0xFF),
            channel((rgb shr 8) and 0xFF),
            channel(rgb and 0xFF),
            alpha.coerceIn(0, 255)
        )
    }

    private fun shellTop(): Color = withOpacity(
        when (theme) {
            "Glass Dark" -> Color(46, 54, 74, 244)
            "Midnight" -> Color(72, 48, 128, 242)
            else -> Color(128, 148, 180, 226)
        }
    )

    private fun shellBottom(): Color = withOpacity(
        when (theme) {
            "Glass Dark" -> Color(20, 25, 39, 248)
            "Midnight" -> Color(26, 16, 58, 248)
            else -> Color(58, 72, 102, 238)
        }
    )

    private fun panelTint(): Color = when (theme) {
        "Glass Dark" -> Color(164, 182, 220)
        "Midnight" -> Color(214, 202, 255)
        else -> Color(255, 255, 255)
    }

    /** Panel fill: frosted tinted glass when Glass Background is on, flat dark when off. */
    private fun panelFill(alpha: Int): Color {
        if (!glass) return Color(14, 22, 38, alphaScale(alpha, 1.15f))
        val tint = panelTint()
        return Color(tint.red, tint.green, tint.blue, alphaScale(alpha))
    }

    fun render(scale: Double): BufferedImage {
        val w = (UiLayout.WIDTH * scale).roundToInt().coerceAtLeast(1)
        val h = (UiLayout.HEIGHT * scale).roundToInt().coerceAtLeast(1)
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
            g.scale(w / UiLayout.WIDTH.toDouble(), h / UiLayout.HEIGHT.toDouble())
            paintScene(g)
        } finally {
            g.dispose()
        }
        return img
    }

    // ------------------------------------------------------------------
    // Scene
    // ------------------------------------------------------------------

    private fun paintScene(g: Graphics2D) {
        // Soft shadow under the glass shell.
        for (i in 8 downTo 1) {
            roundRect(
                g,
                UiLayout.shell.x - i, UiLayout.shell.y - i + 5.0,
                UiLayout.shell.w + i * 2.0, UiLayout.shell.h + i * 2.0,
                32.0 + i, Color(4, 10, 22, 7 + (8 - i) * 2), null
            )
        }

        val shellShape = RoundRectangle2D.Double(
            UiLayout.shell.x.toDouble(), UiLayout.shell.y.toDouble(),
            UiLayout.shell.w.toDouble(), UiLayout.shell.h.toDouble(), 64.0, 64.0
        )
        g.paint = GradientPaint(0f, UiLayout.shell.y, shellTop(), 0f, UiLayout.shell.bottom, shellBottom())
        g.fill(shellShape)

        // Frosted sheen and an accent glow, clipped inside the shell (glass only).
        val oldClip = g.clip
        g.clip(shellShape)
        if (glass) {
            g.paint = GradientPaint(
                14f, 14f, withOpacity(Color(255, 255, 255, 54)), 430f, 360f,
                withOpacity(Color(255, 255, 255, 0))
            )
            g.fill(shellShape)
            g.paint = GradientPaint(
                952f, 606f, accent(56), 560f, 320f, accent(0)
            )
            g.fill(shellShape)
        }
        g.clip = oldClip

        g.color = Color(255, 255, 255, if (glass) 110 else 70)
        g.stroke = BasicStroke(1.2f)
        g.draw(shellShape)
        g.color = Color(255, 255, 255, if (glass) 34 else 24)
        g.stroke = BasicStroke(1f)
        g.draw(RoundRectangle2D.Double(15.5, 15.5, UiLayout.shell.w - 3.0, UiLayout.shell.h - 3.0, 61.0, 61.0))

        glassPanel(g, UiLayout.sidebar, 22.0, 34, 16, 52)
        glassPanel(g, UiLayout.middle, 22.0, 24, 10, 40)
        glassPanel(g, UiLayout.detail, 22.0, 30, 12, 46)

        paintSidebar(g)
        paintMiddle(g)
        paintDetail(g)
        paintNotice(g)
    }

    private fun glassPanel(g: Graphics2D, r: RectF, radius: Double, topAlpha: Int, bottomAlpha: Int, borderAlpha: Int) {
        val shape = RoundRectangle2D.Double(
            r.x.toDouble(), r.y.toDouble(), r.w.toDouble(), r.h.toDouble(), radius * 2.0, radius * 2.0
        )
        g.paint = GradientPaint(r.x, r.y, panelFill(topAlpha), r.x, r.bottom, panelFill(bottomAlpha))
        g.fill(shape)
        g.color = if (glass) Color(255, 255, 255, borderAlpha) else Color(255, 255, 255, 44)
        g.stroke = BasicStroke(1f)
        g.draw(shape)
    }

    /** Transient toast shown after config save/load/reset or friend actions. */
    private fun paintNotice(g: Graphics2D) {
        val text = state.notice ?: return
        setFont(g, 11.5f, true)
        val width = (textWidth(g, text) + 38.0).coerceAtLeast(120.0)
        val x = (UiLayout.WIDTH - width) / 2.0
        val y = 568.0
        roundRect(g, x, y, width, 28.0, 14.0, Color(9, 16, 30, 226), accent(170), 1f)
        drawCentered(g, text, UiLayout.WIDTH / 2.0, y + 14.0, 11.5f, Color(240, 248, 255), bold = true)
    }

    // ------------------------------------------------------------------
    // Sidebar
    // ------------------------------------------------------------------

    private fun paintSidebar(g: Graphics2D) {
        // Logo tile: the player's skin head (the blue key logo is the fallback).
        val logoRect = UiLayout.logo
        val logoShape = RoundRectangle2D.Double(
            logoRect.x.toDouble(), logoRect.y.toDouble(), logoRect.w.toDouble(), logoRect.h.toDouble(), 40.0, 40.0
        )
        g.paint = GradientPaint(logoRect.x, logoRect.y, Color(255, 255, 255, 64), logoRect.x, logoRect.bottom, Color(255, 255, 255, 20))
        g.fill(logoShape)
        // Always show the blue key logo, trimmed and fitted in the tile.
        val logo = logoImage
        if (logo != null) {
            // Fit the cropped key inside the tile at its natural aspect ratio, centred.
            val pad = 10.0
            val availW = logoRect.w - pad * 2.0
            val availH = logoRect.h - pad * 2.0
            val factor = min(availW / logo.width, availH / logo.height)
            val drawW = logo.width * factor
            val drawH = logo.height * factor
            val drawX = logoRect.x + (logoRect.w - drawW) / 2.0
            val drawY = logoRect.y + (logoRect.h - drawH) / 2.0
            g.drawImage(
                logo,
                drawX.roundToInt(), drawY.roundToInt(),
                drawW.roundToInt(), drawH.roundToInt(),
                null
            )
        } else {
            fallbackKey(g, logoRect.x + logoRect.w / 2.0, logoRect.y + logoRect.h / 2.0)
        }
        g.color = Color(255, 255, 255, 86)
        g.stroke = BasicStroke(1.2f)
        g.draw(logoShape)

        drawText(g, "Zordyx", 130.0, 82.0, 17f, TEXT, bold = true)
        drawText(g, "C L I E N T", 131.0, 99.0, 8f, Color(192, 230, 250, 235), bold = true)

        // Player card.
        val card = UiLayout.userCard
        roundRect(g, card.x, card.y, card.w, card.h, 16.0, Color(255, 255, 255, 22), Color(255, 255, 255, 42), 1f)
        drawAvatar(g, 72.0, 159.0, 17.0)
        val name = session.username.ifBlank { "Player" }
        val accountType = AccountResolver.normalizeAccountType(session.uid)
            .ifBlank { AccountResolver.CRACKED_OFFLINE }
        drawText(g, name, 98.0, 156.0, 12.5f, TEXT, bold = true, maxWidth = 126.0)
        drawText(g, "UID  $accountType", 98.0, 172.5, 8.8f, MUTED, maxWidth = 130.0)

        // Main group.
        drawGroupLabel(g, "Main", 202.0)
        ModuleCatalog.mainNav.forEachIndexed { index, item ->
            drawNavItem(g, UiLayout.mainNavRect(index), item, isNavSelected(item), state.hoverNav == item.key)
        }

        // General group.
        drawGroupLabel(g, "General", 391.0)
        ModuleCatalog.generalNav.forEachIndexed { index, item ->
            drawNavItem(g, UiLayout.generalNavRect(index), item, isNavSelected(item), state.hoverNav == item.key)
        }

        // Detach button: unloads the overlay without closing Minecraft.
        val detach = UiLayout.detach
        val hover = state.hoverDetach
        roundRect(
            g, detach.x, detach.y, detach.w, detach.h, 13.0,
            if (hover) Color(248, 113, 113, 88) else Color(255, 255, 255, 16),
            if (hover) Color(254, 202, 202, 185) else Color(255, 255, 255, 38),
            1f
        )
        val cy = detach.y + detach.h / 2.0
        val powerX = detach.x + 68.0
        val powerColor = if (hover) Color(254, 232, 232) else Color(244, 180, 180)
        g.color = powerColor
        g.stroke = BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(Arc2D.Double(powerX - 6.0, cy - 6.0, 12.0, 12.0, 40.0, 280.0, Arc2D.OPEN))
        g.drawLine(powerX.roundToInt(), (cy - 7.5).roundToInt(), powerX.roundToInt(), (cy - 1.0).roundToInt())
        if (hover) {
            drawText(g, "Detach", powerX + 17.0, cy + 4.2, 11.5f, Color(255, 240, 240), bold = true)
        } else {
            drawText(g, "Detach", powerX + 17.0, cy + 4.2, 11.5f, MUTED, bold = true)
        }
    }

    private fun isNavSelected(item: NavItem): Boolean =
        config.section == item.sectionId && (item.moduleId == null || config.module == item.moduleId)

    private fun drawGroupLabel(g: Graphics2D, label: String, baseline: Double) {
        setFont(g, 9.0f, true)
        val width = textWidth(g, label)
        val centerX = 138.0
        val lineY = (baseline - 3.2).roundToInt()
        g.color = Color(255, 255, 255, 46)
        g.stroke = BasicStroke(1f)
        g.drawLine(56, lineY, (centerX - width / 2.0 - 9.0).roundToInt(), lineY)
        g.drawLine((centerX + width / 2.0 + 9.0).roundToInt(), lineY, 220, lineY)
        drawCentered(g, label, centerX, baseline - 3.2, 9.0f, DIM, bold = true)
    }

    private fun drawNavItem(g: Graphics2D, r: RectF, item: NavItem, selected: Boolean, hovered: Boolean) {
        if (selected) {
            roundRect(g, r.x, r.y, r.w, r.h, 10.0, accent(48), accent(175), 1.2f)
        } else if (hovered) {
            roundRect(g, r.x, r.y, r.w, r.h, 10.0, Color(255, 255, 255, 18), accent(80), 1f)
        }
        val cy = r.y + r.h / 2.0
        if (selected) {
            g.color = accent(255)
            g.fill(Ellipse2D.Double(r.x + 7.0, cy - 2.2, 4.4, 4.4))
        }
        drawIcon(g, item.icon, r.x + 23.0, cy, if (selected) TEXT else MUTED)
        drawText(
            g, item.label, r.x + 38.0, cy + 4.0, 11.5f,
            if (selected) TEXT else MUTED, bold = selected, maxWidth = r.w - 46.0
        )
    }

    // ------------------------------------------------------------------
    // Middle column: section title, search field, module list
    // ------------------------------------------------------------------

    private fun paintMiddle(g: Graphics2D) {
        val query = state.searchQuery
        val searching = query.isNotBlank()
        val visibleModules = if (searching) ModuleCatalog.searchModules(query) else section.modules
        drawText(g, if (searching) "Search" else section.name, 280.0, 67.0, 18.5f, TEXT, bold = true, maxWidth = 104.0)

        val search = UiLayout.search
        roundRect(
            g, search.x, search.y, search.w, search.h, 11.0, FIELD_FILL,
            if (state.searchFocused) accent(200) else FIELD_BORDER,
            if (state.searchFocused) 1.4f else 1f
        )
        val placeholder = if (state.searchFocused) "Type to search..." else "Search..."
        val caret = if (state.searchFocused) "|" else ""
        val searchLabel = if (query.isEmpty()) placeholder else query + caret
        drawText(
            g, searchLabel, search.x + 13.0, search.y + 20.5, 10.5f,
            if (query.isEmpty() && !state.searchFocused) DIM else TEXT,
            bold = query.isNotEmpty(),
            maxWidth = search.w - 44.0
        )
        if (query.isNotEmpty()) {
            drawClearIcon(g, search.right - 19.0, search.y + search.h / 2.0)
        } else {
            drawSearchIcon(g, search.right - 19.0, search.y + search.h / 2.0)
        }

        g.color = Color(255, 255, 255, 36)
        g.stroke = BasicStroke(1f)
        g.drawLine(280, 92, 540, 92)

        val viewport = UiLayout.moduleViewport
        val oldClip = g.clip
        g.clip(Rectangle2D.Double(viewport.x.toDouble(), viewport.y.toDouble(), viewport.w.toDouble(), viewport.h.toDouble()))
        visibleModules.forEachIndexed { index, item ->
            val rect = UiLayout.moduleRect(index, state.moduleScroll)
            if (rect.bottom >= viewport.y && rect.y <= viewport.bottom) {
                drawModuleCard(
                    g, rect, item, item.sectionId == section.id && item.id == module.id,
                    state.hoverModule == item.id, config.isEnabled(item)
                )
            }
        }
        if (visibleModules.isEmpty()) {
            drawCentered(
                g, if (searching) "No modules found" else "No modules",
                viewport.x + viewport.w / 2.0, viewport.y + 150.0, 12f, DIM, bold = true
            )
        }
        g.clip = oldClip

        val thumb = UiLayout.moduleScrollThumb(visibleModules.size, state.moduleScroll)
        if (thumb != null) {
            val track = UiLayout.moduleScrollTrack()
            roundRect(g, track.x, track.y, track.w, track.h, 2.0, Color(255, 255, 255, 22), null)
            roundRect(
                g, thumb.x, thumb.y, thumb.w, thumb.h, 2.0,
                if (state.scrollbarActive) accent(225) else Color(255, 255, 255, 96), null
            )
        }
    }

    private fun drawModuleCard(
        g: Graphics2D, r: RectF, item: Module, selected: Boolean, hovered: Boolean, enabled: Boolean
    ) {
        val cy = r.y + r.h / 2.0
        if (selected) {
            val shape = RoundRectangle2D.Double(
                r.x.toDouble(), r.y.toDouble(), r.w.toDouble(), r.h.toDouble(), 28.0, 28.0
            )
            g.paint = GradientPaint(r.x, r.y, accentLight(88), r.right, r.bottom, accentDark(72))
            g.fill(shape)
            g.color = accentLight(180)
            g.stroke = BasicStroke(1.3f)
            g.draw(shape)
        } else if (enabled) {
            roundRect(g, r.x, r.y, r.w, r.h, 14.0, Color(52, 211, 153, 24), Color(110, 231, 183, 118), 1f)
        } else if (hovered) {
            roundRect(g, r.x, r.y, r.w, r.h, 14.0, Color(255, 255, 255, 26), Color(255, 255, 255, 48), 1f)
        } else {
            roundRect(g, r.x, r.y, r.w, r.h, 14.0, Color(255, 255, 255, 13), Color(255, 255, 255, 25), 1f)
        }

        roundRect(
            g, r.x + 12.0, cy - 14.0, 28.0, 28.0, 9.0,
            when {
                enabled -> Color(52, 211, 153, 78)
                selected -> accent(84)
                else -> Color(255, 255, 255, 20)
            },
            when {
                enabled -> Color(134, 239, 172, 190)
                selected -> accentLight(175)
                else -> Color(255, 255, 255, 30)
            },
            1f
        )
        if (enabled) {
            drawCheck(g, r.x + 26.0, cy, 1.0, Color(226, 255, 240))
        } else {
            drawSparkle(g, r.x + 26.0, cy, 5.4, if (selected) Color(240, 250, 255) else MUTED)
        }
        drawText(
            g, item.name, r.x + 50.0, cy + 4.6,
            if (selected) 13.5f else 12.5f,
            if (selected) TEXT else Color(230, 238, 248, 242),
            bold = selected, maxWidth = r.w - 84.0
        )
        if (selected) {
            drawGear(g, r.right - 24.0, cy, 0.82, Color(224, 240, 255, 235))
        } else {
            drawDots(g, r.right - 24.0, cy, MUTED)
        }
    }

    // ------------------------------------------------------------------
    // Right column: module title and settings
    // ------------------------------------------------------------------

    private fun paintDetail(g: Graphics2D) {
        drawText(g, module.name, UiLayout.DETAIL_LEFT.toDouble(), 68.0, 20.5f, TEXT, bold = true, maxWidth = 224.0)

        // Keybind hint chip.
        setFont(g, 9.5f, true)
        val keyLabel = config.keybind
        val chipW = textWidth(g, keyLabel) + 30.0
        val chipX = UiLayout.DETAIL_RIGHT - chipW
        roundRect(g, chipX, 46.0, chipW, 22.0, 11.0, accent(24), accent(110), 1f)
        g.color = accent(255)
        g.fill(Ellipse2D.Double(chipX + 9.0, 55.0, 4.4, 4.4))
        drawText(g, keyLabel, chipX + 18.0, 60.6, 9.5f, MUTED, bold = true)

        g.color = Color(255, 255, 255, 36)
        g.stroke = BasicStroke(1f)
        g.drawLine(UiLayout.DETAIL_LEFT.toInt(), 88, UiLayout.DETAIL_RIGHT.toInt(), 88)

        val rows = UiLayout.settingsRows(module, state.detailScroll)
        val viewport = UiLayout.detailViewport
        val oldClip = g.clip
        g.clip(Rectangle2D.Double(viewport.x.toDouble(), viewport.y.toDouble(), viewport.w.toDouble(), viewport.h.toDouble()))
        rows.forEachIndexed { index, row ->
            val setting = row.setting
            val hovered = state.hoverSetting == setting.id
            val active = state.activeSetting == setting.id
            if (row.rect.bottom >= viewport.y && row.rect.y <= viewport.bottom) {
                if (hovered || active) {
                    roundRect(g, row.rect.x, row.rect.y, row.rect.w, row.rect.h, 10.0, accent(18), null)
                }
                when (setting) {
                    is Setting.Toggle -> drawToggleRow(g, row, setting, hovered)
                    is Setting.Dropdown -> drawDropdownRow(g, row, setting, hovered)
                    is Setting.Keybind -> drawKeybindRow(g, row, setting, hovered)
                    is Setting.Slider -> drawSliderRow(g, row, setting, hovered || active)
                    is Setting.Swatch -> drawSwatchRow(g, row, setting, hovered)
                    is Setting.Action -> drawActionRow(g, row, setting, hovered)
                }
                if (index < rows.lastIndex) {
                    g.color = Color(255, 255, 255, 20)
                    g.stroke = BasicStroke(1f)
                    val y = (row.rect.bottom + 2.0).roundToInt()
                    g.drawLine(UiLayout.DETAIL_LEFT.toInt(), y, UiLayout.DETAIL_RIGHT.toInt(), y)
                }
            }
        }

        if (section.id == "general" && module.id == "friends") {
            drawFriendsList(g)
        }
        g.clip = oldClip

        val thumb = UiLayout.detailScrollThumb(module, state.detailScroll)
        if (thumb != null) {
            val track = UiLayout.detailScrollTrack()
            roundRect(g, track.x, track.y, track.w, track.h, 2.0, Color(255, 255, 255, 22), null)
            roundRect(
                g, thumb.x, thumb.y, thumb.w, thumb.h, 2.0,
                if (state.scrollbarActive) accent(225) else Color(255, 255, 255, 96), null
            )
        }
    }

    private fun drawActionRow(g: Graphics2D, row: SettingRow, setting: Setting.Action, hovered: Boolean) {
        val box = UiLayout.actionRect(row)
        val danger = setting.id == "reset"
        val fill = when {
            danger && hovered -> Color(248, 113, 113, 52)
            danger -> Color(248, 113, 113, 22)
            hovered -> accent(52)
            else -> accent(26)
        }
        val border = when {
            danger && hovered -> Color(254, 202, 202, 180)
            danger -> Color(254, 202, 202, 96)
            hovered -> accent(195)
            else -> accent(110)
        }
        roundRect(g, box.x, box.y, box.w, box.h, 10.0, fill, border, 1f)
        drawCentered(g, setting.label, box.x + box.w / 2.0, box.y + box.h / 2.0, 11.5f, TEXT, bold = true)
    }

    // ------------------------------------------------------------------
    // Friends page
    // ------------------------------------------------------------------

    private fun drawFriendsList(g: Graphics2D) {
        val top = UiLayout.friendListTop(module)
        val maxRows = ((588f - top) / 34f).toInt().coerceAtLeast(1)
        val input = state.friendInput
        var rowIndex = 0

        if (input != null && rowIndex < maxRows) {
            drawFriendInputRow(g, UiLayout.friendRow(rowIndex, top), input)
            rowIndex++
        }

        val friends = config.friends.toList()
        if (friends.isEmpty() && input == null) {
            drawText(
                g, "No friends yet. Click Add Friend to add someone.", UiLayout.DETAIL_LEFT.toDouble(), top + 20.0,
                11f, DIM, maxWidth = 330.0
            )
            return
        }

        var shown = 0
        for ((friendIndex, name) in friends.withIndex()) {
            if (rowIndex >= maxRows) break
            val row = UiLayout.friendRow(rowIndex, top)
            drawFriendRow(g, row, friendIndex, name)
            rowIndex++
            shown++
        }
        if (shown < friends.size) {
            drawText(
                g, "+${friends.size - shown} more", UiLayout.DETAIL_LEFT.toDouble(), top + rowIndex * 34f + 14.0,
                10f, MUTED, bold = true
            )
        }
    }

    private fun drawFriendInputRow(g: Graphics2D, row: RectF, text: String) {
        val field = RectF(row.x + 8f, row.y + 2f, row.w - 16f, row.h - 4f)
        roundRect(g, field.x, field.y, field.w, field.h, 9.0, Color(12, 22, 40, 150), accent(180), 1f)
        val empty = text.isEmpty()
        val label = if (empty) "Type a name..." else "$text|"
        drawText(
            g, label, field.x + 12.0, row.y + 19.5, 11.5f,
            if (empty) DIM else TEXT, bold = !empty, maxWidth = field.w - 86.0
        )
        drawRightText(g, "Enter to add", field.right - 10.0, row.y + 19.0, 9f, accentLight(220), bold = true)
    }

    private fun drawFriendRow(g: Graphics2D, row: RectF, friendIndex: Int, name: String) {
        val hovered = state.hoverFriend == friendIndex
        roundRect(
            g, row.x, row.y, row.w, row.h, 10.0,
            if (hovered) accent(24) else Color(255, 255, 255, 12),
            if (hovered) accent(110) else Color(255, 255, 255, 26), 1f
        )
        val cx = row.x + 22.0
        val cy = row.y + row.h / 2.0
        g.color = accent(70)
        g.fill(Ellipse2D.Double(cx - 11.0, cy - 11.0, 22.0, 22.0))
        g.color = accent(180)
        g.stroke = BasicStroke(1f)
        g.draw(Ellipse2D.Double(cx - 11.0, cy - 11.0, 22.0, 22.0))
        val letter = name.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
        drawCentered(g, letter, cx, cy, 10.5f, TEXT, bold = true)
        drawText(g, name, row.x + 42.0, cy + 4.0, 12f, TEXT, bold = true, maxWidth = row.w - 92.0)

        val remove = UiLayout.friendRemoveRect(row)
        roundRect(
            g, remove.x, remove.y, remove.w, remove.h, 8.0,
            if (hovered) Color(248, 113, 113, 54) else Color(255, 255, 255, 10),
            if (hovered) Color(254, 202, 202, 160) else Color(255, 255, 255, 34), 1f
        )
        val rx = remove.x + remove.w / 2.0
        val ry = remove.y + remove.h / 2.0
        g.color = if (hovered) Color(255, 228, 228) else MUTED
        g.stroke = BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.drawLine((rx - 4.0).roundToInt(), (ry - 4.0).roundToInt(), (rx + 4.0).roundToInt(), (ry + 4.0).roundToInt())
        g.drawLine((rx + 4.0).roundToInt(), (ry - 4.0).roundToInt(), (rx - 4.0).roundToInt(), (ry + 4.0).roundToInt())
    }

    private fun drawToggleRow(g: Graphics2D, row: SettingRow, setting: Setting.Toggle, hovered: Boolean) {
        val y = row.rect.y
        drawText(g, setting.label, UiLayout.DETAIL_LEFT.toDouble(), y + 24.0, 12.5f, TEXT, bold = true, maxWidth = 270.0)
        drawToggle(g, UiLayout.toggleRect(row), config.bool(module, setting), hovered)
    }

    private fun drawDropdownRow(g: Graphics2D, row: SettingRow, setting: Setting.Dropdown, hovered: Boolean) {
        val y = row.rect.y
        drawText(g, setting.label, UiLayout.DETAIL_LEFT.toDouble(), y + 21.0, 13f, TEXT, bold = true, maxWidth = 132.0)
        val box = UiLayout.dropdownRect(row)
        roundRect(
            g, box.x, box.y, box.w, box.h, 10.0, FIELD_FILL,
            if (hovered) accent(150) else FIELD_BORDER, 1f
        )
        val value = setting.options.getOrElse(config.optionIndex(module, setting)) { "" }
        drawText(g, value, box.x + 12.0, box.y + 18.6, 11f, Color(234, 241, 250), maxWidth = box.w - 38.0)
        drawChevron(g, box.right - 14.0, box.y + box.h / 2.0, MUTED)
    }

    private fun drawKeybindRow(g: Graphics2D, row: SettingRow, setting: Setting.Keybind, hovered: Boolean) {
        val y = row.rect.y
        val capturing = state.capturingKeybind
        drawText(g, setting.label, UiLayout.DETAIL_LEFT.toDouble(), y + 21.0, 13f, TEXT, bold = true, maxWidth = 132.0)
        val box = UiLayout.keybindRect(row)
        roundRect(
            g, box.x, box.y, box.w, box.h, 10.0,
            if (capturing) accent(56) else FIELD_FILL,
            when {
                capturing -> accent(225)
                hovered -> accent(150)
                else -> FIELD_BORDER
            },
            1f
        )
        val text = if (capturing) "Press a key..." else config.keybind
        drawText(
            g, text, box.x + 12.0, box.y + 18.6, 11f,
            if (capturing) Color(214, 238, 255) else Color(234, 241, 250),
            bold = capturing, maxWidth = box.w - 46.0
        )
        if (!capturing) {
            drawDots(g, box.right - 18.0, box.y + box.h / 2.0, MUTED)
        }
    }

    private fun drawSliderRow(g: Graphics2D, row: SettingRow, setting: Setting.Slider, glow: Boolean) {
        val y = row.rect.y
        val value = config.number(module, setting)
        drawText(g, setting.label, UiLayout.DETAIL_LEFT.toDouble(), y + 19.0, 12.5f, TEXT, bold = true, maxWidth = 220.0)
        drawRightText(g, UiLayout.formatSlider(setting, value), UiLayout.DETAIL_RIGHT.toDouble(), y + 19.0, 11f, MUTED, bold = true)
        val track = UiLayout.sliderTrack(row)
        val fraction = UiLayout.sliderFraction(setting, value)
        roundRect(g, track.x.toDouble(), track.y.toDouble(), track.w.toDouble(), track.h.toDouble(), track.h / 2.0, TRACK, null)
        if (fraction > 0.001f) {
            val shape = RoundRectangle2D.Double(
                track.x.toDouble(), track.y.toDouble(),
                (track.w * fraction).coerceAtLeast(track.h).toDouble(), track.h.toDouble(),
                track.h.toDouble(), track.h.toDouble()
            )
            g.paint = GradientPaint(track.x, track.y, accentLight(255), track.right, track.y, accentDark(255))
            g.fill(shape)
        }
        val kx = track.x + track.w * fraction
        val ky = track.y + track.h / 2.0
        g.color = accent(if (glow) 100 else 50)
        g.fill(Ellipse2D.Double(kx - 11.0, ky - 11.0, 22.0, 22.0))
        g.color = Color(10, 18, 34, 70)
        g.fill(Ellipse2D.Double(kx - 6.4, ky - 5.6, 12.8, 12.8))
        g.color = Color.WHITE
        g.fill(Ellipse2D.Double(kx - 6.0, ky - 6.0, 12.0, 12.0))
        g.color = accent(215)
        g.stroke = BasicStroke(1f)
        g.draw(Ellipse2D.Double(kx - 6.0, ky - 6.0, 12.0, 12.0))
    }

    private fun drawSwatchRow(g: Graphics2D, row: SettingRow, setting: Setting.Swatch, hovered: Boolean) {
        val y = row.rect.y
        drawText(g, setting.label, UiLayout.DETAIL_LEFT.toDouble(), y + 26.0, 12.5f, TEXT, bold = true, maxWidth = 240.0)
        drawPalette(g, UiLayout.DETAIL_RIGHT.toDouble() - 52.0, y + 22.0, if (hovered) TEXT else MUTED)
        val index = config.swatchIndex(module, setting)
        val rgb = ModuleCatalog.swatches.getOrElse(index) { 0x38BDF8 }
        val col = Color((rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF)
        val cx = UiLayout.DETAIL_RIGHT - 20.0
        val cy = y + 22.0
        g.color = Color(col.red, col.green, col.blue, if (hovered) 96 else 56)
        g.fill(Ellipse2D.Double(cx - 14.0, cy - 14.0, 28.0, 28.0))
        g.color = col
        g.fill(Ellipse2D.Double(cx - 8.5, cy - 8.5, 17.0, 17.0))
        g.color = Color(255, 255, 255, 190)
        g.stroke = BasicStroke(1.4f)
        g.draw(Ellipse2D.Double(cx - 8.5, cy - 8.5, 17.0, 17.0))
    }

    // ------------------------------------------------------------------
    // Controls and icons
    // ------------------------------------------------------------------

    private fun drawToggle(g: Graphics2D, r: RectF, on: Boolean, hovered: Boolean) {
        val ky = r.y + r.h / 2.0
        val kx = if (on) r.right - 10.0 else r.x + 10.0
        if (on) {
            g.color = accent(72)
            g.fill(Ellipse2D.Double(kx - 13.0, ky - 13.0, 26.0, 26.0))
        }
        val track = RoundRectangle2D.Double(r.x.toDouble(), r.y.toDouble(), r.w.toDouble(), r.h.toDouble(), r.h.toDouble(), r.h.toDouble())
        if (on) {
            g.paint = GradientPaint(r.x, r.y, accentLight(255), r.right, r.bottom, accentDark(255))
        } else {
            g.paint = Color(14, 24, 42, 130)
        }
        g.fill(track)
        g.color = if (on) Color(255, 255, 255, 80) else Color(255, 255, 255, if (hovered) 96 else 56)
        g.stroke = BasicStroke(1f)
        g.draw(track)
        g.color = Color(10, 18, 34, 70)
        g.fill(Ellipse2D.Double(kx - 7.0, ky - 6.2, 14.0, 14.0))
        g.color = if (on) Color.WHITE else Color(236, 242, 250)
        g.fill(Ellipse2D.Double(kx - 7.0, ky - 7.0, 14.0, 14.0))
    }

    /** Draws the player's skin face (with hat layer) filling the logo tile. */
    private fun drawSkinHeadTile(g: Graphics2D, rect: RectF): Boolean {
        val skinImage = skin ?: return false
        if (skinImage.width < 64 || skinImage.height < 32) return false
        val inset = 1.5
        val shape = RoundRectangle2D.Double(
            rect.x + inset, rect.y + inset, rect.w - inset * 2.0, rect.h - inset * 2.0, 37.0, 37.0
        )
        val x1 = (rect.x + inset).roundToInt()
        val y1 = (rect.y + inset).roundToInt()
        val x2 = (rect.right - inset).roundToInt()
        val y2 = (rect.bottom - inset).roundToInt()
        val oldClip = g.clip
        val oldInterpolation = g.getRenderingHint(RenderingHints.KEY_INTERPOLATION)
        g.clip = shape
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR)
        try {
            g.drawImage(skinImage, x1, y1, x2, y2, 8, 8, 16, 16, null)
            // Hat / overlay layer sits right next to the face in 64x32+ skins.
            g.drawImage(skinImage, x1, y1, x2, y2, 40, 8, 48, 16, null)
        } finally {
            if (oldInterpolation != null) {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, oldInterpolation)
            }
        }
        g.clip = oldClip
        return true
    }

    private fun drawAvatar(g: Graphics2D, cx: Double, cy: Double, radius: Double) {
        val circle = Ellipse2D.Double(cx - radius, cy - radius, radius * 2.0, radius * 2.0)
        val oldClip = g.clip
        val oldPaint = g.paint
        val oldStroke = g.stroke
        g.clip = circle
        g.paint = GradientPaint(
            (cx - radius).toFloat(), (cy - radius).toFloat(), Color(96, 205, 246),
            (cx + radius).toFloat(), (cy + radius).toFloat(), Color(56, 116, 232)
        )
        g.fill(circle)
        val skinImage = skin
        if (skinImage != null && skinImage.width >= 64 && skinImage.height >= 32) {
            val x1 = (cx - radius).toInt()
            val y1 = (cy - radius).toInt()
            val x2 = (cx + radius).toInt()
            val y2 = (cy + radius).toInt()
            val oldInterpolation = g.getRenderingHint(RenderingHints.KEY_INTERPOLATION)
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR)
            try {
                g.drawImage(skinImage, x1, y1, x2, y2, 8, 8, 16, 16, null)
                g.drawImage(skinImage, x1, y1, x2, y2, 40, 8, 48, 16, null)
            } finally {
                if (oldInterpolation != null) {
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, oldInterpolation)
                }
            }
        } else {
            val letter = session.username.firstOrNull()?.uppercaseChar()?.toString() ?: "P"
            drawCentered(g, letter, cx, cy, 15f, Color.WHITE, bold = true)
        }
        g.paint = oldPaint
        g.clip = oldClip
        g.color = Color(255, 255, 255, 150)
        g.stroke = BasicStroke(1.4f)
        g.draw(circle)
        g.stroke = oldStroke
    }

    private fun drawIcon(g: Graphics2D, icon: SectionIcon, cx: Double, cy: Double, color: Color) {
        when (icon) {
            SectionIcon.COMBAT -> drawBolt(g, cx, cy, color)
            SectionIcon.VISUALS -> {
                g.color = color
                g.stroke = BasicStroke(1.6f)
                g.draw(Ellipse2D.Double(cx - 7.5, cy - 4.8, 15.0, 9.6))
                g.fill(Ellipse2D.Double(cx - 2.6, cy - 2.6, 5.2, 5.2))
            }
            SectionIcon.UTILITY -> {
                g.color = color
                g.stroke = BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g.drawLine((cx - 7).roundToInt(), (cy - 4).roundToInt(), (cx + 7).roundToInt(), (cy - 4).roundToInt())
                g.drawLine((cx - 7).roundToInt(), (cy + 4).roundToInt(), (cx + 7).roundToInt(), (cy + 4).roundToInt())
                g.fill(Ellipse2D.Double(cx - 4.5, cy - 6.6, 5.2, 5.2))
                g.fill(Ellipse2D.Double(cx + 2.4, cy + 1.4, 5.2, 5.2))
            }
            SectionIcon.NETWORK -> {
                g.color = color
                g.stroke = BasicStroke(1.5f)
                g.draw(Ellipse2D.Double(cx - 7.0, cy - 7.0, 14.0, 14.0))
                g.draw(Ellipse2D.Double(cx - 3.2, cy - 7.0, 6.4, 14.0))
                g.drawLine((cx - 7).roundToInt(), cy.roundToInt(), (cx + 7).roundToInt(), cy.roundToInt())
            }
            SectionIcon.DONUT -> {
                g.color = color
                g.stroke = BasicStroke(2.2f)
                g.draw(Ellipse2D.Double(cx - 7.0, cy - 7.0, 14.0, 14.0))
                g.fill(Ellipse2D.Double(cx - 4.0, cy - 4.0, 8.0, 8.0))
            }
            SectionIcon.OTHER -> {
                g.color = color
                g.stroke = BasicStroke(1.5f)
                g.draw(RoundRectangle2D.Double(cx - 6.8, cy - 6.8, 13.6, 13.6, 8.0, 8.0))
                g.fill(Ellipse2D.Double(cx - 4.2, cy - 4.2, 3.0, 3.0))
                g.fill(Ellipse2D.Double(cx + 1.2, cy - 4.2, 3.0, 3.0))
                g.fill(Ellipse2D.Double(cx - 4.2, cy + 1.2, 3.0, 3.0))
                g.fill(Ellipse2D.Double(cx + 1.2, cy + 1.2, 3.0, 3.0))
            }
            SectionIcon.SETTINGS -> drawGear(g, cx, cy, 0.82, color)
            SectionIcon.THEMES -> drawPalette(g, cx, cy, color)
            SectionIcon.CONFIGS -> {
                g.color = color
                g.stroke = BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                val folder = Path2D.Double()
                folder.moveTo(cx - 7.0, cy - 4.5)
                folder.lineTo(cx - 2.5, cy - 4.5)
                folder.lineTo(cx - 0.8, cy - 2.5)
                folder.lineTo(cx + 7.0, cy - 2.5)
                folder.lineTo(cx + 7.0, cy + 5.5)
                folder.lineTo(cx - 7.0, cy + 5.5)
                folder.closePath()
                g.draw(folder)
            }
            SectionIcon.FRIENDS -> {
                g.color = color
                g.stroke = BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g.draw(Ellipse2D.Double(cx - 6.5, cy - 6.8, 5.4, 5.4))
                g.draw(Arc2D.Double(cx - 8.6, cy + 0.4, 9.2, 9.0, 0.0, 180.0, Arc2D.OPEN))
                g.draw(Ellipse2D.Double(cx + 1.1, cy - 6.0, 4.8, 4.8))
                g.draw(Arc2D.Double(cx - 0.2, cy + 1.0, 8.2, 8.0, 0.0, 180.0, Arc2D.OPEN))
            }
            SectionIcon.HUD -> {
                g.color = color
                g.stroke = BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g.draw(RoundRectangle2D.Double(cx - 7.5, cy - 6.0, 15.0, 10.0, 4.0, 4.0))
                g.drawLine((cx - 3).roundToInt(), (cy + 7).roundToInt(), (cx + 3).roundToInt(), (cy + 7).roundToInt())
                g.drawLine(cx.roundToInt(), (cy + 4).roundToInt(), cx.roundToInt(), (cy + 7).roundToInt())
            }
        }
    }

    private fun drawBolt(g: Graphics2D, cx: Double, cy: Double, color: Color) {
        val p = Path2D.Double()
        p.moveTo(cx + 1.6, cy - 7.0)
        p.lineTo(cx - 4.2, cy + 0.8)
        p.lineTo(cx - 0.2, cy + 0.8)
        p.lineTo(cx - 1.8, cy + 7.0)
        p.lineTo(cx + 4.2, cy - 1.2)
        p.lineTo(cx + 0.2, cy - 1.2)
        p.closePath()
        g.color = color
        g.fill(p)
    }

    private fun drawCheck(g: Graphics2D, cx: Double, cy: Double, scale: Double, color: Color) {
        g.color = color
        g.stroke = BasicStroke((1.9 * scale).toFloat(), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        val p = Path2D.Double()
        p.moveTo(cx - 4.2 * scale, cy + 0.2 * scale)
        p.lineTo(cx - 1.3 * scale, cy + 3.1 * scale)
        p.lineTo(cx + 4.4 * scale, cy - 3.2 * scale)
        g.draw(p)
    }

    private fun drawSparkle(g: Graphics2D, cx: Double, cy: Double, size: Double, color: Color) {
        val p = Path2D.Double()
        val s = size
        p.moveTo(cx, cy - s)
        p.quadTo(cx + s * 0.22, cy - s * 0.22, cx + s, cy)
        p.quadTo(cx + s * 0.22, cy + s * 0.22, cx, cy + s)
        p.quadTo(cx - s * 0.22, cy + s * 0.22, cx - s, cy)
        p.quadTo(cx - s * 0.22, cy - s * 0.22, cx, cy - s)
        p.closePath()
        g.color = color
        g.fill(p)
    }

    private fun drawGear(g: Graphics2D, cx: Double, cy: Double, scale: Double, color: Color) {
        g.color = color
        g.stroke = BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        val outer = 6.0 * scale
        g.draw(Ellipse2D.Double(cx - outer, cy - outer, outer * 2.0, outer * 2.0))
        g.draw(Ellipse2D.Double(cx - 2.3, cy - 2.3, 4.6, 4.6))
        for (i in 0 until 8) {
            val angle = Math.PI * 2.0 * i / 8.0
            val dx = Math.cos(angle)
            val dy = Math.sin(angle)
            g.drawLine(
                (cx + dx * outer).roundToInt(), (cy + dy * outer).roundToInt(),
                (cx + dx * (outer + 1.8)).roundToInt(), (cy + dy * (outer + 1.8)).roundToInt()
            )
        }
    }

    private fun drawDots(g: Graphics2D, cx: Double, cy: Double, color: Color) {
        g.color = color
        g.fill(Ellipse2D.Double(cx - 6.2, cy - 1.6, 3.2, 3.2))
        g.fill(Ellipse2D.Double(cx - 1.6, cy - 1.6, 3.2, 3.2))
        g.fill(Ellipse2D.Double(cx + 3.0, cy - 1.6, 3.2, 3.2))
    }

    private fun drawSearchIcon(g: Graphics2D, cx: Double, cy: Double) {
        g.color = MUTED
        g.stroke = BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(Ellipse2D.Double(cx - 4.6, cy - 4.6, 8.2, 8.2))
        g.drawLine((cx + 2.4).roundToInt(), (cy + 2.4).roundToInt(), (cx + 5.4).roundToInt(), (cy + 5.4).roundToInt())
    }

    private fun drawClearIcon(g: Graphics2D, cx: Double, cy: Double) {
        g.color = MUTED
        g.stroke = BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.drawLine((cx - 4.0).roundToInt(), (cy - 4.0).roundToInt(), (cx + 4.0).roundToInt(), (cy + 4.0).roundToInt())
        g.drawLine((cx + 4.0).roundToInt(), (cy - 4.0).roundToInt(), (cx - 4.0).roundToInt(), (cy + 4.0).roundToInt())
    }

    private fun drawChevron(g: Graphics2D, cx: Double, cy: Double, color: Color) {
        g.color = color
        g.stroke = BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        val p = Path2D.Double()
        p.moveTo(cx - 3.8, cy - 1.8)
        p.lineTo(cx, cy + 2.0)
        p.lineTo(cx + 3.8, cy - 1.8)
        g.draw(p)
    }

    private fun drawPalette(g: Graphics2D, cx: Double, cy: Double, color: Color) {
        g.color = color
        g.stroke = BasicStroke(1.4f)
        g.draw(Ellipse2D.Double(cx - 6.0, cy - 6.0, 12.0, 12.0))
        g.fill(Ellipse2D.Double(cx - 3.6, cy - 3.2, 2.6, 2.6))
        g.fill(Ellipse2D.Double(cx + 0.6, cy - 3.2, 2.6, 2.6))
        g.fill(Ellipse2D.Double(cx - 1.6, cy + 0.6, 2.6, 2.6))
    }

    private fun fallbackKey(g: Graphics2D, cx: Double, cy: Double) {
        g.color = Color(96, 205, 246)
        g.stroke = BasicStroke(3.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(Ellipse2D.Double(cx - 13.0, cy - 16.0, 16.0, 16.0))
        g.drawLine((cx - 1.0).roundToInt(), (cy - 1.0).roundToInt(), (cx - 1.0).roundToInt(), (cy + 15.0).roundToInt())
        g.drawLine((cx - 1.0).roundToInt(), (cy + 8.0).roundToInt(), (cx - 9.0).roundToInt(), (cy + 8.0).roundToInt())
        g.drawLine((cx - 1.0).roundToInt(), (cy + 13.0).roundToInt(), (cx - 9.0).roundToInt(), (cy + 13.0).roundToInt())
    }

    // ------------------------------------------------------------------
    // Drawing helpers
    // ------------------------------------------------------------------

    private fun roundRect(
        g: Graphics2D, x: Number, y: Number, w: Number, h: Number, radius: Number,
        fill: Color?, stroke: Color? = null, strokeWidth: Float = 1f
    ) {
        val xd = x.toDouble()
        val yd = y.toDouble()
        val wd = w.toDouble()
        val hd = h.toDouble()
        if (wd <= 0.0 || hd <= 0.0) return
        val r = radius.toDouble() * 2.0
        val shape = RoundRectangle2D.Double(xd, yd, wd, hd, r, r)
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

    private fun setFont(g: Graphics2D, size: Float, bold: Boolean) {
        g.font = Font("Segoe UI", if (bold) Font.BOLD else Font.PLAIN, 12).deriveFont(size)
    }

    private fun textWidth(g: Graphics2D, value: String): Double =
        g.fontMetrics.getStringBounds(value, g).width

    private fun fitText(g: Graphics2D, value: String, maxWidth: Number?): String {
        val limit = maxWidth?.toDouble() ?: return value
        if (textWidth(g, value) <= limit) return value
        var candidate = value
        while (candidate.length > 1 && textWidth(g, "$candidate\u2026") > limit) {
            candidate = candidate.dropLast(1)
        }
        return "$candidate\u2026"
    }

    private fun drawText(
        g: Graphics2D, value: String, x: Number, baseline: Number, size: Float, color: Color,
        bold: Boolean = false, maxWidth: Number? = null
    ) {
        setFont(g, size, bold)
        g.color = color
        g.drawString(fitText(g, value, maxWidth), x.toFloat(), baseline.toFloat())
    }

    private fun drawRightText(
        g: Graphics2D, value: String, right: Number, baseline: Number, size: Float, color: Color,
        bold: Boolean = false
    ) {
        setFont(g, size, bold)
        g.color = color
        val width = textWidth(g, value)
        g.drawString(value, (right.toDouble() - width).toFloat(), baseline.toFloat())
    }

    private fun drawCentered(
        g: Graphics2D, value: String, centerX: Number, centerY: Number, size: Float, color: Color,
        bold: Boolean = false
    ) {
        setFont(g, size, bold)
        g.color = color
        val metrics = g.fontMetrics
        val width = metrics.getStringBounds(value, g).width
        val baseline = centerY.toDouble() + (metrics.ascent - metrics.descent) / 2.0
        g.drawString(value, (centerX.toDouble() - width / 2.0).toFloat(), baseline.toFloat())
    }

    companion object {
        private val logoImage: BufferedImage? by lazy { loadLogo() }

        /** Loads logo.png and trims its transparent padding so the key can be fitted cleanly. */
        private fun loadLogo(): BufferedImage? {
            return try {
                val source = UiRenderer::class.java.getResourceAsStream("/logo.png")
                    ?.use { ImageIO.read(it) } ?: return null
                val w = source.width
                val h = source.height
                val pixels = source.getRGB(0, 0, w, h, null, 0, w)
                var minX = w
                var minY = h
                var maxX = -1
                var maxY = -1
                for (y in 0 until h) {
                    val row = y * w
                    for (x in 0 until w) {
                        val alpha = (pixels[row + x] ushr 24) and 0xFF
                        if (alpha > 8) {
                            if (x < minX) minX = x
                            if (x > maxX) maxX = x
                            if (y < minY) minY = y
                            if (y > maxY) maxY = y
                        }
                    }
                }
                if (maxX < minX || maxY < minY) return source
                val sub = source.getSubimage(minX, minY, maxX - minX + 1, maxY - minY + 1)
                val cropped = BufferedImage(sub.width, sub.height, BufferedImage.TYPE_INT_ARGB)
                val cg = cropped.createGraphics()
                try {
                    cg.drawImage(sub, 0, 0, null)
                } finally {
                    cg.dispose()
                }
                cropped
            } catch (_: Throwable) {
                null
            }
        }

        private val TEXT = Color(246, 249, 254, 255)
        private val MUTED = Color(206, 216, 232, 236)
        private val DIM = Color(170, 184, 206, 224)
        private val FIELD_FILL = Color(16, 27, 46, 104)
        private val FIELD_BORDER = Color(255, 255, 255, 46)
        private val TRACK = Color(255, 255, 255, 58)
    }
}

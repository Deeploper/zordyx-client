package dev.zordyx.agent

import java.util.Locale
import kotlin.math.roundToInt

/** Axis-aligned rectangle in logical (980 x 620) overlay units. */
data class RectF(val x: Float, val y: Float, val w: Float, val h: Float) {
    val right: Float get() = x + w
    val bottom: Float get() = y + h
    fun contains(px: Float, py: Float): Boolean = px >= x && px <= right && py >= y && py <= bottom
}

data class SettingRow(val setting: Setting, val rect: RectF)

/**
 * Shared logical geometry. [UiRenderer] paints from these rectangles and
 * [InternalOverlay] hit-tests the exact same rectangles, so drawing and input
 * can never drift apart.
 *
 * Columns: sidebar (28..248), module list (260..560), detail panel (568..952).
 */
object UiLayout {
    const val WIDTH = 980f
    const val HEIGHT = 620f

    val shell = RectF(14f, 14f, 952f, 592f)
    val sidebar = RectF(28f, 28f, 220f, 564f)
    val middle = RectF(260f, 28f, 300f, 564f)
    val detail = RectF(568f, 28f, 384f, 564f)

    val logo = RectF(44f, 44f, 76f, 76f)
    val userCard = RectF(44f, 132f, 188f, 54f)

    private const val NAV_X = 44f
    private const val NAV_W = 188f
    private const val NAV_H = 26f
    private const val NAV_GAP = 2f
    private const val NAV_TOP = 208f
    const val GENERAL_NAV_TOP = 397f
    val detach = RectF(NAV_X, 544f, NAV_W, 36f)

    val search = RectF(394f, 44f, 148f, 32f)

    /** Hit area of the clear (x) icon shown inside the search field. */
    fun searchClearRect() = RectF(search.right - 34f, search.y + 2f, 30f, search.h - 4f)

    private const val MODULE_X = 276f
    private const val MODULE_W = 268f
    private const val MODULE_TOP = 104f
    private const val MODULE_H = 50f
    private const val MODULE_GAP = 8f
    private const val MODULE_VIEW_BOTTOM = 584f
    private const val MODULE_TRACK_TOP = 104f
    private const val MODULE_TRACK_HEIGHT = 480f
    private const val MODULE_SCROLLBAR_X = 548f
    private const val MODULE_SCROLLBAR_W = 4f

    val moduleViewport = RectF(268f, 96f, 284f, 488f)

    const val DETAIL_LEFT = 592f
    const val DETAIL_RIGHT = 928f
    private const val SETTINGS_TOP = 102f
    private const val ROW_GAP = 4f
    private const val DETAIL_VIEW_BOTTOM = 584f
    private const val DETAIL_SCROLLBAR_X = 940f
    private const val DETAIL_SCROLLBAR_W = 4f

    /** Visible area of the scrolling settings list in the detail panel. */
    val detailViewport = RectF(DETAIL_LEFT - 10f, 94f, DETAIL_RIGHT - DETAIL_LEFT + 20f, DETAIL_VIEW_BOTTOM - 94f)

    fun mainNavRect(index: Int) =
        RectF(NAV_X, NAV_TOP + index * (NAV_H + NAV_GAP), NAV_W, NAV_H)

    fun generalNavRect(index: Int) =
        RectF(NAV_X, GENERAL_NAV_TOP + index * (NAV_H + NAV_GAP), NAV_W, NAV_H)

    fun navRect(index: Int): RectF =
        if (index < ModuleCatalog.mainNav.size) mainNavRect(index)
        else generalNavRect(index - ModuleCatalog.mainNav.size)

    fun moduleRect(index: Int, scroll: Float = 0f) =
        RectF(MODULE_X, MODULE_TOP + index * (MODULE_H + MODULE_GAP) - scroll, MODULE_W, MODULE_H)

    fun moduleContentHeight(count: Int): Float =
        if (count <= 0) 0f else count * (MODULE_H + MODULE_GAP) - MODULE_GAP

    fun moduleMaxScroll(count: Int): Float =
        (moduleContentHeight(count) - (MODULE_VIEW_BOTTOM - MODULE_TOP)).coerceAtLeast(0f)

    /** Scrollbar thumb for the module list, or null when everything fits. */
    fun moduleScrollThumb(count: Int, scroll: Float): RectF? {
        val maxScroll = moduleMaxScroll(count)
        if (maxScroll <= 0f) return null
        val content = moduleContentHeight(count)
        val thumbHeight = (MODULE_TRACK_HEIGHT * MODULE_TRACK_HEIGHT / content)
            .coerceIn(30f, MODULE_TRACK_HEIGHT)
        val fraction = (scroll.coerceIn(0f, maxScroll) / maxScroll)
        val thumbY = MODULE_TRACK_TOP + fraction * (MODULE_TRACK_HEIGHT - thumbHeight)
        return RectF(MODULE_SCROLLBAR_X, thumbY, MODULE_SCROLLBAR_W, thumbHeight)
    }

    fun moduleScrollTrack(): RectF =
        RectF(MODULE_SCROLLBAR_X, MODULE_TRACK_TOP, MODULE_SCROLLBAR_W, MODULE_TRACK_HEIGHT)

    fun rowHeight(setting: Setting): Float = when (setting) {
        is Setting.Toggle -> 40f
        is Setting.Dropdown -> 46f
        is Setting.Keybind -> 46f
        is Setting.Action -> 46f
        is Setting.Slider -> 56f
        is Setting.Swatch -> 44f
    }

    /** Rows are shifted up by 2 units so the hover highlight has breathing room. */
    fun settingsRows(module: Module, scroll: Float = 0f): List<SettingRow> {
        var y = SETTINGS_TOP - scroll
        val rows = ArrayList<SettingRow>(module.settings.size)
        for (setting in module.settings) {
            val height = rowHeight(setting)
            rows += SettingRow(setting, RectF(DETAIL_LEFT - 8f, y - 2f, DETAIL_RIGHT - DETAIL_LEFT + 16f, height))
            y += height + ROW_GAP
        }
        return rows
    }

    /** Total height of the settings rows of [module]. */
    fun settingsContentHeight(module: Module): Float {
        var height = 0f
        for (setting in module.settings) height += rowHeight(setting) + ROW_GAP
        return (height - ROW_GAP).coerceAtLeast(0f)
    }

    fun detailMaxScroll(module: Module): Float =
        (SETTINGS_TOP + settingsContentHeight(module) - DETAIL_VIEW_BOTTOM).coerceAtLeast(0f)

    /** Scrollbar thumb for the settings list, or null when everything fits. */
    fun detailScrollThumb(module: Module, scroll: Float): RectF? {
        val maxScroll = detailMaxScroll(module)
        if (maxScroll <= 0f) return null
        val content = settingsContentHeight(module)
        val thumbHeight = (detailViewport.h * detailViewport.h / content).coerceIn(30f, detailViewport.h)
        val fraction = (scroll.coerceIn(0f, maxScroll) / maxScroll)
        val thumbY = detailViewport.y + fraction * (detailViewport.h - thumbHeight)
        return RectF(DETAIL_SCROLLBAR_X, thumbY, DETAIL_SCROLLBAR_W, thumbHeight)
    }

    fun detailScrollTrack(): RectF =
        RectF(DETAIL_SCROLLBAR_X, detailViewport.y, DETAIL_SCROLLBAR_W, detailViewport.h)

    fun toggleRect(row: SettingRow) = RectF(DETAIL_RIGHT - 38f, row.rect.y + 12f, 38f, 20f)

    fun dropdownRect(row: SettingRow) = RectF(DETAIL_RIGHT - 196f, row.rect.y + 11f, 196f, 28f)

    fun keybindRect(row: SettingRow) = dropdownRect(row)

    fun actionRect(row: SettingRow) = RectF(DETAIL_LEFT, row.rect.y + 8f, DETAIL_RIGHT - DETAIL_LEFT, 30f)

    /** Y coordinate directly below the settings rows of [module]. */
    fun settingsBottom(module: Module): Float {
        var y = SETTINGS_TOP
        for (setting in module.settings) y += rowHeight(setting) + ROW_GAP
        return y
    }

    fun friendListTop(module: Module): Float = settingsBottom(module) + 4f

    /** Row for a friend (or the friend-name input when it is the first row). */
    fun friendRow(index: Int, top: Float) =
        RectF(DETAIL_LEFT - 8f, top + index * FRIEND_ROW_STEP, DETAIL_RIGHT - DETAIL_LEFT + 16f, 30f)

    private const val FRIEND_ROW_STEP = 34f

    /** Small remove (x) button on the right of a friend row. */
    fun friendRemoveRect(row: RectF) = RectF(row.right - 38f, row.y + 3f, 26f, 24f)

    fun sliderTrack(row: SettingRow) = RectF(DETAIL_LEFT, row.rect.y + 38f, DETAIL_RIGHT - DETAIL_LEFT, 4f)

    fun sliderHit(row: SettingRow) =
        RectF(DETAIL_LEFT - 8f, row.rect.y + 22f, DETAIL_RIGHT - DETAIL_LEFT + 16f, 32f)

    fun swatchHit(row: SettingRow) = RectF(DETAIL_RIGHT - 66f, row.rect.y + 2f, 66f, 40f)

    fun sliderValueAt(row: SettingRow, setting: Setting.Slider, logicalX: Float): Float {
        val track = sliderTrack(row)
        val fraction = ((logicalX - track.x) / track.w).coerceIn(0f, 1f)
        val raw = setting.min + fraction * (setting.max - setting.min)
        val steps = ((raw - setting.min) / setting.step).roundToInt()
        return (setting.min + steps * setting.step).coerceIn(setting.min, setting.max)
    }

    fun sliderFraction(setting: Setting.Slider, value: Float): Float =
        if (setting.max <= setting.min) 0f
        else ((value - setting.min) / (setting.max - setting.min)).coerceIn(0f, 1f)

    fun formatSlider(setting: Setting.Slider, value: Float): String {
        val text = if (setting.decimals <= 0) value.roundToInt().toString()
        else String.format(Locale.US, "%.${setting.decimals}f", value)
        return text + setting.suffix
    }
}

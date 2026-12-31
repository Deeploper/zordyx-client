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
    private const val NAV_TOP = 222f
    private const val NAV_H = 40f
    private const val NAV_GAP = 4f
    val otherNav = RectF(NAV_X, 476f, NAV_W, NAV_H)
    val detach = RectF(NAV_X, 540f, NAV_W, 40f)

    val search = RectF(394f, 44f, 148f, 32f)

    private const val MODULE_X = 276f
    private const val MODULE_W = 268f
    private const val MODULE_TOP = 104f
    private const val MODULE_H = 50f
    private const val MODULE_GAP = 8f

    const val DETAIL_LEFT = 592f
    const val DETAIL_RIGHT = 928f
    private const val SETTINGS_TOP = 102f
    private const val ROW_GAP = 4f

    fun mainNavRect(index: Int) = RectF(NAV_X, NAV_TOP + index * (NAV_H + NAV_GAP), NAV_W, NAV_H)

    fun navRect(index: Int): RectF =
        if (index < ModuleCatalog.mainNav.size) mainNavRect(index)
        else RectF(otherNav.x, otherNav.y + (index - ModuleCatalog.mainNav.size) * (NAV_H + NAV_GAP), otherNav.w, otherNav.h)

    fun moduleRect(index: Int) =
        RectF(MODULE_X, MODULE_TOP + index * (MODULE_H + MODULE_GAP), MODULE_W, MODULE_H)

    fun rowHeight(setting: Setting): Float = when (setting) {
        is Setting.Toggle -> 40f
        is Setting.Dropdown -> 46f
        is Setting.Slider -> 56f
        is Setting.Swatch -> 44f
    }

    /** Rows are shifted up by 2 units so the hover highlight has breathing room. */
    fun settingsRows(module: Module): List<SettingRow> {
        var y = SETTINGS_TOP
        val rows = ArrayList<SettingRow>(module.settings.size)
        for (setting in module.settings) {
            val height = rowHeight(setting)
            rows += SettingRow(setting, RectF(DETAIL_LEFT - 8f, y - 2f, DETAIL_RIGHT - DETAIL_LEFT + 16f, height))
            y += height + ROW_GAP
        }
        return rows
    }

    fun toggleRect(row: SettingRow) = RectF(DETAIL_RIGHT - 38f, row.rect.y + 12f, 38f, 20f)

    fun dropdownRect(row: SettingRow) = RectF(DETAIL_RIGHT - 196f, row.rect.y + 11f, 196f, 28f)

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

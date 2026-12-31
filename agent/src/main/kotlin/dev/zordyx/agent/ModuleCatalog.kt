package dev.zordyx.agent

/** Icon drawn next to a sidebar navigation item. */
enum class SectionIcon { COMBAT, MOVEMENT, RENDER, PLAYER, UTIL, OTHER }

/** One configurable control in the right-hand module panel. */
sealed class Setting(val id: String, val label: String) {
    class Toggle(id: String, label: String, val defaultOn: Boolean) : Setting(id, label)
    class Slider(
        id: String,
        label: String,
        val min: Float,
        val max: Float,
        val step: Float,
        val default: Float,
        val suffix: String = "",
        val decimals: Int = 0
    ) : Setting(id, label)

    class Dropdown(id: String, label: String, val options: List<String>, val defaultIndex: Int = 0) :
        Setting(id, label)

    class Swatch(id: String, label: String) : Setting(id, label)
}

data class Module(val id: String, val name: String, val sectionId: String, val settings: List<Setting>)

data class Section(val id: String, val name: String, val icon: SectionIcon, val modules: List<Module>)

/** Sidebar entry. Main entries open a section; Other entries can open a module directly. */
data class NavItem(val label: String, val sectionId: String, val moduleId: String?, val icon: SectionIcon) {
    val key: String get() = "$sectionId:${moduleId ?: ""}"
}

/** All sections, modules and settings shown by the overlay UI. */
object ModuleCatalog {
    /** Swatch colours (RGB) cycled by clicking a colour setting. */
    val swatches: List<Int> = listOf(0x38BDF8, 0xA78BFA, 0x34D399, 0xFBBF24, 0xF87171, 0xF8FAFC)

    private fun toggle(id: String, label: String, defaultOn: Boolean = false) =
        Setting.Toggle(id, label, defaultOn)

    private fun slider(
        id: String, label: String, min: Float, max: Float, step: Float, default: Float,
        suffix: String = "", decimals: Int = 0
    ) = Setting.Slider(id, label, min, max, step, default, suffix, decimals)

    private fun dropdown(id: String, label: String, options: List<String>, defaultIndex: Int = 0) =
        Setting.Dropdown(id, label, options, defaultIndex)

    private fun swatch(id: String, label: String) = Setting.Swatch(id, label)

    val sections: List<Section> = listOf(
        Section(
            "combat", "Combat", SectionIcon.COMBAT, listOf(
                Module(
                    "aura", "Aura", "combat", listOf(
                        dropdown("aimMode", "Aim Mode", listOf("Matrix", "Focus", "Legit", "Silent")),
                        slider("attackRange", "Attack Range", 1f, 6f, 0.1f, 3.0f, " units", 1),
                        slider("searchRange", "Search Range", 0.5f, 6f, 0.1f, 1.5f, " units", 1),
                        dropdown("options", "Options", listOf("Don't Hit While Eating", "Default", "No Swing")),
                        dropdown("targetSettings", "Target Settings", listOf("Players, Mobs, Animals", "Players", "Players, Mobs")),
                        dropdown("moveFix", "Move Fix", listOf("Focus", "Legit", "Silent")),
                        dropdown("sprintReset", "Sprint Reset", listOf("Legit", "Packet", "None")),
                        toggle("onlyCrits", "Only Crits"),
                        toggle("smartCrits", "Smart Crits")
                    )
                ),
                Module(
                    "macetarget", "MaceTarget", "combat", listOf(
                        dropdown("mode", "Mode", listOf("Smart", "Legit", "Packet")),
                        slider("range", "Range", 1f, 6f, 0.1f, 3.5f, " units", 1),
                        toggle("onlyFall", "Only While Falling", true),
                        toggle("maceOnly", "Only Mace", true)
                    )
                ),
                Module(
                    "triggerbot", "TriggerBot", "combat", listOf(
                        dropdown("mode", "Mode", listOf("Legit", "Packet", "Blatant")),
                        slider("cps", "CPS", 1f, 20f, 1f, 8f, " cps"),
                        slider("range", "Range", 1f, 6f, 0.1f, 3.5f, " units", 1),
                        toggle("onlyCrits", "Only Crits"),
                        toggle("whileEating", "Pause While Eating", true)
                    )
                ),
                Module(
                    "bowspammer", "BowSpammer", "combat", listOf(
                        slider("delay", "Delay", 0f, 10f, 1f, 2f, " ticks"),
                        toggle("onlyCharge", "Only When Charged", true),
                        dropdown("mode", "Mode", listOf("Normal", "Fast"))
                    )
                ),
                Module(
                    "autototem", "AutoTotem", "combat", listOf(
                        dropdown("mode", "Mode", listOf("Smart", "Normal", "Legit")),
                        slider("delay", "Delay", 0f, 10f, 1f, 0f, " ticks"),
                        slider("health", "Health", 1f, 20f, 1f, 4f, " hp"),
                        toggle("offhand", "Prefer Offhand", true)
                    )
                ),
                Module(
                    "tapmouse", "TapMouse", "combat", listOf(
                        dropdown("mode", "Mode", listOf("W-Tap", "S-Tap", "Both")),
                        slider("delay", "Delay", 0f, 500f, 5f, 120f, " ms"),
                        toggle("onlySprinting", "Only While Sprinting", true)
                    )
                ),
                Module(
                    "autogapple", "AutoGapple", "combat", listOf(
                        slider("health", "Health", 1f, 20f, 1f, 14f, " hp"),
                        dropdown("mode", "Mode", listOf("Smart", "Instant")),
                        slider("count", "Gapples", 1f, 64f, 1f, 8f),
                        toggle("effects", "Skip If Has Effects", true)
                    )
                ),
                Module(
                    "hitsound", "HitSound", "combat", listOf(
                        slider("volume", "Volume", 0f, 100f, 1f, 60f, "%"),
                        slider("pitch", "Pitch", 50f, 200f, 5f, 100f, "%"),
                        dropdown("mode", "Mode", listOf("Crit", "Normal", "Both")),
                        toggle("onlyCrits", "Only Crits", true)
                    )
                )
            )
        ),
        Section(
            "movement", "Movement", SectionIcon.MOVEMENT, listOf(
                Module(
                    "sprint", "Sprint", "movement", listOf(
                        dropdown("mode", "Mode", listOf("Legit", "Packet")),
                        toggle("keepSprint", "Keep Sprint", true)
                    )
                ),
                Module(
                    "jumpreset", "JumpReset", "movement", listOf(
                        slider("chance", "Chance", 0f, 100f, 1f, 80f, "%"),
                        toggle("onGround", "Only On Ground", true),
                        dropdown("mode", "Mode", listOf("Legit", "Packet"))
                    )
                ),
                Module(
                    "wtap", "W-Tap", "movement", listOf(
                        slider("delay", "Delay", 0f, 500f, 5f, 120f, " ms"),
                        toggle("onlySprinting", "Only While Sprinting", true),
                        dropdown("mode", "Mode", listOf("Legit", "Packet"))
                    )
                ),
                Module(
                    "velocity", "Velocity", "movement", listOf(
                        slider("horizontal", "Horizontal", 0f, 100f, 1f, 0f, "%"),
                        slider("vertical", "Vertical", 0f, 100f, 1f, 0f, "%"),
                        dropdown("mode", "Mode", listOf("Legit", "Packet", "Reverse")),
                        toggle("onlyTarget", "Only When Hit", true)
                    )
                ),
                Module(
                    "scaffold", "Scaffold", "movement", listOf(
                        dropdown("mode", "Mode", listOf("Normal", "Telly", "Legit")),
                        toggle("rotate", "Rotate", true),
                        toggle("tower", "Tower", true),
                        slider("delay", "Delay", 0f, 10f, 1f, 2f, " ticks")
                    )
                )
            )
        ),
        Section(
            "render", "Render", SectionIcon.RENDER, listOf(
                Module(
                    "nametags", "NameTags", "render", listOf(
                        slider("scale", "Scale", 0.5f, 2.0f, 0.1f, 1.0f, "x", 1),
                        swatch("color", "Color"),
                        toggle("background", "Background", true),
                        toggle("health", "Show Health", true)
                    )
                ),
                Module(
                    "esp", "ESP", "render", listOf(
                        dropdown("mode", "Mode", listOf("2D Box", "3D Box", "Corner")),
                        swatch("color", "Color"),
                        toggle("friends", "Show Friends", true),
                        slider("range", "Range", 16f, 256f, 1f, 128f, " m")
                    )
                ),
                Module(
                    "tracers", "Tracers", "render", listOf(
                        dropdown("mode", "Mode", listOf("Line", "Arrow")),
                        swatch("color", "Color"),
                        toggle("friends", "Show Friends", true),
                        slider("range", "Range", 16f, 256f, 1f, 128f, " m")
                    )
                ),
                Module(
                    "hud", "HUD", "render", listOf(
                        dropdown("elements", "Elements", listOf("All", "Minimal", "Custom")),
                        toggle("watermark", "Watermark", true),
                        toggle("arrayList", "Array List", true),
                        swatch("color", "Accent Color")
                    )
                ),
                Module(
                    "fullbright", "Fullbright", "render", listOf(
                        dropdown("mode", "Mode", listOf("Gamma", "Night Vision")),
                        slider("level", "Level", 1f, 20f, 1f, 10f),
                        toggle("caveOnly", "Only In Caves")
                    )
                )
            )
        ),
        Section(
            "player", "Player", SectionIcon.PLAYER, listOf(
                Module(
                    "autotool", "AutoTool", "player", listOf(
                        dropdown("mode", "Mode", listOf("Smart", "Normal")),
                        toggle("switchBack", "Switch Back", true),
                        toggle("onlyMining", "Only While Mining", true)
                    )
                ),
                Module(
                    "cheststeal", "ChestSteal", "player", listOf(
                        slider("delay", "Delay", 0f, 10f, 1f, 2f, " ticks"),
                        toggle("smart", "Smart Filter", true),
                        toggle("autoClose", "Close When Full")
                    )
                ),
                Module(
                    "fastplace", "FastPlace", "player", listOf(
                        slider("delay", "Delay", 0f, 10f, 1f, 1f, " ticks"),
                        toggle("onlyBlocks", "Only Blocks")
                    )
                ),
                Module(
                    "autopearl", "AutoPearl", "player", listOf(
                        slider("range", "Range", 1f, 8f, 0.1f, 3.5f, " units", 1),
                        dropdown("mode", "Mode", listOf("Legit", "Packet")),
                        toggle("onlyFall", "Only While Falling", true)
                    )
                ),
                Module(
                    "antiafk", "AntiAFK", "player", listOf(
                        dropdown("mode", "Mode", listOf("Jump", "Walk", "Circle")),
                        slider("delay", "Delay", 1f, 10f, 1f, 3f, " s"),
                        toggle("rotate", "Rotate", true)
                    )
                )
            )
        ),
        Section(
            "util", "Util", SectionIcon.UTIL, listOf(
                Module(
                    "panic", "Panic", "util", listOf(
                        dropdown("mode", "Mode", listOf("Toggle Modules", "Close GUI")),
                        toggle("sound", "Play Sound", true)
                    )
                ),
                Module(
                    "freelook", "Freelook", "util", listOf(
                        dropdown("mode", "Mode", listOf("Hold", "Toggle")),
                        slider("sensitivity", "Sensitivity", 0.5f, 3.0f, 0.1f, 1.0f, "x", 1)
                    )
                ),
                Module(
                    "xray", "Xray", "util", listOf(
                        dropdown("mode", "Mode", listOf("Ores", "Caves", "Custom")),
                        slider("opacity", "Opacity", 0f, 100f, 1f, 60f, "%"),
                        toggle("lapis", "Show Lapis")
                    )
                ),
                Module(
                    "targetfilter", "Target Filter", "util", listOf(
                        toggle("players", "Players", true),
                        toggle("mobs", "Mobs"),
                        toggle("animals", "Animals"),
                        toggle("invisible", "Invisible")
                    )
                )
            )
        ),
        Section(
            "other", "Other", SectionIcon.OTHER, listOf(
                Module(
                    "autobuy", "AutoBuy", "other", listOf(
                        dropdown("shop", "Shop", listOf("DonutSMP", "Hypixel", "Custom")),
                        dropdown("mode", "Mode", listOf("Normal", "Fast")),
                        toggle("autoOpen", "Auto Open", true),
                        slider("delay", "Delay", 0f, 10f, 1f, 2f, " ticks")
                    )
                ),
                Module(
                    "configs", "Configs", "other", listOf(
                        dropdown("profile", "Profile", listOf("Default", "PvP", "Vanilla")),
                        toggle("saveOnClose", "Save On Close", true),
                        toggle("loadOnJoin", "Load On Join", true)
                    )
                ),
                Module(
                    "themes", "Themes", "other", listOf(
                        dropdown("theme", "Theme", listOf("Glass Blue", "Glass Dark", "Midnight")),
                        swatch("accent", "Accent Color"),
                        slider("opacity", "Glass Opacity", 50f, 100f, 1f, 90f, "%")
                    )
                )
            )
        )
    )

    /** Sidebar "Main" entries: one per section except Other. */
    val mainNav: List<NavItem> =
        sections.filter { it.id != "other" }.map { NavItem(it.name, it.id, null, it.icon) }

    /** Sidebar "Other" entries: direct AutoBuy shortcut, like the reference layout. */
    val otherNav: List<NavItem> = listOf(NavItem("AutoBuy", "other", "autobuy", SectionIcon.OTHER))

    val navCount: Int get() = mainNav.size + otherNav.size

    fun navItem(index: Int): NavItem? =
        if (index < mainNav.size) mainNav.getOrNull(index) else otherNav.getOrNull(index - mainNav.size)

    fun section(id: String): Section? = sections.firstOrNull { it.id == id }

    fun module(sectionId: String, moduleId: String): Module? =
        section(sectionId)?.modules?.firstOrNull { it.id == moduleId }
}

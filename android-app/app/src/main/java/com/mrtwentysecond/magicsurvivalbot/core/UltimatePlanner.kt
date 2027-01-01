package com.mrtwentysecond.magicsurvivalbot.core

import java.util.Locale

data class UltimateRecipe(
    val name: String,
    val subject: String,
    val className: String, // "*" means any class works (e.g. Jack O'Lantern)
    val combination: String,
    val primaryMagic: String,
    val primaryAttribute: String,
    val secondaryMagic: String,
    val secondaryAttribute: String,
    val combinationAliases: List<String> = emptyList(),
    val subjectAliases: List<String> = emptyList(),
    val classAliases: List<String> = emptyList()
) {
    fun requiredSkills(): List<String> {
        val raw = buildList {
            add(combination)
            addAll(combinationAliases)
            add(primaryMagic)
            add(primaryAttribute)
            add(secondaryMagic)
            add(secondaryAttribute)
        }
        val seen = HashSet<String>()
        return raw.map { it.trim() }.filter { it.isNotEmpty() && seen.add(it.lowercase(Locale.ROOT)) }
    }
}

data class UltimateDetection(
    val subject: String? = null,
    val className: String? = null,
    val targetUltimate: UltimateRecipe? = null,
    val availableUltimates: List<UltimateRecipe> = emptyList(),
    val statusMessage: String = ""
)

class UltimatePlanner(
    private val enabled: Boolean = true,
    private val configuredSubject: String = "auto",
    private val configuredClass: String = "auto",
    private val preferredUltimate: String = "",
    private val autoPrioritizeOvermindDem: Boolean = false
) {
    var activeDetection: UltimateDetection = UltimateDetection()
        private set

    private val subjectAliasMap: Map<String, String>
    private val classAliasMap: Map<String, String>

    init {
        val subjMap = LinkedHashMap<String, String>()
        val clsMap = LinkedHashMap<String, String>()
        for (r in BUILTIN_RECIPES) {
            subjMap[r.subject.lowercase(Locale.ROOT)] = r.subject
            r.subjectAliases.forEach { subjMap[it.lowercase(Locale.ROOT)] = r.subject }
            if (r.className != "*") {
                clsMap[r.className.lowercase(Locale.ROOT)] = r.className
                r.classAliases.forEach { clsMap[it.lowercase(Locale.ROOT)] = r.className }
            }
        }
        for (extra in EXTRA_KNOWN_NAMES) {
            subjMap.putIfAbsent(extra.lowercase(Locale.ROOT), extra)
            clsMap.putIfAbsent(extra.lowercase(Locale.ROOT), extra)
        }
        subjectAliasMap = subjMap
        classAliasMap = clsMap

        if (enabled) {
            val s = if (configuredSubject.equals("auto", true) || configuredSubject.isBlank()) null else normalizeSubject(configuredSubject)
            val c = if (configuredClass.equals("auto", true) || configuredClass.isBlank()) null else normalizeClass(configuredClass)
            if (s != null || c != null) {
                activeDetection = resolveUltimate(s, c)
            }
        }
    }

    fun normalizeSubject(raw: String): String? = matchName(raw, subjectAliasMap)

    fun normalizeClass(raw: String): String? = matchName(raw, classAliasMap)

    fun resolveUltimate(subject: String?, className: String?): UltimateDetection {
        val normS = subject?.let { normalizeSubject(it) }
        val normC = className?.let { normalizeClass(it) }
        if (normS == null && normC == null) {
            return UltimateDetection(statusMessage = "Character & Class belum terdeteksi")
        }

        val matches = BUILTIN_RECIPES.filter { r ->
            normS != null &&
                r.subject.equals(normS, ignoreCase = true) &&
                (r.className == "*" || (normC != null && r.className.equals(normC, ignoreCase = true)))
        }

        if (matches.isEmpty()) {
            val msg = when {
                normS != null && normC == null -> "Character: $normS (menunggu Class)"
                normC != null && normS == null -> "Class: $normC (menunggu Character)"
                else -> "Character '$normS' + Class '$normC' tidak punya pasangan Ultimate"
            }
            return UltimateDetection(
                subject = normS,
                className = normC,
                targetUltimate = null,
                availableUltimates = emptyList(),
                statusMessage = msg
            )
        }

        var chosen = matches.first()
        if (preferredUltimate.isNotBlank()) {
            val pref = preferredUltimate.lowercase(Locale.ROOT)
            val exact = matches.firstOrNull {
                it.name.lowercase(Locale.ROOT) == pref ||
                    it.combination.lowercase(Locale.ROOT) == pref ||
                    similarity(it.name.lowercase(Locale.ROOT), pref) >= 0.72f
            }
            if (exact != null) chosen = exact
        }

        val msg = "Ultimate: ${chosen.name} (${chosen.combination} = " +
            "${chosen.primaryMagic}[${chosen.primaryAttribute}] + " +
            "${chosen.secondaryMagic}[${chosen.secondaryAttribute}])"
        return UltimateDetection(
            subject = normS,
            className = normC,
            targetUltimate = chosen,
            availableUltimates = matches,
            statusMessage = msg
        )
    }

    fun extractSubjectAndClass(screenText: String): Pair<String?, String?> {
        if (screenText.isBlank()) return null to null

        var foundSubj: String? = null
        var foundClass: String? = null

        val subjRegex = Regex("(?:test\\s*subject|subject|character)\\s*[:\\-]?\\s*([A-Za-z'\\-\\s]{3,24})", RegexOption.IGNORE_CASE)
        subjRegex.find(screenText)?.let { m -> foundSubj = normalizeSubject(m.groupValues[1]) }

        val clsRegex = Regex("(?:class|school)\\s*[:\\-]?\\s*([A-Za-z'\\-\\s]{3,24})", RegexOption.IGNORE_CASE)
        clsRegex.find(screenText)?.let { m -> foundClass = normalizeClass(m.groupValues[1]) }

        if (foundSubj == null || foundClass == null) {
            val lower = screenText.lowercase(Locale.ROOT)
            val hits = ArrayList<Pair<Int, String>>()
            val sortedAliases = subjectAliasMap.keys.sortedByDescending { it.length }
            for (alias in sortedAliases) {
                val pattern = Regex("(?<![a-z0-9])${Regex.escape(alias)}(?![a-z0-9])")
                for (m in pattern.findAll(lower)) {
                    hits.add(m.range.first to subjectAliasMap.getValue(alias))
                }
            }
            hits.sortBy { it.first }
            val ordered = ArrayList<String>()
            var lastPos = -999
            for ((pos, canonical) in hits) {
                if (pos - lastPos >= 3) {
                    ordered.add(canonical)
                    lastPos = pos
                }
            }

            if (ordered.size >= 2) {
                if (foundSubj == null) foundSubj = ordered[0]
                if (foundClass == null) foundClass = ordered[1]
            } else if (ordered.size == 1) {
                val upper = screenText.uppercase(Locale.ROOT)
                when {
                    "SUBJECT" in upper || "CHARACTER" in upper -> foundSubj = foundSubj ?: ordered[0]
                    "CLASS" in upper -> foundClass = foundClass ?: ordered[0]
                    else -> {
                        foundSubj = foundSubj ?: ordered[0]
                        foundClass = foundClass ?: ordered[0]
                    }
                }
            }
        }
        return foundSubj to foundClass
    }

    fun updateFromScreenText(screenText: String): UltimateDetection? {
        if (!enabled) return null
        val (detS, detC) = extractSubjectAndClass(screenText)
        val useS = if (!configuredSubject.equals("auto", true) && configuredSubject.isNotBlank()) {
            activeDetection.subject
        } else {
            detS ?: activeDetection.subject
        }
        val useC = if (!configuredClass.equals("auto", true) && configuredClass.isNotBlank()) {
            activeDetection.className
        } else {
            detC ?: activeDetection.className
        }

        if (useS == activeDetection.subject && useC == activeDetection.className) return null
        val next = resolveUltimate(useS, useC)
        activeDetection = next
        return next
    }

    fun getDynamicPriorityBoost(): List<String> {
        val target = activeDetection.targetUltimate ?: return emptyList()
        if (!enabled) return emptyList()
        val boost = ArrayList(target.requiredSkills())
        if (autoPrioritizeOvermindDem) {
            for (item in OVERMIND_DEM_SKILLS) {
                if (boost.none { it.equals(item, ignoreCase = true) }) {
                    boost.add(item)
                }
            }
        }
        return boost
    }

    companion object {
        val OVERMIND_DEM_SKILLS = listOf(
            "Overmind", "Deus Ex Machina", "Magic Circle", "Great Magic Circle", "Intelligence"
        )

        val EXTRA_SUBJECT_NAMES = listOf(
            "Human", "Elf", "Spirit", "Demon",
            "Archmage", "Archaeologist", "Scholar", "Bishop", "Magician",
            "Black Mage", "Dark Mage", "Arcanist", "Enchanter", "Elementalist", "Lich"
        )

        val EXTRA_KNOWN_NAMES = listOf(
            "Archmage", "Archaeologist", "Scholar", "Bishop", "Magician",
            "Black Mage", "Dark Mage", "Arcanist", "Enchanter", "Elementalist", "Lich"
        )

        val ALL_SUBJECTS: List<String> by lazy {
            (listOf("auto") + BUILTIN_RECIPES.map { it.subject }.distinct() + EXTRA_SUBJECT_NAMES).distinct()
        }

        val ALL_CLASSES: List<String> by lazy {
            (listOf("auto") + BUILTIN_RECIPES.map { it.className }.filter { it != "*" }.distinct() + EXTRA_KNOWN_NAMES).distinct()
        }

        val BUILTIN_RECIPES: List<UltimateRecipe> = listOf(
            UltimateRecipe("Aura Blade", "Summoner", "Summoner", "Telekinetic Sword", "Spirit", "Magic Blade", "Electric Shock", "Chain Lightning", listOf("Telekinetic Swords")),
            UltimateRecipe("Valkyrie", "Summoner", "Summoner", "Mana Spear", "Spirit", "Magic Missile", "Flash Shock", "Wipeout", listOf("Spear of Magic")),
            UltimateRecipe("Stormbringer", "Shaman", "Shaman", "Empyrean Wrath", "Thunderstorm", "Orbital Bombing", "Meteor", "Meteor Shower", listOf("Fury of the Sky")),
            UltimateRecipe("Death Storm", "Shaman", "Shaman", "Lightning Bolts", "Thunderstorm", "Judgment", "Electric Shock", "Chain Lightning", listOf("Lightning Blast")),
            UltimateRecipe("Ground Zero", "Warlock", "Warlock", "War Climate", "Meteor", "Meteor Shower", "Blizzard", "Shooting Star"),
            UltimateRecipe("Giant Impact", "Warlock", "Warlock", "Great Impact", "Meteor", "Asteroid", "Fireball", "Big Explosion", listOf("Collision", "Great Collision")),
            UltimateRecipe("Nemesis", "Pyromancer", "Pyromancer", "Demon Equation", "Fireball", "Big Explosion", "Energy Bolt", "Flare", listOf("Daemon Equation")),
            UltimateRecipe("Berserk", "Battlemage", "Battlemage", "Frenzy", "Flash Shock", "Satan's Nails", "Magic Bolt", "Fire at Will", subjectAliases = listOf("Battle Mage"), classAliases = listOf("Battle Mage")),
            UltimateRecipe("Ascension", "Battlemage", "Battlemage", "Gate", "Flash Shock", "Ragnarok", "Spirit", "Magic Blade", subjectAliases = listOf("Battle Mage"), classAliases = listOf("Battle Mage")),
            UltimateRecipe("Darkness", "Druid", "Druid", "Vortex", "Cyclone", "Void", "Satellite", "Anti-Gravity"),
            UltimateRecipe("Omega", "Druid", "Druid", "Neutron Generation", "Cyclone", "Hurricane", "Satellite", "Nuclear Fusion"),
            UltimateRecipe("Quantum Laser", "Occultist", "Occultist", "Plasma Ray", "Arcane Ray", "Devastation Beam", "Satellite", "Nuclear Fusion", listOf("Plasma Beam"), listOf("Mystic"), listOf("Mystic")),
            UltimateRecipe("Buster Beam", "Occultist", "Occultist", "Energy Saturation", "Arcane Ray", "Laser", "Energy Bolt", "Spark", subjectAliases = listOf("Mystic"), classAliases = listOf("Mystic")),
            UltimateRecipe("Inquisitor", "Warlord", "Warlord", "Inferno", "Incineration", "Flamestrike", "Lava Zone", "Melt"),
            UltimateRecipe("Brimstone", "Warlord", "Warlord", "Hellfire", "Incineration", "Cerberus Flame", "Blizzard", "Blaze"),
            UltimateRecipe("Mega Tsunami", "Arbiter", "Arbiter", "Deluge", "Tsunami", "Siren's Song", "Cyclone", "Climate Change", listOf("Flood"), listOf("Elementalist"), listOf("Elementalist")),
            UltimateRecipe("Zero Nova", "Cryomancer", "Cryomancer", "Snowflake Blossom", "Frost Nova", "Absolute Zero", "Tsunami", "Pole", listOf("Blooming Snowflakes")),
            UltimateRecipe("Blitz", "Alchemist", "Alchemist", "Origin Explosion", "Energy Bolt", "Flare", "Fireball", "Constellation"),
            UltimateRecipe("Tempester", "Alchemist", "Alchemist", "Light Bolt Blast", "Energy Bolt", "Charged Particles", "Spirit", "Familiar", listOf("Crazed Spray", "Light Blast")),
            UltimateRecipe("Abaddon", "Astronomer", "Astronomer", "Hyperion", "Satellite", "Nuclear Fusion", "Meteor", "Asteroid"),
            UltimateRecipe("Core", "Astronomer", "Astronomer", "Magnetic Field", "Satellite", "Anti-Gravity", "Electric Zone", "EMP"),
            UltimateRecipe("Equilibrium", "Wizard", "Wizard", "Avatar", "Magic Bolt", "Doppelganger", "Spirit", "Magic Missile"),
            UltimateRecipe("Arc", "Sorcerer", "Sorcerer", "Heart of Lightning", "Electric Shock", "Chain Lightning", "Energy Bolt", "Charged Particles"),
            UltimateRecipe("Lockdown", "Electromancer", "Electromancer", "Meissner Effect", "Electric Zone", "EMP", "Electric Shock", "High Output"),
            UltimateRecipe("Terminator", "Electromancer", "Electromancer", "Destroyer", "Electric Zone", "Electricity Blast", "Shield", "Barrier"),
            UltimateRecipe("Hallucination", "Jack O'Lantern", "*", "Teleport", "Cloaking", "Soul Harvest", "Electric Shock", "Superconductivity", listOf("Teleportation"), listOf("Jack O Lantern", "Jack-O-Lantern")),
            UltimateRecipe("Cosmos", "Mage", "Mage", "Genesis", "Blizzard", "Sub-Zero", "Meteor", "Volcanic Eruption"),
            UltimateRecipe("Overload", "Witch", "Witch", "Age of the Sun", "Lava Zone", "Crater", "Meteor", "Volcanic Eruption")
        )

        fun matchName(raw: String, aliasMap: Map<String, String>, cutoff: Float = 0.72f): String? {
            val cleaned = raw.replace(Regex("[^A-Za-z0-9'\\s\\-]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .lowercase(Locale.ROOT)
            if (cleaned.isEmpty()) return null

            for (alias in aliasMap.keys.sortedByDescending { it.length }) {
                if (Regex("(?<![a-z0-9])${Regex.escape(alias)}(?![a-z0-9])").containsMatchIn(cleaned)) {
                    return aliasMap[alias]
                }
            }

            val words = cleaned.split(" ")
            val windows = ArrayList<String>().apply { add(cleaned) }
            for (size in 1..3) {
                for (start in 0..(words.size - size)) {
                    windows.add(words.subList(start, start + size).joinToString(" "))
                }
            }
            var best: String? = null
            var bestRatio = 0f
            for ((alias, canonical) in aliasMap) {
                for (w in windows) {
                    val sim = similarity(alias, w)
                    if (sim >= cutoff && sim > bestRatio) {
                        bestRatio = sim
                        best = canonical
                    }
                }
            }
            return best
        }

        fun similarity(a: String, b: String): Float {
            if (a == b) return 1f
            if (a.isEmpty() || b.isEmpty()) return 0f
            val maxLen = maxOf(a.length, b.length)
            val dist = levenshtein(a, b)
            return (1f - dist.toFloat() / maxLen.toFloat()).coerceIn(0f, 1f)
        }

        private fun levenshtein(a: String, b: String): Int {
            val prev = IntArray(b.length + 1) { it }
            val curr = IntArray(b.length + 1)
            for (i in 1..a.length) {
                curr[0] = i
                val ca = a[i - 1]
                for (j in 1..b.length) {
                    val cost = if (ca == b[j - 1]) 0 else 1
                    curr[j] = minOf(curr[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
                }
                System.arraycopy(curr, 0, prev, 0, prev.size)
            }
            return prev[b.length]
        }
    }
}

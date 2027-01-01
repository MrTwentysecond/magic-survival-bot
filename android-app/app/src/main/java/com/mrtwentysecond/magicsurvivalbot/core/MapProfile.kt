package com.mrtwentysecond.magicsurvivalbot.core

import kotlin.math.abs

enum class BiomeType(val shortTag: String) {
    GRASS_GREEN("HIJAU"),
    ASH_GREY("ABU"),
    CRIMSON_WAVE("MERAH"),
    SAND_OCHRE("PASIR"),
    ICE_BLUE("BIRU"),
    TOXIC_SWAMP("RAWA"),
    DARK_ABYSS("GELAP")
}

data class MapInfo(
    val key: String,
    val displayName: String,
    val shortTag: String,
    val aliases: List<String>,
    val isDynamicBiome: Boolean,
    val safetyMarginBoost: Float
)

object MapProfile {

    val ALL_MAPS: List<MapInfo> = listOf(
        MapInfo(
            key = "depths",
            displayName = "Depths",
            shortTag = "DEPTHS",
            aliases = listOf("DEPTHS", "DEEP ZONE", "THE DEPTHS", "DEPTH"),
            isDynamicBiome = true,
            safetyMarginBoost = 1.12f
        ),
        MapInfo(
            key = "terra_hard",
            displayName = "Terra (Hard)",
            shortTag = "TERRA+",
            aliases = listOf("TERRA HARD", "TERRA (HARD)", "TERRA(HARD)"),
            isDynamicBiome = true,
            safetyMarginBoost = 1.18f
        ),
        MapInfo(
            key = "terra",
            displayName = "Terra",
            shortTag = "TERRA",
            aliases = listOf("TERRA"),
            isDynamicBiome = true,
            safetyMarginBoost = 1.15f
        ),
        MapInfo(
            key = "artificial_ecosystem",
            displayName = "Artificial Ecosystem",
            shortTag = "ECO",
            aliases = listOf("ARTIFICIAL ECOSYSTEM", "ECOSYSTEM"),
            isDynamicBiome = true,
            safetyMarginBoost = 1.10f
        ),
        MapInfo(
            key = "city",
            displayName = "City",
            shortTag = "CITY",
            aliases = listOf("CITY"),
            isDynamicBiome = false,
            safetyMarginBoost = 1.05f
        ),
        MapInfo(
            key = "forest",
            displayName = "Forest",
            shortTag = "FOREST",
            aliases = listOf("FOREST"),
            isDynamicBiome = false,
            safetyMarginBoost = 1.0f
        ),
        MapInfo(
            key = "reservoir",
            displayName = "Reservoir",
            shortTag = "RESV",
            aliases = listOf("RESERVOIR"),
            isDynamicBiome = false,
            safetyMarginBoost = 1.02f
        ),
        MapInfo(
            key = "clean_room",
            displayName = "Clean Room",
            shortTag = "CLEAN",
            aliases = listOf("CLEAN ROOM"),
            isDynamicBiome = false,
            safetyMarginBoost = 1.05f
        ),
        MapInfo(
            key = "power_plant",
            displayName = "Power Plant",
            shortTag = "POWER",
            aliases = listOf("POWER PLANT"),
            isDynamicBiome = false,
            safetyMarginBoost = 1.05f
        ),
        MapInfo(
            key = "academy",
            displayName = "Academy",
            shortTag = "ACAD",
            aliases = listOf("ACADEMY"),
            isDynamicBiome = false,
            safetyMarginBoost = 1.0f
        ),
        MapInfo(
            key = "arboretum",
            displayName = "Arboretum",
            shortTag = "ARBOR",
            aliases = listOf("ARBORETUM"),
            isDynamicBiome = false,
            safetyMarginBoost = 1.0f
        ),
        MapInfo(
            key = "outskirts",
            displayName = "City Outskirts",
            shortTag = "OUTSK",
            aliases = listOf("CITY OUTSKIRTS", "OUTSKIRTS"),
            isDynamicBiome = false,
            safetyMarginBoost = 1.0f
        ),
        MapInfo(
            key = "sewage",
            displayName = "Sewage System",
            shortTag = "SEWAGE",
            aliases = listOf("SEWAGE SYSTEM", "SEWAGE"),
            isDynamicBiome = false,
            safetyMarginBoost = 1.0f
        ),
        MapInfo(
            key = "laboratory",
            displayName = "Laboratory",
            shortTag = "LAB",
            aliases = listOf("LABORATORY"),
            isDynamicBiome = false,
            safetyMarginBoost = 1.0f
        ),
        MapInfo(
            key = "array_zone",
            displayName = "Array Zone",
            shortTag = "ARRAY",
            aliases = listOf("ARRAY ZONE", "ARRAYS"),
            isDynamicBiome = false,
            safetyMarginBoost = 1.0f
        )
    )

    fun findByKey(key: String): MapInfo? {
        val norm = key.trim().lowercase()
        if (norm.isBlank() || norm == "auto" || norm == "other") return null
        return ALL_MAPS.firstOrNull { it.key == norm }
    }

    /**
     * Detect Magic Survival stage/map name from OCR screen text (Stage Select, Pause, or Menu).
     * Checks specific multi-word aliases (e.g., "TERRA HARD", "CITY OUTSKIRTS") before shorter ones.
     */
    fun detectMapFromText(rawText: String): MapInfo? {
        if (rawText.isBlank()) return null
        val up = rawText.uppercase().replace('\n', ' ').replace(Regex("\\s+"), " ")
        // Check Terra (Hard) before plain Terra; City Outskirts before City
        val ordered = listOf("terra_hard", "depths", "terra", "artificial_ecosystem", "outskirts")
        for (k in ordered) {
            val info = findByKey(k) ?: continue
            if (info.aliases.any { alias -> containsWord(up, alias) }) {
                return info
            }
        }
        for (info in ALL_MAPS) {
            if (info.key in ordered) continue
            if (info.aliases.any { alias -> containsWord(up, alias) }) {
                return info
            }
        }
        return null
    }

    private fun containsWord(haystack: String, needle: String): Boolean {
        val pattern = Regex("(^|[^A-Z0-9])${Regex.escape(needle)}($|[^A-Z0-9])")
        return pattern.containsMatchIn(haystack)
    }

    /**
     * Classify the live shifting floor biome of Depths / Terra / Artificial Ecosystem from median floor RGB.
     */
    fun classifyBiome(bgR: Float, bgG: Float, bgB: Float, bgLuma: Float): BiomeType {
        if (bgLuma < 44f) return BiomeType.DARK_ABYSS
        val rOverG = bgR - bgG
        val gOverR = bgG - bgR
        val gOverB = bgG - bgB
        val bOverR = bgB - bgR
        val maxDiff = maxOf(abs(bgR - bgG), abs(bgG - bgB), abs(bgR - bgB))

        return when {
            rOverG >= 18f && (bgR - bgB) >= 16f && bgLuma < 95f -> BiomeType.CRIMSON_WAVE
            bgR >= 110f && bgG >= 90f && (bgR - bgB) >= 24f && (bgG - bgB) >= 14f -> BiomeType.SAND_OCHRE
            gOverR >= 10f && gOverB >= 14f -> if (bgLuma < 72f) BiomeType.TOXIC_SWAMP else BiomeType.GRASS_GREEN
            bOverR >= 14f && (bgB - bgG) >= 6f -> BiomeType.ICE_BLUE
            maxDiff <= 18f -> BiomeType.ASH_GREY
            else -> BiomeType.ASH_GREY
        }
    }
}

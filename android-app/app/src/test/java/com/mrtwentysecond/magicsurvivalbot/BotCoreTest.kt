package com.mrtwentysecond.magicsurvivalbot

import com.mrtwentysecond.magicsurvivalbot.config.BotConfig
import com.mrtwentysecond.magicsurvivalbot.core.DetectedCluster
import com.mrtwentysecond.magicsurvivalbot.core.FrameAnalysis
import com.mrtwentysecond.magicsurvivalbot.core.GameState
import com.mrtwentysecond.magicsurvivalbot.core.HeroStatAdvisor
import com.mrtwentysecond.magicsurvivalbot.core.Navigator
import com.mrtwentysecond.magicsurvivalbot.core.UltimatePlanner
import com.mrtwentysecond.magicsurvivalbot.core.UpgradeSelector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class BotCoreTest {

    @Test
    fun ultimatePlannerHasAll28RecipesAndMatchesCorrectly() {
        assertEquals(28, UltimatePlanner.BUILTIN_RECIPES.size)

        val auto = UltimatePlanner(enabled = true, configuredSubject = "auto", configuredClass = "auto")
        val plan = auto.updateFromScreenText("TEST SUBJECT: Summoner | CLASS: Summoner")
        assertNotNull(plan)
        assertEquals("Aura Blade", plan!!.targetUltimate!!.name)
        assertEquals("Telekinetic Sword", plan.targetUltimate!!.combination)

        val valkyrie = UltimatePlanner(
            enabled = true,
            configuredSubject = "Summoner",
            configuredClass = "Summoner",
            preferredUltimate = "Valkyrie"
        )
        assertEquals("Valkyrie", valkyrie.activeDetection.targetUltimate!!.name)

        val jack = UltimatePlanner(
            enabled = true,
            configuredSubject = "Jack O'Lantern",
            configuredClass = "Wizard"
        )
        assertEquals("Hallucination", jack.activeDetection.targetUltimate!!.name)

        val mismatch = UltimatePlanner(
            enabled = true,
            configuredSubject = "Summoner",
            configuredClass = "Wizard"
        )
        assertNull(mismatch.activeDetection.targetUltimate)
    }

    @Test
    fun upgradeSelectorPrioritizesCdrThenCritThenDamageWhenHealthy() {
        val cfg = BotConfig(upgradeStrategy = "adaptive", prioritizeCdrCritDmg = true, adaptiveHeroStats = true)
        val planner = UltimatePlanner(enabled = false)
        val advisor = HeroStatAdvisor()
        advisor.updateLiveTelemetry(hpRatio = 0.95f, enemyCount = 6, bulletCount = 0)
        val selector = UpgradeSelector(cfg, planner, advisor)

        // Cooldown card should beat generic non-CDR/CRIT card
        val choiceCdr = selector.scoreCardTexts(
            listOf(
                "Explorer Pickup Range +25%",
                "Fast Casting Magic Cooldown -5%",
                "Vitality Max HP +20%"
            ),
            GameState.LEVEL_UP
        )
        assertEquals(1, choiceCdr.cardIndex)
        assertTrue(choiceCdr.reason.contains("CDR"))

        // CRIT Rate card should beat plain non-priority card
        val choiceCrit = selector.scoreCardTexts(
            listOf(
                "Explorer Pickup Range +25%",
                "Snipe Critical Rate +5%",
                "Arcane Effuse Size +10%"
            ),
            GameState.LEVEL_UP
        )
        assertEquals(1, choiceCrit.cardIndex)
        assertTrue(choiceCrit.reason.contains("CRIT"))
    }

    @Test
    fun heroStatAdvisorSwitchesToSurvivalWhenHpIsCritical() {
        val cfg = BotConfig(upgradeStrategy = "adaptive", prioritizeCdrCritDmg = true, adaptiveHeroStats = true)
        val planner = UltimatePlanner(enabled = false)
        val advisor = HeroStatAdvisor()
        // Simulate Hero taking damage down to 32% HP!
        advisor.updateLiveTelemetry(hpRatio = 0.85f, enemyCount = 18, bulletCount = 4)
        advisor.updateLiveTelemetry(hpRatio = 0.65f, enemyCount = 24, bulletCount = 5)
        advisor.updateLiveTelemetry(hpRatio = 0.45f, enemyCount = 28, bulletCount = 6)
        advisor.updateLiveTelemetry(hpRatio = 0.32f, enemyCount = 30, bulletCount = 6)

        val weights = advisor.evaluateNeeds("adaptive", prioritizeCdrCritDmg = true, adaptiveEnabled = true)
        assertTrue(weights.survivalWeight > weights.damageWeight)
        assertTrue(weights.safetyRadiusMultiplier >= 1.25f)

        val selector = UpgradeSelector(cfg, planner, advisor)
        val choice = selector.scoreCardTexts(
            listOf(
                "Explorer Pickup Range +25%",
                "Vitality Max HP +25% HP Recovery +30%",
                "Arcane Effuse Magic Size +10%"
            ),
            GameState.LEVEL_UP
        )
        assertEquals(1, choice.cardIndex)
        assertTrue(choice.reason.contains("SURV"))
    }

    @Test
    fun heroStatAdvisorParsesOcrStatsText() {
        val advisor = HeroStatAdvisor()
        advisor.updateFromStatsOcr(
            "HP 620 ATK 340 Magic Cooldown -32% Critical Rate 28% Damage Reduction 18% Movement Speed 118"
        )
        assertEquals(32f, advisor.stats.cooldownReductionPct!!, 0.1f)
        assertEquals(28f, advisor.stats.critRatePct!!, 0.1f)
        assertEquals(18f, advisor.stats.damageReductionPct!!, 0.1f)
        assertEquals(118f, advisor.stats.moveSpeed!!, 0.1f)
    }

    @Test
    fun navigatorDodgesBulletsWithPriorityAndSweepsOrbsWhenSafe() {
        val cfg = BotConfig(movementMode = "cv_only")
        val nav = Navigator(cfg)

        // Bullet approaching from the right while orb is also on the right -> MUST evade left!
        val bulletFrame = FrameAnalysis(
            state = GameState.PLAYING,
            width = 360,
            height = 800,
            playerX = 180f,
            playerY = 400f,
            bullets = listOf(DetectedCluster(235f, 400f, 55f, 3.2f, 12)),
            orbs = listOf(DetectedCluster(260f, 400f, 80f, 2.2f, 6))
        )
        val evade = nav.computeSteering(bulletFrame, elapsedSecOverride = 0f)
        assertTrue(evade.bulletDanger)
        assertTrue(evade.inDanger)
        assertTrue(cos(evade.angleRad) < -0.5f)

        // Clear of bullets & enemies -> actively sweeps toward orb cluster above!
        nav.reset()
        val orbFrame = FrameAnalysis(
            state = GameState.PLAYING,
            width = 360,
            height = 800,
            playerX = 180f,
            playerY = 400f,
            orbs = listOf(
                DetectedCluster(180f, 270f, 130f, 2.2f, 8),
                DetectedCluster(190f, 240f, 160f, 1.7f, 6)
            )
        )
        val sweep = nav.computeSteering(orbFrame, elapsedSecOverride = 0f)
        assertFalse(sweep.inDanger)
        assertTrue(sweep.sweepingOrbs)
        assertTrue(sin(sweep.angleRad) < -0.8f)
    }

    @Test
    fun mapProfileDetectsDepthsAndTerraAndClassifiesShiftingBiomes() {
        val depths = com.mrtwentysecond.magicsurvivalbot.core.MapProfile.detectMapFromText("SELECT AREA: DEPTHS | CLEAR TIME 25:00")
        assertNotNull(depths)
        assertEquals("depths", depths!!.key)
        assertTrue(depths.isDynamicBiome)
        assertTrue(depths.safetyMarginBoost >= 1.10f)

        val terra = com.mrtwentysecond.magicsurvivalbot.core.MapProfile.detectMapFromText("AREA TERRA - RECORD 37:30")
        assertNotNull(terra)
        assertEquals("terra", terra!!.key)
        assertTrue(terra.isDynamicBiome)

        val terraHard = com.mrtwentysecond.magicsurvivalbot.core.MapProfile.detectMapFromText("TERRA (HARD) MODE")
        assertNotNull(terraHard)
        assertEquals("terra_hard", terraHard!!.key)
        assertTrue(terraHard.safetyMarginBoost > terra.safetyMarginBoost)

        // Verify shifting biomes across Depths & Terra
        assertEquals(
            com.mrtwentysecond.magicsurvivalbot.core.BiomeType.GRASS_GREEN,
            com.mrtwentysecond.magicsurvivalbot.core.MapProfile.classifyBiome(107f, 124f, 82f, 114f)
        )
        assertEquals(
            com.mrtwentysecond.magicsurvivalbot.core.BiomeType.ASH_GREY,
            com.mrtwentysecond.magicsurvivalbot.core.MapProfile.classifyBiome(120f, 118f, 119f, 118.7f)
        )
        assertEquals(
            com.mrtwentysecond.magicsurvivalbot.core.BiomeType.CRIMSON_WAVE,
            com.mrtwentysecond.magicsurvivalbot.core.MapProfile.classifyBiome(80f, 43f, 48f, 56.4f)
        )
        assertEquals(
            com.mrtwentysecond.magicsurvivalbot.core.BiomeType.SAND_OCHRE,
            com.mrtwentysecond.magicsurvivalbot.core.MapProfile.classifyBiome(148f, 126f, 82f, 128f)
        )
        assertEquals(
            com.mrtwentysecond.magicsurvivalbot.core.BiomeType.DARK_ABYSS,
            com.mrtwentysecond.magicsurvivalbot.core.MapProfile.classifyBiome(28f, 30f, 32f, 30f)
        )
    }

    @Test
    fun botConfigMigratesOldV12JoystickYToFixedPadCenter() {
        val (migratedY, migratedR) = BotConfig.migrateJoystickDefaults(
            savedVersion = 1,
            rawAnchorY = 0.74f,
            rawRadiusRatio = 0.16f
        )
        assertEquals(0.835f, migratedY, 0.001f)
        assertEquals(0.145f, migratedR, 0.001f)

        // User-customized coordinates on v1.3+ must be preserved
        val (keptY, keptR) = BotConfig.migrateJoystickDefaults(
            savedVersion = BotConfig.CURRENT_CONFIG_VERSION,
            rawAnchorY = 0.74f,
            rawRadiusRatio = 0.16f
        )
        assertEquals(0.74f, keptY, 0.001f)
        assertEquals(0.16f, keptR, 0.001f)
    }
}

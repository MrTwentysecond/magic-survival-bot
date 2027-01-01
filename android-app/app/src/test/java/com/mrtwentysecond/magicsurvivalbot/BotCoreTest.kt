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

    @Test
    fun ocrBlockClassifierDetectsLevelUpWithoutBannerAndSeparatesSubjectClass() {
        // Level-Up screen EVEN WHEN top "LEVEL UP" banner is hidden behind floating pill!
        val levelUpBlocks = listOf(
            com.mrtwentysecond.magicsurvivalbot.core.OcrBlock("Explorer Lv.2", 0.22f, 0.25f, 0.80f, 0.30f),
            com.mrtwentysecond.magicsurvivalbot.core.OcrBlock("Pickup Range +25%", 0.22f, 0.31f, 0.80f, 0.36f),
            com.mrtwentysecond.magicsurvivalbot.core.OcrBlock("Fast Casting Lv.3", 0.22f, 0.44f, 0.80f, 0.49f),
            com.mrtwentysecond.magicsurvivalbot.core.OcrBlock("Magic Cooldown -5%", 0.22f, 0.50f, 0.80f, 0.55f),
            com.mrtwentysecond.magicsurvivalbot.core.OcrBlock("Vitality NEW", 0.22f, 0.63f, 0.80f, 0.68f),
            com.mrtwentysecond.magicsurvivalbot.core.OcrBlock("Retrieve Mana", 0.32f, 0.85f, 0.68f, 0.89f)
        )
        val (lvlState, _) = com.mrtwentysecond.magicsurvivalbot.core.VisionEngine.classifyFromOcrBlocks(levelUpBlocks)
        assertEquals(GameState.LEVEL_UP, lvlState)

        // Dynamic bounding-box selector must cluster into 3 cards and pick Fast Casting (#2) at y ~= 0.495!
        val selector = UpgradeSelector(BotConfig(), UltimatePlanner(enabled = false), HeroStatAdvisor())
        val choice = selector.chooseFromOcrBlocks(levelUpBlocks, GameState.LEVEL_UP)
        assertNotNull(choice)
        assertEquals(1, choice!!.cardIndex)
        assertTrue(choice.tapY in 0.45f..0.55f)
        assertTrue(choice.reason.contains("CDR"))

        // Subject & Class screens must NOT be misclassified as MAIN_MENU!
        val subjBlocks = listOf(
            com.mrtwentysecond.magicsurvivalbot.core.OcrBlock("TEST SUBJECT", 0.25f, 0.10f, 0.75f, 0.15f),
            com.mrtwentysecond.magicsurvivalbot.core.OcrBlock("Summoner", 0.30f, 0.42f, 0.70f, 0.47f),
            com.mrtwentysecond.magicsurvivalbot.core.OcrBlock("SELECT", 0.35f, 0.82f, 0.65f, 0.88f)
        )
        assertEquals(GameState.SUBJECT_SELECT, com.mrtwentysecond.magicsurvivalbot.core.VisionEngine.classifyFromOcrBlocks(subjBlocks).first)

        val classBlocks = listOf(
            com.mrtwentysecond.magicsurvivalbot.core.OcrBlock("CLASS", 0.35f, 0.10f, 0.65f, 0.15f),
            com.mrtwentysecond.magicsurvivalbot.core.OcrBlock("Archmage", 0.30f, 0.45f, 0.70f, 0.50f),
            com.mrtwentysecond.magicsurvivalbot.core.OcrBlock("START", 0.35f, 0.82f, 0.65f, 0.88f)
        )
        assertEquals(GameState.CLASS_SELECT, com.mrtwentysecond.magicsurvivalbot.core.VisionEngine.classifyFromOcrBlocks(classBlocks).first)
    }

    @Test
    fun navigatorPrioritizesChestsAndCommitsToOrbClusterWithoutSpinning() {
        val nav = Navigator(BotConfig(movementMode = "hybrid"))

        // Chest on the right MUST beat orbs on the left!
        val chestFrame = FrameAnalysis(
            state = GameState.PLAYING,
            width = 360,
            height = 800,
            playerX = 180f,
            playerY = 400f,
            chests = listOf(DetectedCluster(310f, 400f, 130f, 4.2f, 18, isChest = true)),
            orbs = listOf(
                DetectedCluster(80f, 400f, 100f, 1.3f, 5),
                DetectedCluster(90f, 380f, 92f, 1.3f, 5)
            )
        )
        val chestDecision = nav.computeSteering(chestFrame, elapsedSecOverride = 0f)
        assertTrue(chestDecision.huntingChest)
        assertTrue(cos(chestDecision.angleRad) > 0.8f)

        // Symmetric orbs on left AND right: old sum cancelled to 0; new sector locking MUST commit!
        nav.reset()
        val symmetricOrbs = FrameAnalysis(
            state = GameState.PLAYING,
            width = 360,
            height = 800,
            playerX = 180f,
            playerY = 400f,
            orbs = listOf(
                DetectedCluster(70f, 400f, 110f, 1.3f, 5),
                DetectedCluster(290f, 400f, 110f, 1.3f, 5),
                DetectedCluster(295f, 410f, 115f, 1.3f, 5)
            )
        )
        val orbDecision = nav.computeSteering(symmetricOrbs, elapsedSecOverride = 0f)
        assertTrue(orbDecision.sweepingOrbs)
        assertTrue(cos(orbDecision.angleRad) > 0.7f)
    }
}

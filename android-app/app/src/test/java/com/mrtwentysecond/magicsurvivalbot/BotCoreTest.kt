package com.mrtwentysecond.magicsurvivalbot

import com.mrtwentysecond.magicsurvivalbot.config.BotConfig
import com.mrtwentysecond.magicsurvivalbot.core.DetectedCluster
import com.mrtwentysecond.magicsurvivalbot.core.FrameAnalysis
import com.mrtwentysecond.magicsurvivalbot.core.GameState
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
    fun upgradeSelectorBoostsUltimateSkillsAndOverridesAvoidList() {
        val cfg = BotConfig()
        val jackPlanner = UltimatePlanner(
            enabled = true,
            configuredSubject = "Jack O'Lantern",
            configuredClass = "Shaman"
        )
        val selector = UpgradeSelector(cfg, jackPlanner)
        val choice = selector.scoreCardTexts(
            listOf("Electric Zone Lv.1", "Cloaking Lv.1", "Blizzard Lv.1"),
            GameState.LEVEL_UP
        )
        assertEquals(1, choice.cardIndex)
        assertTrue(choice.reason.contains("Hallucination"))
    }

    @Test
    fun navigatorEvadesCloseEnemiesAndSeeksOrbsWhenSafe() {
        val cfg = BotConfig(movementMode = "cv_only")
        val nav = Navigator(cfg)

        val dangerAnalysis = FrameAnalysis(
            state = GameState.PLAYING,
            width = 360,
            height = 800,
            playerX = 180f,
            playerY = 400f,
            enemies = listOf(DetectedCluster(235f, 400f, 55f, 3.0f, 20))
        )
        val evade = nav.computeSteering(dangerAnalysis, elapsedSecOverride = 0f)
        assertTrue(evade.inDanger)
        assertTrue(cos(evade.angleRad) < -0.8f)

        nav.reset()
        val orbAnalysis = FrameAnalysis(
            state = GameState.PLAYING,
            width = 360,
            height = 800,
            playerX = 180f,
            playerY = 400f,
            orbs = listOf(DetectedCluster(180f, 250f, 150f, 1.8f, 6))
        )
        val seek = nav.computeSteering(orbAnalysis, elapsedSecOverride = 0f)
        assertFalse(seek.inDanger)
        assertTrue(sin(seek.angleRad) < -0.8f)
    }
}

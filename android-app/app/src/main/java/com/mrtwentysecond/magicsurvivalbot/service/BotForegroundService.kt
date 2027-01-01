package com.mrtwentysecond.magicsurvivalbot.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.mrtwentysecond.magicsurvivalbot.MainActivity
import com.mrtwentysecond.magicsurvivalbot.R
import com.mrtwentysecond.magicsurvivalbot.config.BotConfig
import com.mrtwentysecond.magicsurvivalbot.config.NormRect
import com.mrtwentysecond.magicsurvivalbot.core.GameState
import com.mrtwentysecond.magicsurvivalbot.core.HeroStatAdvisor
import com.mrtwentysecond.magicsurvivalbot.core.Navigator
import com.mrtwentysecond.magicsurvivalbot.core.UltimatePlanner
import com.mrtwentysecond.magicsurvivalbot.core.UpgradeSelector
import com.mrtwentysecond.magicsurvivalbot.core.VisionEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.roundToInt

class BotForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var botLoopJob: Job? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private var overlay: OverlayController? = null
    private lateinit var config: BotConfig
    private lateinit var vision: VisionEngine
    private lateinit var navigator: Navigator
    private lateinit var planner: UltimatePlanner
    private lateinit var advisor: HeroStatAdvisor
    private lateinit var selector: UpgradeSelector

    private var screenW = 1080
    private var screenH = 2400
    private var capW = 360
    private var capH = 800

    @Volatile
    private var botRunning = false
    private var frameCount = 0
    private var freshFrameCount = 0
    private var lastFreshFrameMs = 0L
    private var upgradesPicked = 0
    private var lastValidBitmap: Bitmap? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopEverything()
                return START_NOT_STICKY
            }
            ACTION_RELOAD_CONFIG -> {
                reloadConfig()
                return START_STICKY
            }
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultCode != Activity.RESULT_OK || resultData == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundNotification()
        initComponents()
        startMediaProjection(resultCode, resultData)
        setupOverlay()

        isServiceRunning = true
        lastFreshFrameMs = System.currentTimeMillis()

        if (config.autoLaunchGame) {
            launchMagicSurvival()
            botRunning = true
            overlay?.updateStatus("AKTIF", ultimateTag(), true)
        } else {
            botRunning = false
            overlay?.updateStatus("SIAP", "Buka game lalu ketuk ▶", false)
        }

        startBotLoop()
        return START_STICKY
    }

    private fun startForegroundNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Magic Survival AutoBot",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
        }

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, BotForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("MS AutoBot v1.2 Aktif (100% Offline)")
            .setContentText("Ketuk ■ pada tombol melayang atau Hentikan untuk berhenti.")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "Hentikan", stopIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun initComponents() {
        config = BotConfig.load(this)
        BotAccessibilityService.targetGamePackage = config.targetPackage
        vision = VisionEngine(config)
        navigator = Navigator(config)
        advisor = HeroStatAdvisor()
        planner = UltimatePlanner(
            enabled = config.ultimateEnabled,
            configuredSubject = config.subject,
            configuredClass = config.className,
            preferredUltimate = config.preferredUltimate,
            autoPrioritizeOvermindDem = config.autoPrioritizeOvermindDem
        )
        selector = UpgradeSelector(config, planner, advisor)

        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        screenW = max(360, dm.widthPixels)
        screenH = max(640, dm.heightPixels)

        capW = config.analysisWidth.coerceIn(280, screenW)
        capH = max(480, (screenH.toFloat() * capW / screenW.toFloat()).roundToInt())
    }

    private fun reloadConfig() {
        if (!::vision.isInitialized) return
        config = BotConfig.load(this)
        BotAccessibilityService.targetGamePackage = config.targetPackage
        vision.updateConfig(config)
        navigator.updateConfig(config)
        planner = UltimatePlanner(
            enabled = config.ultimateEnabled,
            configuredSubject = config.subject,
            configuredClass = config.className,
            preferredUltimate = config.preferredUltimate,
            autoPrioritizeOvermindDem = config.autoPrioritizeOvermindDem
        )
        selector.update(config, planner, advisor)
        overlay?.updateStatus(if (botRunning) "AKTIF" else "JEDA", ultimateTag(), botRunning)
    }

    private fun startMediaProjection(resultCode: Int, resultData: Intent) {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = mpm.getMediaProjection(resultCode, resultData)
        mediaProjection = mp

        captureThread = HandlerThread("MSBotCapture").apply { start() }
        captureHandler = Handler(captureThread!!.looper)

        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopEverything()
            }
        }, captureHandler)

        val reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 3)
        imageReader = reader

        virtualDisplay = mp.createVirtualDisplay(
            "MSAutoBotDisplay",
            capW,
            capH,
            resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            captureHandler
        )
    }

    private fun setupOverlay() {
        overlay = OverlayController(
            context = this,
            onTogglePlay = {
                botRunning = !botRunning
                if (!botRunning) {
                    BotAccessibilityService.instance?.releaseJoystick()
                    overlay?.updateStatus("JEDA", "Ketuk ▶ untuk lanjut", false)
                } else {
                    navigator.reset()
                    lastFreshFrameMs = System.currentTimeMillis()
                    overlay?.updateStatus("AKTIF", ultimateTag(), true)
                }
            },
            onStop = {
                stopEverything()
            }
        ).also { it.show() }
    }

    private fun launchMagicSurvival() {
        try {
            val launchIntent = packageManager.getLaunchIntentForPackage(config.targetPackage)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(launchIntent)
            }
        } catch (_: Exception) {
        }
    }

    private fun ultimateTag(): String {
        val u = planner.activeDetection.targetUltimate
        return if (u != null) "Ult: ${u.name}" else "Strategi: ${config.upgradeStrategy}"
    }

    private fun captureLatestBitmap(): Pair<Bitmap?, Boolean> {
        val reader = imageReader ?: return null to false
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Exception) {
            null
        }

        if (image == null) {
            val cached = lastValidBitmap?.let {
                if (!it.isRecycled) it.copy(Bitmap.Config.ARGB_8888, false) else null
            }
            return cached to false
        }

        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * capW
            val rawBmp = Bitmap.createBitmap(
                capW + rowPadding / pixelStride,
                capH,
                Bitmap.Config.ARGB_8888
            )
            rawBmp.copyPixelsFromBuffer(buffer)
            val clean = if (rawBmp.width != capW) {
                val cropped = Bitmap.createBitmap(rawBmp, 0, 0, capW, capH)
                rawBmp.recycle()
                cropped
            } else {
                rawBmp
            }
            lastValidBitmap?.recycle()
            lastValidBitmap = clean.copy(Bitmap.Config.ARGB_8888, false)
            freshFrameCount++
            lastFreshFrameMs = System.currentTimeMillis()
            clean to true
        } catch (_: Exception) {
            null to false
        } finally {
            image.close()
        }
    }

    private fun startBotLoop() {
        botLoopJob?.cancel()
        botLoopJob = serviceScope.launch {
            while (isActive) {
                val startMs = System.currentTimeMillis()
                val acc = BotAccessibilityService.instance

                if (!botRunning || acc == null) {
                    acc?.releaseJoystick()
                    delay(180L)
                    continue
                }

                val fg = BotAccessibilityService.currentForegroundPackage
                if (config.pauseOutsideGame && fg.isNotBlank() && fg != config.targetPackage) {
                    acc.releaseJoystick()
                    overlay?.updateStatus("JEDA", "Di luar game", false)
                    delay(300L)
                    continue
                }

                val (bmp, isFresh) = captureLatestBitmap()
                val staleMs = System.currentTimeMillis() - lastFreshFrameMs
                if (bmp == null || (!isFresh && staleMs > 2800L)) {
                    bmp?.recycle()
                    acc.releaseJoystick()
                    if (staleMs > 2800L) {
                        overlay?.updateStatus("LAYAR BEKU", "Stop ■ lalu Aktifkan ulang (Seluruh Layar)", false)
                    }
                    delay(200L)
                    continue
                }

                try {
                    processFrame(bmp, acc)
                } catch (_: Exception) {
                    // Never let an unexpected frame error crash or freeze the bot loop
                } finally {
                    bmp.recycle()
                }

                val elapsed = System.currentTimeMillis() - startMs
                val waitMs = config.loopIntervalMs - elapsed
                if (waitMs > 0L) delay(waitMs)
            }
        }
    }

    private suspend fun processFrame(bmp: Bitmap, acc: BotAccessibilityService) {
        frameCount++

        var bannerText = ""
        var gameOverText = ""
        if (frameCount % 22 == 1) {
            bannerText = selector.readRegionText(bmp, NormRect(0.12f, 0.07f, 0.88f, 0.21f), timeoutMs = 550L)
            if (bannerText.isNotBlank()) {
                gameOverText = selector.readRegionText(bmp, NormRect(0.14f, 0.14f, 0.86f, 0.36f), timeoutMs = 550L)
            }
        }

        val analysis = vision.analyze(bmp, bannerText, gameOverText)

        when (analysis.state) {
            GameState.PLAYING -> {
                advisor.updateLiveTelemetry(
                    hpRatio = analysis.heroHpRatio,
                    enemyCount = analysis.enemies.size,
                    bulletCount = analysis.bullets.size
                )
                val tactical = advisor.evaluateNeeds(
                    strategy = config.upgradeStrategy,
                    prioritizeCdrCritDmg = config.prioritizeCdrCritDmg,
                    adaptiveEnabled = config.adaptiveHeroStats
                )
                val lowHp = advisor.stats.hpRatio < 0.52f
                val decision = navigator.computeSteering(
                    analysis = analysis,
                    safetyRadiusMultiplier = tactical.safetyRadiusMultiplier,
                    lowHpMode = lowHp
                )
                acc.steerJoystick(
                    angleRad = decision.angleRad,
                    config = config,
                    screenW = screenW,
                    screenH = screenH
                )
                if (frameCount % 4 == 0) {
                    val hpPct = (advisor.stats.hpRatio * 100f).roundToInt()
                    val title = when {
                        decision.bulletDanger -> "ELAK PELURU!"
                        decision.inDanger -> "HINDAR!"
                        decision.sweepingOrbs -> "AMBIL ORB"
                        else -> "AKTIF"
                    }
                    val sub = "HP:${hpPct}% E:${analysis.enemies.size} B:${analysis.bullets.size} O:${analysis.orbs.size} ${acc.gestureStatusTag()}"
                    overlay?.updateStatus(title, sub, true)
                }
            }

            GameState.PAUSE_STATS -> {
                // Read Hero stats from Pause / Status screen so HeroStatAdvisor adapts!
                acc.releaseJoystick()
                val fullStatsText = selector.readRegionText(bmp, NormRect(0.05f, 0.12f, 0.95f, 0.82f), timeoutMs = 950L)
                advisor.updateFromStatsOcr(fullStatsText)
                if (config.ultimateEnabled && config.autoDetectUltimateFromScreen) {
                    planner.updateFromScreenText(fullStatsText)
                }
                val t = advisor.evaluateNeeds(config.upgradeStrategy, config.prioritizeCdrCritDmg, config.adaptiveHeroStats)
                overlay?.updateStatus("STATS DIBACA", "Fokus: ${t.reasonTag}", false)
                delay(650L)
            }

            GameState.LEVEL_UP, GameState.CHEST_OR_ARTIFACT -> {
                acc.releaseJoystick()
                if (config.autoPickUpgrade) {
                    var targetBmp = bmp
                    var extraBmp: Bitmap? = null

                    if (
                        analysis.state == GameState.LEVEL_UP &&
                        config.preferMagicCombination &&
                        config.autoTriggerCombinationButton &&
                        analysis.combinationReady
                    ) {
                        overlay?.updateStatus("KOMBO!", "Membuka Magic Combination", true)
                        acc.tapNorm(config.magicCombinationButtonX, config.magicCombinationButtonY, screenW, screenH)
                        delay(520L)
                        extraBmp = captureLatestBitmap().first
                        if (extraBmp != null) targetBmp = extraBmp
                    }

                    try {
                        val choice = selector.chooseUpgrade(targetBmp, analysis.state)
                        overlay?.updateStatus("PILIH #${choice.cardIndex + 1}", choice.reason, true)
                        acc.tapNorm(choice.tapX, choice.tapY, screenW, screenH)
                        upgradesPicked++

                        if (analysis.state == GameState.CHEST_OR_ARTIFACT) {
                            delay(380L)
                            acc.tapNorm(config.chestConfirmButtonX, config.chestConfirmButtonY, screenW, screenH)
                        }
                        delay(580L)
                    } finally {
                        extraBmp?.recycle()
                    }
                }
            }

            GameState.ULTIMATE_UNLOCK -> {
                acc.releaseJoystick()
                val name = planner.activeDetection.targetUltimate?.name ?: "Ultimate"
                overlay?.updateStatus("ULTIMATE!", "Aktivasi $name", true)
                acc.tapNorm(config.ultimateConfirmButtonX, config.ultimateConfirmButtonY, screenW, screenH)
                delay(750L)
            }

            GameState.GAME_OVER -> {
                acc.releaseJoystick()
                if (config.autoRestart) {
                    overlay?.updateStatus("RESTART", "Game Over -> Mulai ulang", true)
                    acc.tapNorm(config.gameOverConfirmButtonX, config.gameOverConfirmButtonY, screenW, screenH)
                    delay(850L)
                }
            }

            GameState.MAIN_MENU -> {
                acc.releaseJoystick()
                if (config.ultimateEnabled && config.autoDetectUltimateFromScreen) {
                    val menuText = selector.readRegionText(bmp, NormRect(0.06f, 0.10f, 0.94f, 0.78f), timeoutMs = 800L)
                    if (menuText.isNotBlank()) {
                        planner.updateFromScreenText(menuText)
                    }
                }
                if (config.autoRestart) {
                    overlay?.updateStatus("MENU", ultimateTag(), true)
                    acc.tapNorm(config.mainMenuStartButtonX, config.mainMenuStartButtonY, screenW, screenH)
                    delay(850L)
                }
            }
        }
    }

    private fun stopEverything() {
        botRunning = false
        isServiceRunning = false
        botLoopJob?.cancel()
        BotAccessibilityService.instance?.releaseJoystick()
        overlay?.hide()
        lastValidBitmap?.recycle()
        lastValidBitmap = null
        try {
            virtualDisplay?.release()
        } catch (_: Exception) {
        }
        try {
            imageReader?.close()
        } catch (_: Exception) {
        }
        try {
            mediaProjection?.stop()
        } catch (_: Exception) {
        }
        captureThread?.quitSafely()
        if (::selector.isInitialized) selector.close()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        isServiceRunning = false
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.mrtwentysecond.magicsurvivalbot.START"
        const val ACTION_STOP = "com.mrtwentysecond.magicsurvivalbot.STOP"
        const val ACTION_RELOAD_CONFIG = "com.mrtwentysecond.magicsurvivalbot.RELOAD"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        private const val CHANNEL_ID = "ms_autobot_channel"
        private const val NOTIF_ID = 1042

        @Volatile
        var isServiceRunning: Boolean = false
    }
}

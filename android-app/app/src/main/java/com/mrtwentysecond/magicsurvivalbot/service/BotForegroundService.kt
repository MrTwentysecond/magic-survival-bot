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
import com.mrtwentysecond.magicsurvivalbot.core.MapInfo
import com.mrtwentysecond.magicsurvivalbot.core.MapProfile
import com.mrtwentysecond.magicsurvivalbot.core.Navigator
import com.mrtwentysecond.magicsurvivalbot.core.OcrBlock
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
    private var activeMap: MapInfo? = null
    private var mapSwipeCount = 0
    private var lastMapActionMs = 0L
    private var staticFrameStreak = 0
    private var lastOcrMs = 0L
    private var subjectClassScrolls = 0
    private var lastMenuActionMs = 0L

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
        BotAccessibilityService.instance?.resetTelemetry()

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
            .setContentTitle("MS AutoBot v1.4 Aktif (100% Offline)")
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
        activeMap = MapProfile.findByKey(config.targetMap)
        mapSwipeCount = 0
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
        val explicitMap = MapProfile.findByKey(config.targetMap)
        if (explicitMap != null) {
            activeMap = explicitMap
        }
        mapSwipeCount = 0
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
                    mapSwipeCount = 0
                    BotAccessibilityService.instance?.resetTelemetry()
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
        val nowMs = System.currentTimeMillis()
        val overlayBounds = overlay?.getBoundsNorm(screenW, screenH)

        // 1. Fast static-frame detector (< 0.5ms): triggers instant OCR (~180ms) whenever
        //    Level-Up, Treasure Chest, Artifact, Subject, Class, or Map menu pauses the game!
        val isStatic = vision.isFrameVisuallyStatic(bmp, overlayBounds)
        if (isStatic) {
            staticFrameStreak++
        } else {
            staticFrameStreak = 0
        }

        val shouldRunOcr = (staticFrameStreak >= 2 && (nowMs - lastOcrMs) >= 340L) ||
            (frameCount % 12 == 1 && (nowMs - lastOcrMs) >= 900L)

        val ocrBlocks: List<OcrBlock> = if (shouldRunOcr) {
            lastOcrMs = nowMs
            selector.readOcrBlocks(
                bitmap = bmp,
                rect = NormRect(0.02f, 0.06f, 0.98f, 0.94f),
                overlayBounds = overlayBounds,
                timeoutMs = 700L
            )
        } else {
            emptyList()
        }

        val analysis = vision.analyze(bmp, ocrBlocks, overlayBounds, isStaticOverride = isStatic)
        if (analysis.detectedMap != null) {
            activeMap = analysis.detectedMap
        }

        when (analysis.state) {
            GameState.PLAYING -> {
                subjectClassScrolls = 0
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
                val mapBoost = activeMap?.safetyMarginBoost ?: 1.0f
                val decision = navigator.computeSteering(
                    analysis = analysis,
                    safetyRadiusMultiplier = tactical.safetyRadiusMultiplier * mapBoost,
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
                        decision.huntingChest -> "BURU CHEST!"
                        decision.inDanger -> "HINDAR!"
                        decision.sweepingOrbs -> "AMBIL ORB"
                        else -> "JELAJAH"
                    }
                    val mapBiomeTag = if (activeMap != null) {
                        "${activeMap!!.shortTag}:${analysis.activeBiome.shortTag}"
                    } else {
                        analysis.activeBiome.shortTag
                    }
                    val chestPart = if (analysis.chests.isNotEmpty()) " C:${analysis.chests.size}" else ""
                    val sub = "HP:${hpPct}% E:${analysis.enemies.size} B:${analysis.bullets.size} O:${analysis.orbs.size}$chestPart $mapBiomeTag ${acc.gestureStatusTag()}"
                    overlay?.updateStatus(title, sub, true)
                }
            }

            GameState.PAUSE_STATS -> {
                acc.releaseJoystick()
                val fullText = if (ocrBlocks.isNotEmpty()) {
                    ocrBlocks.joinToString(" ") { it.text }
                } else {
                    selector.readRegionText(bmp, NormRect(0.05f, 0.10f, 0.95f, 0.82f), timeoutMs = 900L)
                }
                advisor.updateFromStatsOcr(fullText)
                MapProfile.detectMapFromText(fullText)?.let { activeMap = it }
                if (config.ultimateEnabled && config.autoDetectUltimateFromScreen) {
                    planner.updateFromScreenText(fullText)
                }
                val t = advisor.evaluateNeeds(config.upgradeStrategy, config.prioritizeCdrCritDmg, config.adaptiveHeroStats)
                val mapNote = activeMap?.shortTag?.let { " | $it" } ?: ""
                overlay?.updateStatus("STATS DIBACA", "Fokus: ${t.reasonTag}$mapNote", false)
                delay(550L)
            }

            GameState.SUBJECT_SELECT -> {
                acc.releaseJoystick()
                val blocks = if (ocrBlocks.isNotEmpty()) ocrBlocks else selector.readOcrBlocks(bmp, overlayBounds = overlayBounds)
                val allText = blocks.joinToString(" ") { it.text }
                if (config.ultimateEnabled && config.autoDetectUltimateFromScreen && allText.isNotBlank()) {
                    planner.updateFromScreenText(allText)
                }
                val wantSubject = config.subject.trim()
                if (wantSubject.equals("auto", true) || wantSubject.isBlank() || !config.autoSelectSubjectClass) {
                    // Auto mode: NEVER hijack or spam-tap while user picks their Test Subject!
                    val detS = planner.activeDetection.subject ?: "Auto"
                    overlay?.updateStatus("TEST SUBJECT", "Mode Auto ($detS) — silakan pilih di game", true)
                    delay(500L)
                } else {
                    val matchBlock = selector.findNamedItemBlock(blocks, wantSubject)
                    if (matchBlock != null && (nowMs - lastMenuActionMs) > 950L) {
                        lastMenuActionMs = nowMs
                        subjectClassScrolls = 0
                        overlay?.updateStatus("PILIH SUBJECT", "Ketuk: $wantSubject", true)
                        acc.tapNorm(matchBlock.centerX, matchBlock.centerY, screenW, screenH)
                        delay(380L)
                        val confirmBtn = selector.findButtonBlock(blocks, listOf("SELECT", "EQUIP", "CONFIRM", "NEXT", "START"), minY = 0.72f)
                        if (confirmBtn != null) {
                            acc.tapNorm(confirmBtn.centerX, confirmBtn.centerY, screenW, screenH)
                        }
                        delay(500L)
                    } else if ((nowMs - lastMenuActionMs) > 1100L && subjectClassScrolls < 6) {
                        lastMenuActionMs = nowMs
                        subjectClassScrolls++
                        overlay?.updateStatus("CARI SUBJECT", "Mencari $wantSubject ($subjectClassScrolls/6)", true)
                        acc.swipeNorm(0.50f, 0.72f, 0.50f, 0.34f, screenW, screenH, 260L)
                        delay(650L)
                    } else {
                        overlay?.updateStatus("TEST SUBJECT", "Target: $wantSubject", true)
                        delay(500L)
                    }
                }
            }

            GameState.CLASS_SELECT -> {
                acc.releaseJoystick()
                val blocks = if (ocrBlocks.isNotEmpty()) ocrBlocks else selector.readOcrBlocks(bmp, overlayBounds = overlayBounds)
                val allText = blocks.joinToString(" ") { it.text }
                if (config.ultimateEnabled && config.autoDetectUltimateFromScreen && allText.isNotBlank()) {
                    planner.updateFromScreenText(allText)
                }
                val wantClass = config.className.trim()
                if (wantClass.equals("auto", true) || wantClass.isBlank() || !config.autoSelectSubjectClass) {
                    // Auto mode: NEVER hijack or spam-tap while user picks their Class!
                    val detC = planner.activeDetection.className ?: "Auto"
                    overlay?.updateStatus("PILIH CLASS", "Mode Auto ($detC) — silakan pilih di game", true)
                    delay(500L)
                } else {
                    val matchBlock = selector.findNamedItemBlock(blocks, wantClass)
                    if (matchBlock != null && (nowMs - lastMenuActionMs) > 950L) {
                        lastMenuActionMs = nowMs
                        subjectClassScrolls = 0
                        overlay?.updateStatus("PILIH CLASS", "Ketuk: $wantClass", true)
                        acc.tapNorm(matchBlock.centerX, matchBlock.centerY, screenW, screenH)
                        delay(380L)
                        val confirmBtn = selector.findButtonBlock(blocks, listOf("SELECT", "EQUIP", "CONFIRM", "NEXT", "START"), minY = 0.72f)
                        if (confirmBtn != null) {
                            acc.tapNorm(confirmBtn.centerX, confirmBtn.centerY, screenW, screenH)
                        }
                        delay(500L)
                    } else if ((nowMs - lastMenuActionMs) > 1100L && subjectClassScrolls < 6) {
                        lastMenuActionMs = nowMs
                        subjectClassScrolls++
                        overlay?.updateStatus("CARI CLASS", "Mencari $wantClass ($subjectClassScrolls/6)", true)
                        acc.swipeNorm(0.50f, 0.72f, 0.50f, 0.34f, screenW, screenH, 260L)
                        delay(650L)
                    } else {
                        overlay?.updateStatus("PILIH CLASS", "Target: $wantClass", true)
                        delay(500L)
                    }
                }
            }

            GameState.MAP_SELECT -> {
                acc.releaseJoystick()
                val blocks = if (ocrBlocks.isNotEmpty()) ocrBlocks else selector.readOcrBlocks(bmp, overlayBounds = overlayBounds)
                val mapScreenText = blocks.joinToString(" ") { it.text }
                val visibleMap = MapProfile.detectMapFromText(mapScreenText) ?: analysis.detectedMap
                if (visibleMap != null) {
                    activeMap = visibleMap
                }

                val desiredMap = MapProfile.findByKey(config.targetMap)
                val startBtn = selector.findButtonBlock(blocks, listOf("START", "ENTER", "PLAY"), minY = 0.70f)
                val startX = startBtn?.centerX ?: config.mainMenuStartButtonX
                val startY = startBtn?.centerY ?: config.mainMenuStartButtonY

                if (desiredMap != null && config.autoSelectTargetMap) {
                    if (visibleMap?.key == desiredMap.key) {
                        mapSwipeCount = 0
                        overlay?.updateStatus("MAP: ${desiredMap.shortTag}", "Ketuk Start (${desiredMap.displayName})", true)
                        if (config.autoRestart && nowMs - lastMapActionMs > 1200L) {
                            lastMapActionMs = nowMs
                            acc.tapNorm(startX, startY, screenW, screenH)
                        }
                        delay(800L)
                    } else if (nowMs - lastMapActionMs > 1350L && mapSwipeCount < 14) {
                        lastMapActionMs = nowMs
                        mapSwipeCount++
                        val swipeRightToLeft = mapSwipeCount <= 7
                        overlay?.updateStatus(
                            "CARI ${desiredMap.shortTag}",
                            "Terlihat: ${visibleMap?.displayName ?: "?"} ($mapSwipeCount/14)",
                            true
                        )
                        if (swipeRightToLeft) {
                            acc.swipeNorm(0.78f, 0.45f, 0.22f, 0.45f, screenW, screenH, 260L)
                        } else {
                            acc.swipeNorm(0.22f, 0.45f, 0.78f, 0.45f, screenW, screenH, 260L)
                        }
                        delay(850L)
                    } else {
                        overlay?.updateStatus(
                            "PILIH MAP",
                            "Geser ke ${desiredMap.displayName} lalu Mulai",
                            true
                        )
                        delay(650L)
                    }
                } else {
                    val label = visibleMap?.displayName ?: "Pilih Map"
                    overlay?.updateStatus("MAP: ${visibleMap?.shortTag ?: "AUTO"}", "Terdeteksi: $label", true)
                    if (config.autoRestart && visibleMap != null && nowMs - lastMapActionMs > 1500L) {
                        lastMapActionMs = nowMs
                        acc.tapNorm(startX, startY, screenW, screenH)
                    }
                    delay(750L)
                }
            }

            GameState.LEVEL_UP, GameState.CHEST_OR_ARTIFACT -> {
                acc.releaseJoystick()
                if (config.autoPickUpgrade) {
                    var targetBmp = bmp
                    var extraBmp: Bitmap? = null
                    var activeBlocks = ocrBlocks

                    if (
                        analysis.state == GameState.LEVEL_UP &&
                        config.preferMagicCombination &&
                        config.autoTriggerCombinationButton &&
                        analysis.combinationReady
                    ) {
                        overlay?.updateStatus("KOMBO!", "Membuka Magic Combination", true)
                        acc.tapNorm(config.magicCombinationButtonX, config.magicCombinationButtonY, screenW, screenH)
                        delay(420L)
                        extraBmp = captureLatestBitmap().first
                        if (extraBmp != null) {
                            targetBmp = extraBmp
                            activeBlocks = emptyList()
                        }
                    }

                    try {
                        val blocksForPick = if (activeBlocks.isNotEmpty()) {
                            activeBlocks
                        } else {
                            selector.readOcrBlocks(targetBmp, NormRect(0.03f, 0.14f, 0.97f, 0.92f), overlayBounds, 850L)
                        }

                        // Single-item Chest popup (only an "ACQUIRE" / "OBTAIN" / "CONFIRM" button, no 3 choices)
                        val acquireBtn = if (analysis.state == GameState.CHEST_OR_ARTIFACT) {
                            selector.findButtonBlock(blocksForPick, listOf("ACQUIRE", "OBTAIN", "CONFIRM", "OK", "CLOSE"), minY = 0.72f)
                        } else {
                            null
                        }

                        val choice = selector.chooseUpgrade(
                            bitmap = targetBmp,
                            state = analysis.state,
                            preScannedBlocks = blocksForPick,
                            overlayBounds = overlayBounds
                        )
                        val tagPrefix = if (analysis.state == GameState.CHEST_OR_ARTIFACT) "CHEST" else "MAGIC"
                        overlay?.updateStatus("$tagPrefix #${choice.cardIndex + 1}", choice.reason, true)
                        acc.tapNorm(choice.tapX, choice.tapY, screenW, screenH)
                        upgradesPicked++

                        if (analysis.state == GameState.CHEST_OR_ARTIFACT) {
                            delay(280L)
                            val cx = acquireBtn?.centerX ?: config.chestConfirmButtonX
                            val cy = acquireBtn?.centerY ?: config.chestConfirmButtonY
                            acc.tapNorm(cx, cy, screenW, screenH)
                        }
                        // Reset static detector & resume steering quickly with minimal delay!
                        staticFrameStreak = 0
                        vision.resetStaticDetector()
                        delay(260L)
                    } finally {
                        extraBmp?.recycle()
                    }
                } else {
                    overlay?.updateStatus("NAIK LEVEL", "Auto-Pick nonaktif — pilih manual", false)
                    delay(400L)
                }
            }

            GameState.ULTIMATE_UNLOCK -> {
                acc.releaseJoystick()
                val name = planner.activeDetection.targetUltimate?.name ?: "Ultimate"
                val btn = selector.findButtonBlock(ocrBlocks, listOf("CONFIRM", "ACQUIRE", "ACTIVATE", "OK"), minY = 0.68f)
                overlay?.updateStatus("ULTIMATE!", "Aktivasi $name", true)
                acc.tapNorm(btn?.centerX ?: config.ultimateConfirmButtonX, btn?.centerY ?: config.ultimateConfirmButtonY, screenW, screenH)
                staticFrameStreak = 0
                vision.resetStaticDetector()
                delay(450L)
            }

            GameState.GAME_OVER -> {
                acc.releaseJoystick()
                if (config.autoRestart) {
                    val btn = selector.findButtonBlock(ocrBlocks, listOf("RETRY", "TRY AGAIN", "CONFIRM", "OK"), minY = 0.68f)
                    overlay?.updateStatus("RESTART", "Game Over -> Mulai ulang", true)
                    acc.tapNorm(btn?.centerX ?: config.gameOverConfirmButtonX, btn?.centerY ?: config.gameOverConfirmButtonY, screenW, screenH)
                    staticFrameStreak = 0
                    vision.resetStaticDetector()
                    delay(750L)
                }
            }

            GameState.MAIN_MENU -> {
                acc.releaseJoystick()
                val blocks = if (ocrBlocks.isNotEmpty()) ocrBlocks else selector.readOcrBlocks(bmp, overlayBounds = overlayBounds)
                val menuText = blocks.joinToString(" ") { it.text }
                if (menuText.isNotBlank()) {
                    MapProfile.detectMapFromText(menuText)?.let { activeMap = it }
                    if (config.ultimateEnabled && config.autoDetectUltimateFromScreen) {
                        planner.updateFromScreenText(menuText)
                    }
                }
                if (config.autoRestart && (nowMs - lastMenuActionMs) > 1200L) {
                    val startBtn = selector.findButtonBlock(blocks, listOf("START", "PLAY"), minY = 0.65f)
                    if (startBtn != null) {
                        lastMenuActionMs = nowMs
                        overlay?.updateStatus("MENU", ultimateTag(), true)
                        acc.tapNorm(startBtn.centerX, startBtn.centerY, screenW, screenH)
                    }
                    delay(750L)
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

package com.mrtwentysecond.magicsurvivalbot

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.mrtwentysecond.magicsurvivalbot.config.BotConfig
import com.mrtwentysecond.magicsurvivalbot.core.UltimatePlanner
import com.mrtwentysecond.magicsurvivalbot.databinding.ActivityMainBinding
import com.mrtwentysecond.magicsurvivalbot.service.BotAccessibilityService
import com.mrtwentysecond.magicsurvivalbot.service.BotForegroundService

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var config: BotConfig
    private var suppressListeners = false

    private val targetMapKeys = listOf("auto", "depths", "terra", "terra_hard", "artificial_ecosystem", "other")
    private val targetMapLabels = listOf(
        "Otomatis (Deteksi Map & Biome dari Layar) ★",
        "Depths (Map Dinamis Berubah-ubah)",
        "Terra (Map Dinamis Berubah-ubah)",
        "Terra (Hard) — Mode Ekstrem",
        "Artificial Ecosystem (Map Dinamis)",
        "Map Standar Lainnya"
    )
    private val targetMapDescs = listOf(
        "Rekomendasi: otomatis mengenali Depths, Terra, atau map lain dari layar & menyesuaikan warna lantai tiap detik.",
        "Fokus Depths: otomatis cari Depths di menu Area + adaptasi lantai berubah-ubah + margin hindar peluru +12%.",
        "Fokus Terra: otomatis cari Terra di menu Area + adaptasi semua biome Terra + margin hindar peluru +15%.",
        "Fokus Terra (Hard): margin hindar peluru/laser maksimal (+18%) untuk gelombang boss berat.",
        "Fokus Artificial Ecosystem: otomatis beradaptasi saat tema zona berganti-ganti di tengah permainan.",
        "Untuk map standar (Array Zone, Laboratory, City, Forest, dll.) dengan deteksi latar adaptif."
    )

    private val moveModeKeys = listOf("hybrid", "cv_only", "kiting_only")
    private val moveModeLabels = listOf(
        "Prioritas Buru Chest & Orb + Hindar Musuh ★",
        "Murni Buru Chest/Orb & Hindar (Tanpa Jelajah)",
        "Pola Muter Saja (Ringan)"
    )
    private val moveModeDescs = listOf(
        "Rekomendasi: langsung memburu Chest (peti emas/panah) & kumpulan Orb terbesar sambil menghindar peluru/musuh.",
        "Hanya bergerak ke arah Chest, Orb, dan menghindari peluru/musuh tanpa sapuan jelajah tambahan.",
        "Hanya menggerakkan Hero memutar sesuai pola tanpa analisis musuh/chest/orb (paling hemat baterai)."
    )

    private val kitingKeys = listOf("circle", "figure8")
    private val kitingLabels = listOf(
        "Melingkar Lebar (Jelajah Cari Chest)",
        "Angka 8 (Zig-Zag Memecah Musuh)"
    )
    private val kitingDescs = listOf(
        "Dipakai hanya saat layar kosong dari Chest/Orb agar Hero menjelajah mencari peti & orb baru.",
        "Hero bergerak membentuk angka 8 saat menjelajah agar kepungan musuh dan tembakan laser mudah dipecah."
    )

    private val strategyKeys = listOf("adaptive", "offense_cdr_crit_dmg", "survival_first")
    private val strategyLabels = listOf(
        "Adaptif Cerdas (Baca Status Hero + CDR/CRIT/DMG) ★",
        "Fokus Serangan (Cooldown → CRIT → Damage)",
        "Fokus Bertahan Hidup (HP / Def / Speed / Shield)"
    )
    private val strategyDescs = listOf(
        "Rekomendasi: baca HP & statistik Hero. Saat aman utamakan Cooldown→CRIT→Damage; saat HP kritis otomatis cari Def/HP/Speed/Shield!",
        "Selalu utamakan pengurangan Cooldown skill, CRIT Rate, lalu Damage/ATK di setiap naik level.",
        "Utamakan keselamatan: tambah Max HP, Shield, Recovery, Evasion, Movement Speed, dan Freeze."
    )

    private val joystickKeys = listOf("continuous", "swipe")
    private val joystickLabels = listOf(
        "Geser Mulus Terus-Menerus ★",
        "Geser Cepat Berulang (Alternatif jika macet)"
    )

    private var currentUltimateOptions: List<String> = listOf("Otomatis")

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val intent = Intent(this, BotForegroundService::class.java).apply {
                action = BotForegroundService.ACTION_START
                putExtra(BotForegroundService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(BotForegroundService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, intent)
            Toast.makeText(this, "Floating Bot v1.4 aktif!", Toast.LENGTH_SHORT).show()
            updateStatusUI()
        } else {
            Toast.makeText(this, "Izin rekam layar dibatalkan.", Toast.LENGTH_SHORT).show()
        }
    }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        config = BotConfig.load(this)
        setupSpinners()
        bindConfigToUi()
        setupListeners()
        requestNotificationPermissionIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        updateStatusUI()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun setupSpinners() {
        binding.spinnerSubject.adapter = simpleAdapter(UltimatePlanner.ALL_SUBJECTS)
        binding.spinnerClass.adapter = simpleAdapter(UltimatePlanner.ALL_CLASSES)
        binding.spinnerTargetMap.adapter = simpleAdapter(targetMapLabels)
        binding.spinnerUpgradeStrategy.adapter = simpleAdapter(strategyLabels)
        binding.spinnerMoveMode.adapter = simpleAdapter(moveModeLabels)
        binding.spinnerKiting.adapter = simpleAdapter(kitingLabels)
        binding.spinnerJoystickStyle.adapter = simpleAdapter(joystickLabels)
    }

    private fun simpleAdapter(items: List<String>): ArrayAdapter<String> =
        ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, items)

    private fun bindConfigToUi() {
        suppressListeners = true

        val subjIdx = UltimatePlanner.ALL_SUBJECTS.indexOfFirst { it.equals(config.subject, true) }.coerceAtLeast(0)
        val clsIdx = UltimatePlanner.ALL_CLASSES.indexOfFirst { it.equals(config.className, true) }.coerceAtLeast(0)
        binding.spinnerSubject.setSelection(subjIdx)
        binding.spinnerClass.setSelection(clsIdx)

        refreshUltimateOptions(config.subject, config.className, config.preferredUltimate)

        binding.switchOvermindDem.isChecked = config.autoPrioritizeOvermindDem
        binding.switchAutoComboBtn.isChecked = config.autoTriggerCombinationButton
        binding.switchAutoSelectSubjectClass.isChecked = config.autoSelectSubjectClass

        val mapIdx = targetMapKeys.indexOf(config.targetMap).coerceAtLeast(0)
        val stratIdx = strategyKeys.indexOf(config.upgradeStrategy).coerceAtLeast(0)
        val modeIdx = moveModeKeys.indexOf(config.movementMode).coerceAtLeast(0)
        val kiteIdx = kitingKeys.indexOf(config.kitingPattern).coerceAtLeast(0)
        val joyIdx = joystickKeys.indexOf(config.joystickStyle).coerceAtLeast(0)

        binding.spinnerTargetMap.setSelection(mapIdx)
        binding.spinnerUpgradeStrategy.setSelection(stratIdx)
        binding.spinnerMoveMode.setSelection(modeIdx)
        binding.spinnerKiting.setSelection(kiteIdx)
        binding.spinnerJoystickStyle.setSelection(joyIdx)

        binding.tvTargetMapDesc.text = targetMapDescs[mapIdx]
        binding.tvStrategyDesc.text = strategyDescs[stratIdx]
        binding.tvMoveModeDesc.text = moveModeDescs[modeIdx]
        binding.tvKitingDesc.text = kitingDescs[kiteIdx]

        binding.switchAutoSelectMap.isChecked = config.autoSelectTargetMap
        binding.switchCdrCritDmg.isChecked = config.prioritizeCdrCritDmg
        binding.switchAdaptiveStats.isChecked = config.adaptiveHeroStats
        binding.switchAutoPick.isChecked = config.autoPickUpgrade
        binding.switchAutoRestart.isChecked = config.autoRestart
        binding.switchAutoLaunch.isChecked = config.autoLaunchGame
        binding.switchPauseOutside.isChecked = config.pauseOutsideGame

        binding.etConfigJson.setText(config.toJsonString())
        suppressListeners = false
    }

    private fun refreshUltimateOptions(subject: String, className: String, preferred: String) {
        val planner = UltimatePlanner(
            enabled = true,
            configuredSubject = subject,
            configuredClass = className,
            preferredUltimate = preferred
        )
        val det = planner.activeDetection
        val names = det.availableUltimates.map { it.name }
        currentUltimateOptions = if (names.isEmpty()) listOf("Otomatis") else names
        binding.spinnerUltimate.adapter = simpleAdapter(currentUltimateOptions)

        val prefIdx = currentUltimateOptions.indexOfFirst { it.equals(preferred, true) }.coerceAtLeast(0)
        binding.spinnerUltimate.setSelection(prefIdx)

        binding.tvUltimateSummary.text = when {
            subject.equals("auto", true) || className.equals("auto", true) ->
                "Mode Auto: bot akan mendeteksi Character & Class yang Anda pilih di layar game tanpa mengganggu pilihan Anda."
            det.targetUltimate != null -> {
                val u = det.targetUltimate
                "Target Ultimate: ${u.name}\nKombinasi: ${u.combination}\nBahan: ${u.primaryMagic} (${u.primaryAttribute}) + ${u.secondaryMagic} (${u.secondaryAttribute})"
            }
            else -> det.statusMessage
        }
    }

    private fun setupListeners() {
        binding.btnGrantAcc.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        binding.btnGrantOverlay.setOnClickListener {
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        }

        binding.btnStartStopBot.setOnClickListener {
            if (BotForegroundService.isServiceRunning) {
                val stopIntent = Intent(this, BotForegroundService::class.java).apply {
                    action = BotForegroundService.ACTION_STOP
                }
                startService(stopIntent)
                Toast.makeText(this, "Bot dihentikan.", Toast.LENGTH_SHORT).show()
                binding.btnStartStopBot.postDelayed({ updateStatusUI() }, 300)
                return@setOnClickListener
            }

            if (!BotAccessibilityService.isConnected()) {
                Toast.makeText(
                    this,
                    "Aktifkan dulu Izin Aksesibilitas untuk 'Magic Survival AutoBot'.",
                    Toast.LENGTH_LONG
                ).show()
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                return@setOnClickListener
            }

            if (!BotAccessibilityService.canDispatchGestures()) {
                Toast.makeText(
                    this,
                    "Izin gestur belum dimuat ulang. Matikan lalu nyalakan lagi Aksesibilitas 'Magic Survival AutoBot'!",
                    Toast.LENGTH_LONG
                ).show()
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                return@setOnClickListener
            }

            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(
                    this,
                    "Aktifkan dulu Izin Tombol Melayang (Draw over other apps).",
                    Toast.LENGTH_LONG
                ).show()
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
                return@setOnClickListener
            }

            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val captureIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                mpm.createScreenCaptureIntent(
                    android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay()
                )
            } else {
                mpm.createScreenCaptureIntent()
            }
            projectionLauncher.launch(captureIntent)
        }

        val spinnerListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (suppressListeners) return
                val subject = UltimatePlanner.ALL_SUBJECTS[binding.spinnerSubject.selectedItemPosition]
                val cls = UltimatePlanner.ALL_CLASSES[binding.spinnerClass.selectedItemPosition]
                val prevPref = if (parent === binding.spinnerUltimate) {
                    currentUltimateOptions.getOrElse(pos) { "" }
                } else {
                    ""
                }
                if (parent === binding.spinnerSubject || parent === binding.spinnerClass) {
                    suppressListeners = true
                    refreshUltimateOptions(subject, cls, prevPref)
                    suppressListeners = false
                }
                binding.tvTargetMapDesc.text = targetMapDescs[binding.spinnerTargetMap.selectedItemPosition]
                binding.tvStrategyDesc.text = strategyDescs[binding.spinnerUpgradeStrategy.selectedItemPosition]
                binding.tvMoveModeDesc.text = moveModeDescs[binding.spinnerMoveMode.selectedItemPosition]
                binding.tvKitingDesc.text = kitingDescs[binding.spinnerKiting.selectedItemPosition]
                persistQuickControls()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        binding.spinnerSubject.onItemSelectedListener = spinnerListener
        binding.spinnerClass.onItemSelectedListener = spinnerListener
        binding.spinnerUltimate.onItemSelectedListener = spinnerListener
        binding.spinnerTargetMap.onItemSelectedListener = spinnerListener
        binding.spinnerUpgradeStrategy.onItemSelectedListener = spinnerListener
        binding.spinnerMoveMode.onItemSelectedListener = spinnerListener
        binding.spinnerKiting.onItemSelectedListener = spinnerListener
        binding.spinnerJoystickStyle.onItemSelectedListener = spinnerListener

        val switchListener = { _: View, _: Boolean ->
            if (!suppressListeners) persistQuickControls()
        }
        binding.switchOvermindDem.setOnCheckedChangeListener(switchListener)
        binding.switchAutoComboBtn.setOnCheckedChangeListener(switchListener)
        binding.switchAutoSelectSubjectClass.setOnCheckedChangeListener(switchListener)
        binding.switchAutoSelectMap.setOnCheckedChangeListener(switchListener)
        binding.switchCdrCritDmg.setOnCheckedChangeListener(switchListener)
        binding.switchAdaptiveStats.setOnCheckedChangeListener(switchListener)
        binding.switchAutoPick.setOnCheckedChangeListener(switchListener)
        binding.switchAutoRestart.setOnCheckedChangeListener(switchListener)
        binding.switchAutoLaunch.setOnCheckedChangeListener(switchListener)
        binding.switchPauseOutside.setOnCheckedChangeListener(switchListener)

        binding.btnSaveJson.setOnClickListener {
            try {
                val parsed = BotConfig.fromJsonString(binding.etConfigJson.text.toString())
                config = parsed
                BotConfig.save(this, config)
                bindConfigToUi()
                notifyServiceReload()
                Toast.makeText(this, "Config JSON berhasil disimpan!", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this, "Format JSON tidak valid: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }

        binding.btnResetJson.setOnClickListener {
            config = BotConfig()
            BotConfig.save(this, config)
            bindConfigToUi()
            notifyServiceReload()
            Toast.makeText(this, "Config dikembalikan ke default.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun persistQuickControls() {
        val subj = UltimatePlanner.ALL_SUBJECTS[binding.spinnerSubject.selectedItemPosition]
        val cls = UltimatePlanner.ALL_CLASSES[binding.spinnerClass.selectedItemPosition]
        val ultRaw = currentUltimateOptions.getOrElse(binding.spinnerUltimate.selectedItemPosition) { "" }
        val prefUlt = if (ultRaw == "Otomatis") "" else ultRaw

        config = config.copy(
            subject = subj,
            className = cls,
            preferredUltimate = prefUlt,
            autoPrioritizeOvermindDem = binding.switchOvermindDem.isChecked,
            autoTriggerCombinationButton = binding.switchAutoComboBtn.isChecked,
            autoSelectSubjectClass = binding.switchAutoSelectSubjectClass.isChecked,
            targetMap = targetMapKeys[binding.spinnerTargetMap.selectedItemPosition],
            autoSelectTargetMap = binding.switchAutoSelectMap.isChecked,
            upgradeStrategy = strategyKeys[binding.spinnerUpgradeStrategy.selectedItemPosition],
            movementMode = moveModeKeys[binding.spinnerMoveMode.selectedItemPosition],
            kitingPattern = kitingKeys[binding.spinnerKiting.selectedItemPosition],
            joystickStyle = joystickKeys[binding.spinnerJoystickStyle.selectedItemPosition],
            prioritizeCdrCritDmg = binding.switchCdrCritDmg.isChecked,
            adaptiveHeroStats = binding.switchAdaptiveStats.isChecked,
            autoPickUpgrade = binding.switchAutoPick.isChecked,
            autoRestart = binding.switchAutoRestart.isChecked,
            autoLaunchGame = binding.switchAutoLaunch.isChecked,
            pauseOutsideGame = binding.switchPauseOutside.isChecked
        )
        BotConfig.save(this, config)
        binding.etConfigJson.setText(config.toJsonString())
        refreshUltimateSummaryOnly()
        notifyServiceReload()
    }

    private fun refreshUltimateSummaryOnly() {
        val planner = UltimatePlanner(
            enabled = true,
            configuredSubject = config.subject,
            configuredClass = config.className,
            preferredUltimate = config.preferredUltimate
        )
        val det = planner.activeDetection
        binding.tvUltimateSummary.text = when {
            config.subject.equals("auto", true) || config.className.equals("auto", true) ->
                "Mode Auto: bot akan mendeteksi Character & Class langsung dari layar menu game."
            det.targetUltimate != null -> {
                val u = det.targetUltimate
                "Target Ultimate: ${u.name}\nKombinasi: ${u.combination}\nBahan: ${u.primaryMagic} (${u.primaryAttribute}) + ${u.secondaryMagic} (${u.secondaryAttribute})"
            }
            else -> det.statusMessage
        }
    }

    private fun notifyServiceReload() {
        if (BotForegroundService.isServiceRunning) {
            val reload = Intent(this, BotForegroundService::class.java).apply {
                action = BotForegroundService.ACTION_RELOAD_CONFIG
            }
            startService(reload)
        }
    }

    private fun updateStatusUI() {
        val accConnected = BotAccessibilityService.isConnected()
        val accGestures = BotAccessibilityService.canDispatchGestures()
        val ovOk = Settings.canDrawOverlays(this)
        val running = BotForegroundService.isServiceRunning

        binding.tvAccStatus.text = when {
            accConnected && accGestures -> "Aksesibilitas: AKTIF (Sentuhan OK ✓)"
            accConnected && !accGestures -> "Aksesibilitas: PERLU RESTART (Matikan lalu Nyalakan!)"
            else -> "Aksesibilitas: BELUM AKTIF"
        }
        binding.tvAccStatus.setTextColor(
            ContextCompat.getColor(
                this,
                when {
                    accConnected && accGestures -> R.color.accent_emerald
                    accConnected -> R.color.accent_red
                    else -> R.color.accent_amber
                }
            )
        )

        binding.tvOverlayStatusPerm.text = if (ovOk) "Tombol Melayang: AKTIF ✓" else "Tombol Melayang: BELUM AKTIF"
        binding.tvOverlayStatusPerm.setTextColor(
            ContextCompat.getColor(this, if (ovOk) R.color.accent_emerald else R.color.accent_amber)
        )

        binding.tvServiceBadge.text = if (running) "AKTIF" else "SIAP"
        binding.tvServiceBadge.setTextColor(
            ContextCompat.getColor(this, if (running) R.color.accent_emerald else R.color.accent_cyan)
        )

        if (running) {
            binding.btnStartStopBot.text = "Hentikan Floating Bot"
            binding.btnStartStopBot.setBackgroundColor(ContextCompat.getColor(this, R.color.accent_red))
            binding.btnStartStopBot.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
        } else {
            binding.btnStartStopBot.text = "Aktifkan Floating Bot & Buka Game"
            binding.btnStartStopBot.setBackgroundColor(ContextCompat.getColor(this, R.color.accent_emerald))
            binding.btnStartStopBot.setTextColor(ContextCompat.getColor(this, R.color.bg_dark))
        }
    }
}

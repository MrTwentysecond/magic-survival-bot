"""Main automation loop and state machine for Magic Survival Android Bot."""

from __future__ import annotations

from dataclasses import dataclass
import logging
import math
from pathlib import Path
import time
from typing import Optional

import cv2
import numpy as np

from bot.adb_controller import ADBController, ADBError
from bot.config import BotConfig
from bot.navigator import Navigator
from bot.ocr_selector import OCRUpgradeSelector
from bot.vision import FrameAnalysis, GameState, VisionAnalyzer

logger = logging.getLogger(__name__)


@dataclass
class SessionStats:
    frames_processed: int = 0
    upgrades_picked: int = 0
    restarts_triggered: int = 0
    start_time: float = 0.0

    @property
    def elapsed_sec(self) -> float:
        return max(0.001, time.monotonic() - self.start_time) if self.start_time else 0.0

    @property
    def fps(self) -> float:
        return self.frames_processed / self.elapsed_sec if self.start_time else 0.0


class MagicSurvivalBot:
    """Orchestrates screen capture, OpenCV analysis, OCR selection, and safe ADB control."""

    TERMUX_PACKAGE = "com.termux"

    def __init__(
        self,
        config: BotConfig,
        adb: ADBController,
        vision: Optional[VisionAnalyzer] = None,
        navigator: Optional[Navigator] = None,
        selector: Optional[OCRUpgradeSelector] = None,
        debug_view: bool = False,
    ) -> None:
        self.config = config
        self.adb = adb
        self.vision = vision or VisionAnalyzer(config)
        self.navigator = navigator or Navigator(config.gameplay)
        self.selector = selector or OCRUpgradeSelector(config, self.vision)
        self.debug_view = debug_view
        self.stats = SessionStats()
        self._running = False
        self._game_seen_active = False
        self._is_paused_outside_game = False
        self._last_fg_check = 0.0
        self._last_fg_package = ""

    def check_foreground_guard(self, now: Optional[float] = None) -> str:
        """
        Verify whether Magic Survival is currently in the foreground.

        Returns:
            "active" - Magic Survival is active on screen; safe to send touches.
            "pause"  - User left the game (e.g. Home/other app); release joystick & pause.
            "stop"   - User returned to Termux after playing; release joystick & stop bot.
        """
        if not self.config.adb.pause_when_outside_game:
            return "active"

        target_pkg = self.config.adb.target_package.strip()
        if not target_pkg:
            return "active"

        t = time.monotonic() if now is None else now
        if (t - self._last_fg_check) >= self.config.adb.foreground_check_interval_sec or not self._last_fg_package:
            self._last_fg_package = self.adb.get_foreground_package()
            self._last_fg_check = t

        fg = self._last_fg_package
        if not fg:
            # If dumpsys temporarily returned empty, avoid false pause mid-run
            return "active" if self._game_seen_active else "pause"

        if fg == target_pkg:
            if self._is_paused_outside_game:
                logger.info("[LANJUT] Magic Survival kembali di layar depan — bot aktif lagi.")
            self._game_seen_active = True
            self._is_paused_outside_game = False
            return "active"

        # Immediately lift virtual finger whenever outside Magic Survival!
        self.adb.release_joystick()

        if (
            self.config.adb.stop_when_return_to_termux
            and self._game_seen_active
            and fg == self.TERMUX_PACKAGE
        ):
            logger.info(
                "[BERHENTI OTOMATIS] Anda kembali ke Termux — joystick dilepas dan bot berhenti dengan aman."
            )
            return "stop"

        if not self._is_paused_outside_game:
            logger.info(
                "[JEDA] Magic Survival tidak di layar depan (aktif: %s) — semua sentuhan dihentikan sementara.",
                fg,
            )
            self._is_paused_outside_game = True
        return "pause"

    def step(self, frame: np.ndarray) -> tuple[FrameAnalysis, Optional[float]]:
        """Process a single captured screenshot and execute the appropriate bot action."""
        self.stats.frames_processed += 1

        # Keep OCR off the hot gameplay path; only run OCR when visual state suggests UI/modal
        # or periodically every 8 frames to catch GAME_OVER / MAIN_MENU text.
        banner_text = ""
        game_over_text = ""
        if self.selector.tesseract_available and self.stats.frames_processed % 8 == 1:
            banner_text = self.selector.read_region_text(
                frame, self.config.ui_regions.status_banner_region
            )
            game_over_text = self.selector.read_region_text(
                frame, self.config.ui_regions.game_over_region
            )

        analysis = self.vision.analyze(
            frame, banner_text=banner_text, game_over_text=game_over_text
        )
        steer_angle: Optional[float] = None

        if analysis.state == GameState.PLAYING:
            decision = self.navigator.compute_steering(analysis)
            steer_angle = decision.angle_rad
            self.adb.swipe_joystick(decision.angle_rad)

            if self.stats.frames_processed % 20 == 0:
                logger.info(
                    "[PLAYING] musuh=%d | orb=%d | arah=%.0f° | bahaya=%s | fps=%.1f",
                    len(analysis.enemies),
                    len(analysis.orbs),
                    math.degrees(decision.angle_rad),
                    "YA" if decision.in_danger else "tidak",
                    self.stats.fps,
                )

        elif analysis.state in {GameState.LEVEL_UP, GameState.CHEST_OR_ARTIFACT}:
            self.adb.release_joystick()
            if self.config.automation.auto_pick_upgrade:
                choice = self.selector.choose_upgrade(frame, analysis.state)
                logger.info(
                    "[%s] Memilih kartu #%d -> %s",
                    analysis.state.value,
                    choice.card_index,
                    choice.reason,
                )
                self.adb.tap_norm(*choice.tap_norm)
                self.stats.upgrades_picked += 1

                if analysis.state == GameState.CHEST_OR_ARTIFACT:
                    time.sleep(0.35)
                    self.adb.tap_norm(*self.config.ui_regions.chest_confirm_button)

                time.sleep(self.config.automation.post_tap_delay_sec)

        elif analysis.state == GameState.GAME_OVER:
            self.adb.release_joystick()
            if self.config.automation.auto_restart:
                logger.info("[GAME_OVER] Menekan tombol konfirmasi untuk mulai ulang...")
                self.adb.tap_norm(*self.config.ui_regions.game_over_confirm_button)
                self.stats.restarts_triggered += 1
                time.sleep(self.config.automation.post_tap_delay_sec * 1.5)

        elif analysis.state == GameState.MAIN_MENU:
            self.adb.release_joystick()
            if self.config.automation.auto_restart:
                logger.info("[MAIN_MENU] Menekan tombol Start untuk memulai run baru...")
                self.adb.tap_norm(*self.config.ui_regions.main_menu_start_button)
                time.sleep(self.config.automation.post_tap_delay_sec * 1.5)

        self._handle_debug_output(frame, analysis, steer_angle)
        return analysis, steer_angle

    def _handle_debug_output(
        self,
        frame: np.ndarray,
        analysis: FrameAnalysis,
        steer_angle: Optional[float],
    ) -> None:
        should_save = (
            self.config.automation.save_debug_frames
            and self.stats.frames_processed
            % max(1, self.config.automation.debug_save_every_n_frames)
            == 0
        )
        if not should_save and not self.debug_view:
            return

        overlay = self.vision.render_debug_overlay(frame, analysis, steer_angle)
        if should_save:
            out_dir = Path(self.config.automation.debug_frame_dir)
            out_dir.mkdir(parents=True, exist_ok=True)
            out_path = out_dir / f"frame_{self.stats.frames_processed:06d}_{analysis.state.value}.png"
            cv2.imwrite(str(out_path), overlay)

        if self.debug_view:
            h, w = overlay.shape[:2]
            scale = min(1.0, 820.0 / max(1, h))
            preview = cv2.resize(overlay, (int(w * scale), int(h * scale)))
            cv2.imshow("Magic Survival Bot - Debug View (tekan Q untuk berhenti)", preview)
            if (cv2.waitKey(1) & 0xFF) == ord("q"):
                logger.info("Tombol Q ditekan pada Debug View. Menghentikan bot...")
                self._running = False

    def run(self) -> SessionStats:
        """Connect to Android via ADB, optionally launch Magic Survival, and run the bot loop."""
        self.adb.connect()
        self.stats = SessionStats(start_time=time.monotonic())
        self._running = True
        self._game_seen_active = False
        self._is_paused_outside_game = False

        if self.config.adb.auto_launch_game and self.config.adb.target_package:
            self.adb.launch_app(self.config.adb.target_package)
            # Give Android ~1.5s to bring Magic Survival to the foreground
            time.sleep(1.5)

        logger.info(
            "Bot Magic Survival v2 dimulai! Mode=%s | Joystick=%s | AutoStopTermux=%s | DryRun=%s",
            self.config.gameplay.movement_mode,
            self.config.adb.joystick_mode,
            self.config.adb.stop_when_return_to_termux,
            self.adb.dry_run,
        )
        logger.info(
            "Cara berhenti paling mudah: cukup keluar dari game dan kembali ke Termux (atau tekan Ctrl+C)."
        )

        max_sec = self.config.automation.max_run_minutes * 60.0
        interval = max(0.01, self.config.adb.capture_interval_sec)

        try:
            while self._running:
                loop_start = time.monotonic()

                if max_sec > 0 and self.stats.elapsed_sec >= max_sec:
                    logger.info(
                        "Batas waktu sesi (%.1f menit) tercapai. Menghentikan bot.",
                        self.config.automation.max_run_minutes,
                    )
                    break

                guard = self.check_foreground_guard()
                if guard == "stop":
                    break
                if guard == "pause":
                    time.sleep(0.35)
                    continue

                try:
                    frame = self.adb.capture_frame()
                    self.step(frame)
                except ADBError as exc:
                    self.adb.release_joystick()
                    logger.error("Kendala ADB: %s (mencoba ulang dalam 1.5 detik)", exc)
                    time.sleep(1.5)
                    continue

                elapsed_loop = time.monotonic() - loop_start
                sleep_time = interval - elapsed_loop
                if sleep_time > 0:
                    time.sleep(sleep_time)

        except KeyboardInterrupt:
            logger.info("Dihentikan oleh pengguna (Ctrl+C).")
        finally:
            self._running = False
            self.adb.close()
            if self.debug_view:
                try:
                    cv2.destroyAllWindows()
                except cv2.error:
                    pass
            logger.info(
                "Ringkasan sesi: %d frame (%.1f FPS) | %d upgrade dipilih | %d restart | durasi %.1f dtk",
                self.stats.frames_processed,
                self.stats.fps,
                self.stats.upgrades_picked,
                self.stats.restarts_triggered,
                self.stats.elapsed_sec,
            )

        return self.stats

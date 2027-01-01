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
    """Orchestrates screen capture, OpenCV analysis, OCR selection, and ADB control."""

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

    def step(self, frame: np.ndarray) -> tuple[FrameAnalysis, Optional[float]]:
        """Process a single captured screenshot and execute the appropriate bot action."""
        self.stats.frames_processed += 1

        # Read status banner via OCR periodically (or whenever OCR is available)
        banner_text = ""
        game_over_text = ""
        if self.selector.tesseract_available and self.stats.frames_processed % 3 == 1:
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

            if self.stats.frames_processed % 15 == 0:
                logger.info(
                    "[PLAYING] musuh=%d | orb=%d | arah=%.0f° | bahaya=%s | fps=%.1f",
                    len(analysis.enemies),
                    len(analysis.orbs),
                    math.degrees(decision.angle_rad),
                    "YA" if decision.in_danger else "tidak",
                    self.stats.fps,
                )

        elif analysis.state in {GameState.LEVEL_UP, GameState.CHEST_OR_ARTIFACT}:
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
            if self.config.automation.auto_restart:
                logger.info("[GAME_OVER] Menekan tombol konfirmasi untuk mulai ulang...")
                self.adb.tap_norm(*self.config.ui_regions.game_over_confirm_button)
                self.stats.restarts_triggered += 1
                time.sleep(self.config.automation.post_tap_delay_sec * 1.5)

        elif analysis.state == GameState.MAIN_MENU:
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
            # Resize preview to comfortable desktop height
            h, w = overlay.shape[:2]
            scale = min(1.0, 820.0 / max(1, h))
            preview = cv2.resize(overlay, (int(w * scale), int(h * scale)))
            cv2.imshow("Magic Survival Bot - Debug View (tekan Q untuk berhenti)", preview)
            if (cv2.waitKey(1) & 0xFF) == ord("q"):
                logger.info("Tombol Q ditekan pada Debug View. Menghentikan bot...")
                self._running = False

    def run(self) -> SessionStats:
        """Connect to Android via ADB and run the continuous automation loop."""
        self.adb.connect()
        self.stats = SessionStats(start_time=time.monotonic())
        self._running = True

        logger.info(
            "Bot Magic Survival dimulai! Mode=%s | AutoPick=%s | AutoRestart=%s | DryRun=%s",
            self.config.gameplay.movement_mode,
            self.config.automation.auto_pick_upgrade,
            self.config.automation.auto_restart,
            self.adb.dry_run,
        )
        logger.info("Tekan Ctrl+C kapan saja untuk menghentikan bot dengan aman.")

        max_sec = self.config.automation.max_run_minutes * 60.0
        interval = max(0.02, self.config.adb.capture_interval_sec)

        try:
            while self._running:
                loop_start = time.monotonic()

                if max_sec > 0 and self.stats.elapsed_sec >= max_sec:
                    logger.info(
                        "Batas waktu sesi (%.1f menit) tercapai. Menghentikan bot.",
                        self.config.automation.max_run_minutes,
                    )
                    break

                try:
                    frame = self.adb.capture_frame()
                    self.step(frame)
                except ADBError as exc:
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
            self.adb.wait_swipe_idle()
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

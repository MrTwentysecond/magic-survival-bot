"""Automated tests for Magic Survival Android Bot using synthetic frames."""

from __future__ import annotations

import math
from pathlib import Path
from typing import List, Tuple

import cv2
import numpy as np
import pytest

from bot.adb_controller import ADBController
from bot.config import BotConfig
from bot.navigator import Navigator
from bot.ocr_selector import OCRUpgradeSelector
from bot.runner import MagicSurvivalBot
from bot.vision import DetectedEntity, FrameAnalysis, GameState, VisionAnalyzer
from calibrate import render_calibration_grid

CONFIG_PATH = Path(__file__).resolve().parent.parent / "config.json"


def _make_gameplay_frame(
    width: int = 540,
    height: int = 1200,
    enemies: List[Tuple[int, int, int]] | None = None,
    blue_orbs: List[Tuple[int, int]] | None = None,
    gold_orbs: List[Tuple[int, int]] | None = None,
) -> np.ndarray:
    """Create a synthetic dark Magic Survival gameplay frame."""
    frame = np.full((height, width, 3), (24, 22, 26), dtype=np.uint8)
    # Player sprite at center
    cv2.circle(frame, (width // 2, height // 2), 18, (230, 230, 235), -1)

    for ex, ey, er in enemies or []:
        # Reddish glowing enemy body
        cv2.circle(frame, (ex, ey), er, (35, 35, 220), -1)

    for ox, oy in blue_orbs or []:
        # Bright blue mana orb (BGR)
        cv2.circle(frame, (ox, oy), 6, (255, 190, 20), -1)

    for gx, gy in gold_orbs or []:
        # Bright gold orb/chest (BGR)
        cv2.circle(frame, (gx, gy), 7, (20, 215, 255), -1)

    return frame


def _make_level_up_frame(width: int = 540, height: int = 1200, gold_banner: bool = False) -> np.ndarray:
    """Create a synthetic 3-card Magic Survival modal frame."""
    frame = np.full((height, width, 3), (18, 18, 22), dtype=np.uint8)
    config = BotConfig.load(CONFIG_PATH)

    if gold_banner:
        b = config.ui_regions.status_banner_region
        cv2.rectangle(
            frame,
            (int(b[0] * width), int(b[1] * height)),
            (int(b[2] * width), int(b[3] * height)),
            (30, 200, 245),
            -1,
        )

    for box in config.ui_regions.upgrade_cards:
        x1, y1, x2, y2 = int(box[0] * width), int(box[1] * height), int(box[2] * width), int(box[3] * height)
        cv2.rectangle(frame, (x1, y1), (x2, y2), (35, 35, 42), -1)
        cv2.rectangle(frame, (x1, y1), (x2, y2), (225, 225, 235), 4)
    return frame


class FakeADBController(ADBController):
    """In-memory mock ADB controller for testing runner state transitions."""

    def __init__(self, config: BotConfig) -> None:
        super().__init__(config.adb, config.gameplay, dry_run=True)
        self.screen_size = (540, 1200)
        self.taps: List[Tuple[float, float]] = []
        self.swipes: List[float] = []

    def tap_norm(self, x_norm: float, y_norm: float) -> Tuple[int, int]:
        self.taps.append((x_norm, y_norm))
        return self.norm_to_px(x_norm, y_norm)

    def swipe_joystick(self, angle_rad: float, duration_ms: int | None = None) -> None:
        self.swipes.append(angle_rad)


def test_config_loads_cleanly() -> None:
    cfg = BotConfig.load(CONFIG_PATH)
    assert cfg.gameplay.movement_mode == "hybrid"
    assert len(cfg.build.magic_priority) >= 10
    assert len(cfg.build.artifact_priority) >= 10
    assert len(cfg.ui_regions.upgrade_cards) == 3
    assert len(cfg.vision.orb_hsv_ranges) >= 3


def test_vision_detects_enemies_and_orbs() -> None:
    cfg = BotConfig.load(CONFIG_PATH)
    vision = VisionAnalyzer(cfg)

    frame = _make_gameplay_frame(
        enemies=[(390, 600, 18), (410, 650, 20)],
        blue_orbs=[(140, 520), (160, 480)],
        gold_orbs=[(200, 450)],
    )
    analysis = vision.analyze(frame)

    assert analysis.state == GameState.PLAYING
    assert len(analysis.enemies) >= 2
    assert len(analysis.orbs) >= 3


def test_vision_detects_level_up_and_chest_modals() -> None:
    cfg = BotConfig.load(CONFIG_PATH)
    vision = VisionAnalyzer(cfg)

    lvl_frame = _make_level_up_frame(gold_banner=False)
    lvl_analysis = vision.analyze(lvl_frame)
    assert lvl_analysis.state == GameState.LEVEL_UP

    chest_frame = _make_level_up_frame(gold_banner=True)
    chest_analysis = vision.analyze(chest_frame)
    assert chest_analysis.state == GameState.CHEST_OR_ARTIFACT

    go_analysis = vision.analyze(lvl_frame, game_over_text="GAME OVER TIME 18:42")
    assert go_analysis.state == GameState.GAME_OVER


def test_navigator_steers_away_from_close_enemies() -> None:
    cfg = BotConfig.load(CONFIG_PATH)
    cfg.gameplay.movement_mode = "cv_only"
    nav = Navigator(cfg.gameplay)

    # Enemy directly to the right of player at (270, 600)
    analysis = FrameAnalysis(
        state=GameState.PLAYING,
        frame_size=(540, 1200),
        player_pos=(270.0, 600.0),
        enemies=[
            DetectedEntity(x=340.0, y=600.0, area=900.0, distance=70.0, weight=2.5),
            DetectedEntity(x=355.0, y=610.0, area=800.0, distance=85.0, weight=2.0),
        ],
        orbs=[],
    )
    decision = nav.compute_steering(analysis, elapsed_sec=0.0)
    assert decision.in_danger is True
    # Steering left means cos(angle) < -0.8
    assert math.cos(decision.angle_rad) < -0.8


def test_navigator_moves_toward_orbs_when_safe() -> None:
    cfg = BotConfig.load(CONFIG_PATH)
    cfg.gameplay.movement_mode = "cv_only"
    nav = Navigator(cfg.gameplay)

    # Mana orbs directly above player (negative y)
    analysis = FrameAnalysis(
        state=GameState.PLAYING,
        frame_size=(540, 1200),
        player_pos=(270.0, 600.0),
        enemies=[],
        orbs=[
            DetectedEntity(x=270.0, y=420.0, area=60.0, distance=180.0, weight=1.8),
            DetectedEntity(x=275.0, y=380.0, area=50.0, distance=220.0, weight=1.0),
        ],
    )
    decision = nav.compute_steering(analysis, elapsed_sec=0.0)
    assert decision.in_danger is False
    # Steering up means sin(angle) < -0.8
    assert math.sin(decision.angle_rad) < -0.8


def test_ocr_selector_respects_priority_fuzzy_and_avoid_list() -> None:
    cfg = BotConfig.load(CONFIG_PATH)
    vision = VisionAnalyzer(cfg)
    selector = OCRUpgradeSelector(cfg, vision)

    # "Electric Zone" is top priority in default config; "Cloaking" is in avoid_list
    choice = selector.score_card_texts(
        ["Cloaking Lv.2", "Arcane Ray Lv.1", "Electrc Zone Lv.3"],
        GameState.LEVEL_UP,
    )
    assert choice.card_index == 2
    assert "Electric Zone" in choice.reason

    # Artifact priority: "Gaia" beats "Clockwork"
    art_choice = selector.score_card_texts(
        ["Clockwork", "Gaia", "Unknown Relic"],
        GameState.CHEST_OR_ARTIFACT,
    )
    assert art_choice.card_index == 1
    assert "Gaia" in art_choice.reason

    # When only avoided + unknown exist, prefer non-avoided card
    avoid_choice = selector.score_card_texts(
        ["Cloaking", "Shield", "Mystery Skill"],
        GameState.LEVEL_UP,
    )
    assert avoid_choice.card_index == 2


def test_runner_step_executes_swipes_taps_and_debug_overlay(tmp_path: Path) -> None:
    cfg = BotConfig.load(CONFIG_PATH)
    cfg.automation.post_tap_delay_sec = 0.0
    cfg.automation.save_debug_frames = True
    cfg.automation.debug_frame_dir = str(tmp_path / "debug")
    cfg.automation.debug_save_every_n_frames = 1

    fake_adb = FakeADBController(cfg)
    bot = MagicSurvivalBot(cfg, fake_adb)

    # Step 1: Gameplay -> issues joystick swipe and saves debug overlay
    play_frame = _make_gameplay_frame(enemies=[(380, 600, 18)], blue_orbs=[(150, 500)])
    analysis, angle = bot.step(play_frame)
    assert analysis.state == GameState.PLAYING
    assert angle is not None
    assert len(fake_adb.swipes) == 1
    assert len(list((tmp_path / "debug").glob("*.png"))) == 1

    # Step 2: Level up -> taps chosen upgrade card
    lvl_frame = _make_level_up_frame(gold_banner=False)
    analysis2, angle2 = bot.step(lvl_frame)
    assert analysis2.state == GameState.LEVEL_UP
    assert angle2 is None
    assert bot.stats.upgrades_picked == 1
    assert len(fake_adb.taps) == 1


def test_calibration_grid_renders_same_shape() -> None:
    cfg = BotConfig.load(CONFIG_PATH)
    frame = _make_level_up_frame()
    annotated = render_calibration_grid(frame, cfg)
    assert annotated.shape == frame.shape
    assert not np.array_equal(annotated, frame)

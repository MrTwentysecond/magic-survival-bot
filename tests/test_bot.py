"""Automated tests for Magic Survival Android Bot v2 using synthetic frames."""

from __future__ import annotations

import math
from pathlib import Path
import struct
from typing import List, Tuple

import cv2
import numpy as np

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
    cv2.circle(frame, (width // 2, height // 2), 18, (230, 230, 235), -1)

    for ex, ey, er in enemies or []:
        cv2.circle(frame, (ex, ey), er, (35, 35, 220), -1)

    for ox, oy in blue_orbs or []:
        cv2.circle(frame, (ox, oy), 6, (255, 190, 20), -1)

    for gx, gy in gold_orbs or []:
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
    """In-memory mock ADB controller for testing runner state transitions and guards."""

    def __init__(self, config: BotConfig) -> None:
        super().__init__(config.adb, config.gameplay, dry_run=True)
        self.screen_size = (540, 1200)
        self.taps: List[Tuple[float, float]] = []
        self.swipes: List[float] = []
        self.releases: int = 0
        self.current_fg_package: str = config.adb.target_package

    def get_foreground_package(self) -> str:
        return self.current_fg_package

    def tap_norm(self, x_norm: float, y_norm: float) -> Tuple[int, int]:
        self.release_joystick()
        self.taps.append((x_norm, y_norm))
        return self.norm_to_px(x_norm, y_norm)

    def swipe_joystick(self, angle_rad: float, duration_ms: int | None = None) -> None:
        self._joystick_pressed = True
        self.swipes.append(angle_rad)

    def release_joystick(self) -> None:
        if self._joystick_pressed:
            self._joystick_pressed = False
            self.releases += 1


def test_config_loads_cleanly() -> None:
    cfg = BotConfig.load(CONFIG_PATH)
    assert cfg.adb.target_package == "com.vkslrzm.Zombie"
    assert cfg.adb.joystick_mode == "motionevent"
    assert cfg.adb.auto_launch_game is True
    assert cfg.adb.pause_when_outside_game is True
    assert cfg.adb.stop_when_return_to_termux is True
    assert cfg.gameplay.movement_mode == "hybrid"
    assert len(cfg.build.magic_priority) >= 10
    assert len(cfg.build.artifact_priority) >= 10
    assert len(cfg.ui_regions.upgrade_cards) == 3


def test_decode_raw_screencap_12_and_16_byte_headers() -> None:
    w, h = 16, 24
    rgba = np.zeros((h, w, 4), dtype=np.uint8)
    rgba[:, :, 0] = 200  # R
    rgba[:, :, 1] = 100  # G
    rgba[:, :, 2] = 50   # B
    rgba[:, :, 3] = 255  # A

    header12 = struct.pack("<III", w, h, 1)
    bgr12 = ADBController.decode_raw_screencap(header12 + rgba.tobytes())
    assert bgr12 is not None
    assert bgr12.shape == (h, w, 3)
    assert tuple(bgr12[0, 0]) == (50, 100, 200)

    header16 = struct.pack("<IIII", w, h, 1, 0)
    bgr16 = ADBController.decode_raw_screencap(header16 + rgba.tobytes())
    assert bgr16 is not None
    assert bgr16.shape == (h, w, 3)
    assert tuple(bgr16[0, 0]) == (50, 100, 200)


def test_vision_detects_enemies_and_orbs() -> None:
    cfg = BotConfig.load(CONFIG_PATH)
    vision = VisionAnalyzer(cfg)

    frame = _make_gameplay_frame(
        enemies=[(390, 560, 18), (410, 700, 20)],
        blue_orbs=[(140, 520), (160, 480)],
        gold_orbs=[(200, 450)],
    )
    analysis = vision.analyze(frame)

    assert analysis.state == GameState.PLAYING
    assert analysis.frame_size[0] == cfg.vision.analysis_width
    assert len(analysis.enemies) >= 2
    assert len(analysis.orbs) >= 3


def test_vision_detects_level_up_and_chest_modals() -> None:
    cfg = BotConfig.load(CONFIG_PATH)
    vision = VisionAnalyzer(cfg)

    lvl_frame = _make_level_up_frame(gold_banner=False)
    assert vision.analyze(lvl_frame).state == GameState.LEVEL_UP

    chest_frame = _make_level_up_frame(gold_banner=True)
    assert vision.analyze(chest_frame).state == GameState.CHEST_OR_ARTIFACT

    go_analysis = vision.analyze(lvl_frame, game_over_text="GAME OVER TIME 18:42")
    assert go_analysis.state == GameState.GAME_OVER


def test_navigator_steers_away_from_close_enemies() -> None:
    cfg = BotConfig.load(CONFIG_PATH)
    cfg.gameplay.movement_mode = "cv_only"
    nav = Navigator(cfg.gameplay)

    analysis = FrameAnalysis(
        state=GameState.PLAYING,
        frame_size=(360, 800),
        player_pos=(180.0, 400.0),
        enemies=[
            DetectedEntity(x=230.0, y=400.0, area=400.0, distance=50.0, weight=2.5),
            DetectedEntity(x=240.0, y=410.0, area=350.0, distance=61.0, weight=2.0),
        ],
        orbs=[],
    )
    decision = nav.compute_steering(analysis, elapsed_sec=0.0)
    assert decision.in_danger is True
    assert math.cos(decision.angle_rad) < -0.8


def test_navigator_moves_toward_orbs_when_safe() -> None:
    cfg = BotConfig.load(CONFIG_PATH)
    cfg.gameplay.movement_mode = "cv_only"
    nav = Navigator(cfg.gameplay)

    analysis = FrameAnalysis(
        state=GameState.PLAYING,
        frame_size=(360, 800),
        player_pos=(180.0, 400.0),
        enemies=[],
        orbs=[
            DetectedEntity(x=180.0, y=260.0, area=30.0, distance=140.0, weight=1.8),
            DetectedEntity(x=185.0, y=230.0, area=25.0, distance=170.0, weight=1.0),
        ],
    )
    decision = nav.compute_steering(analysis, elapsed_sec=0.0)
    assert decision.in_danger is False
    assert math.sin(decision.angle_rad) < -0.8


def test_ocr_selector_respects_priority_fuzzy_and_avoid_list() -> None:
    cfg = BotConfig.load(CONFIG_PATH)
    vision = VisionAnalyzer(cfg)
    selector = OCRUpgradeSelector(cfg, vision)

    choice = selector.score_card_texts(
        ["Cloaking Lv.2", "Arcane Ray Lv.1", "Electrc Zone Lv.3"],
        GameState.LEVEL_UP,
    )
    assert choice.card_index == 2
    assert "Electric Zone" in choice.reason

    art_choice = selector.score_card_texts(
        ["Clockwork", "Gaia", "Unknown Relic"],
        GameState.CHEST_OR_ARTIFACT,
    )
    assert art_choice.card_index == 1
    assert "Gaia" in art_choice.reason

    avoid_choice = selector.score_card_texts(
        ["Cloaking", "Shield", "Mystery Skill"],
        GameState.LEVEL_UP,
    )
    assert avoid_choice.card_index == 2


def test_foreground_guard_pauses_outside_game_and_stops_on_termux() -> None:
    cfg = BotConfig.load(CONFIG_PATH)
    cfg.adb.foreground_check_interval_sec = 0.0
    fake_adb = FakeADBController(cfg)
    bot = MagicSurvivalBot(cfg, fake_adb)

    # 1. Inside Magic Survival -> active
    fake_adb.current_fg_package = "com.vkslrzm.Zombie"
    assert bot.check_foreground_guard(now=1.0) == "active"

    # Simulate joystick currently held down
    fake_adb.swipe_joystick(0.5)
    assert fake_adb._joystick_pressed is True

    # 2. User presses Home -> immediately releases joystick & pauses
    fake_adb.current_fg_package = "com.miui.home"
    assert bot.check_foreground_guard(now=2.0) == "pause"
    assert fake_adb._joystick_pressed is False
    assert fake_adb.releases == 1

    # 3. User switches to Termux -> automatically triggers clean stop!
    fake_adb.current_fg_package = "com.termux"
    assert bot.check_foreground_guard(now=3.0) == "stop"


def test_runner_step_executes_swipes_taps_and_debug_overlay(tmp_path: Path) -> None:
    cfg = BotConfig.load(CONFIG_PATH)
    cfg.automation.post_tap_delay_sec = 0.0
    cfg.automation.save_debug_frames = True
    cfg.automation.debug_frame_dir = str(tmp_path / "debug")
    cfg.automation.debug_save_every_n_frames = 1

    fake_adb = FakeADBController(cfg)
    bot = MagicSurvivalBot(cfg, fake_adb)

    play_frame = _make_gameplay_frame(enemies=[(380, 600, 18)], blue_orbs=[(150, 500)])
    analysis, angle = bot.step(play_frame)
    assert analysis.state == GameState.PLAYING
    assert angle is not None
    assert len(fake_adb.swipes) == 1
    assert len(list((tmp_path / "debug").glob("*.png"))) == 1

    lvl_frame = _make_level_up_frame(gold_banner=False)
    analysis2, angle2 = bot.step(lvl_frame)
    assert analysis2.state == GameState.LEVEL_UP
    assert angle2 is None
    assert bot.stats.upgrades_picked == 1
    assert len(fake_adb.taps) == 1
    assert fake_adb.releases >= 1


def test_calibration_grid_renders_same_shape() -> None:
    cfg = BotConfig.load(CONFIG_PATH)
    frame = _make_level_up_frame()
    annotated = render_calibration_grid(frame, cfg)
    assert annotated.shape == frame.shape
    assert not np.array_equal(annotated, frame)


def test_ultimate_planner_detects_character_class_and_matching_ultimate() -> None:
    from bot.ultimate_planner import BUILTIN_ULTIMATE_RECIPES, UltimatePlanner

    assert len(BUILTIN_ULTIMATE_RECIPES) == 28

    planner = UltimatePlanner(enabled=True, configured_subject="auto", configured_class="auto")
    plan = planner.update_from_screen_text("TEST SUBJECT: Summoner | CLASS: Summoner")
    assert plan is not None
    assert plan.subject == "Summoner"
    assert plan.class_name == "Summoner"
    assert plan.target_ultimate is not None
    assert plan.target_ultimate.name == "Aura Blade"
    assert plan.target_ultimate.combination == "Telekinetic Sword"
    assert len(plan.available_ultimates) == 2  # Aura Blade + Valkyrie

    # Choosing second Ultimate option via preferred_ultimate
    planner_valk = UltimatePlanner(
        enabled=True,
        configured_subject="Summoner",
        configured_class="Summoner",
        preferred_ultimate="Valkyrie",
    )
    assert planner_valk.active_detection.target_ultimate is not None
    assert planner_valk.active_detection.target_ultimate.name == "Valkyrie"
    assert planner_valk.active_detection.target_ultimate.combination == "Mana Spear"

    # Jack O'Lantern works with ANY class -> Hallucination (Teleport)
    planner_jack = UltimatePlanner(
        enabled=True,
        configured_subject="Jack O'Lantern",
        configured_class="Wizard",
    )
    assert planner_jack.active_detection.target_ultimate is not None
    assert planner_jack.active_detection.target_ultimate.name == "Hallucination"

    # Mismatched Character + Class -> no Ultimate, clear warning message
    planner_mismatch = UltimatePlanner(
        enabled=True,
        configured_subject="Summoner",
        configured_class="Wizard",
    )
    assert planner_mismatch.active_detection.target_ultimate is None
    assert "tidak memiliki pasangan Ultimate" in planner_mismatch.active_detection.status_message


def test_ocr_selector_boosts_ultimate_skills_and_overrides_avoid_list() -> None:
    from bot.ultimate_planner import UltimatePlanner

    cfg = BotConfig.load(CONFIG_PATH)
    vision = VisionAnalyzer(cfg)

    # Summoner -> Aura Blade requires Spirit (Magic Blade) + Electric Shock (Chain Lightning)
    # Even though Electric Zone is #1 in default config.json, Spirit must win!
    planner_aura = UltimatePlanner(
        enabled=True,
        configured_subject="Summoner",
        configured_class="Summoner",
    )
    selector_aura = OCRUpgradeSelector(cfg, vision, ultimate_planner=planner_aura)
    choice = selector_aura.score_card_texts(
        ["Electric Zone Lv.1", "Magic Blade Lv.7", "Haste Lv.1"],
        GameState.LEVEL_UP,
    )
    assert choice.card_index == 1
    assert "Aura Blade" in choice.reason

    # Jack O'Lantern -> Hallucination requires Cloaking (which is in config.json avoid_list!)
    planner_jack = UltimatePlanner(
        enabled=True,
        configured_subject="Jack O'Lantern",
        configured_class="Shaman",
    )
    selector_jack = OCRUpgradeSelector(cfg, vision, ultimate_planner=planner_jack)
    choice_jack = selector_jack.score_card_texts(
        ["Electric Zone Lv.1", "Cloaking Lv.1", "Blizzard Lv.1"],
        GameState.LEVEL_UP,
    )
    assert choice_jack.card_index == 1
    assert "Hallucination" in choice_jack.reason


def test_vision_detects_ultimate_unlock_and_combination_ready_icon() -> None:
    cfg = BotConfig.load(CONFIG_PATH)
    vision = VisionAnalyzer(cfg)

    frame = _make_level_up_frame(gold_banner=False)
    assert vision.analyze(frame, banner_text="ULTIMATE ACQUIRED: AURA BLADE").state == GameState.ULTIMATE_UNLOCK
    assert vision.is_magic_combination_ready(frame) is False

    # Draw bright magenta glow at magic_combination_button
    h, w = frame.shape[:2]
    bx, by = cfg.ui_regions.magic_combination_button
    cv2.circle(frame, (int(bx * w), int(by * h)), 22, (200, 40, 255), -1)
    assert vision.is_magic_combination_ready(frame) is True


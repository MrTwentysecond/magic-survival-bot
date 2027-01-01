"""Configuration loader and validation for Magic Survival Bot."""

from __future__ import annotations

import json
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Dict, List, Tuple


@dataclass
class OrbHSVRange:
    name: str
    lower: Tuple[int, int, int]
    upper: Tuple[int, int, int]
    weight: float = 1.0


@dataclass
class ADBConfig:
    adb_path: str = "adb"
    device_serial: str = ""
    wireless_address: str = ""
    target_package: str = "com.vkslrzm.Zombie"
    auto_launch_game: bool = True
    pause_when_outside_game: bool = True
    stop_when_return_to_termux: bool = True
    use_raw_screencap: bool = True
    joystick_mode: str = "motionevent"  # motionevent | swipe
    capture_interval_sec: float = 0.04
    foreground_check_interval_sec: float = 0.45
    command_timeout_sec: float = 5.0


@dataclass
class GameplayConfig:
    movement_mode: str = "hybrid"  # hybrid | cv_only | kiting_only
    kiting_pattern: str = "circle"  # circle | figure8
    kiting_angular_speed_rad: float = 0.85
    kiting_blend_weight: float = 0.30
    player_center: Tuple[float, float] = (0.5, 0.5)
    joystick_anchor: Tuple[float, float] = (0.5, 0.84)
    joystick_radius_ratio: float = 0.15
    swipe_duration_ms: int = 220
    steering_smoothing: float = 0.65
    danger_radius_ratio: float = 0.28
    enemy_repulsion_weight: float = 3.2
    orb_attraction_weight: float = 1.25
    tap_jitter_px: int = 4


@dataclass
class VisionConfig:
    analysis_width: int = 360
    hud_top_mask_ratio: float = 0.12
    hud_bottom_mask_ratio: float = 0.06
    player_mask_radius_ratio: float = 0.085
    min_enemy_area_px: int = 120
    max_enemy_area_px: int = 18000
    enemy_brightness_delta: int = 26
    min_orb_area_px: int = 14
    max_orb_area_px: int = 900
    orb_hsv_ranges: List[OrbHSVRange] = field(default_factory=list)
    card_border_threshold: int = 95
    modal_dark_overlay_max_mean: int = 85


@dataclass
class BuildConfig:
    prefer_magic_combination: bool = True
    ocr_enabled: bool = True
    ocr_lang: str = "eng"
    fuzzy_match_cutoff: float = 0.58
    fallback_card_index: int = 0
    magic_priority: List[str] = field(default_factory=list)
    artifact_priority: List[str] = field(default_factory=list)
    avoid_list: List[str] = field(default_factory=list)


@dataclass
class UltimateConfig:
    enabled: bool = True
    auto_detect_from_screen: bool = True
    subject: str = "auto"
    class_name: str = "auto"
    preferred_ultimate: str = ""
    auto_prioritize_overmind_dem: bool = False
    auto_trigger_combination_button: bool = True
    custom_recipes: List[Dict[str, Any]] = field(default_factory=list)


@dataclass
class AutomationConfig:
    auto_pick_upgrade: bool = True
    auto_restart: bool = True
    post_tap_delay_sec: float = 0.55
    save_debug_frames: bool = False
    debug_frame_dir: str = "debug_frames"
    debug_save_every_n_frames: int = 10
    max_run_minutes: float = 0.0


@dataclass
class UIRegionsConfig:
    upgrade_cards: List[Tuple[float, float, float, float]] = field(default_factory=list)
    magic_combination_button: Tuple[float, float] = (0.76, 0.14)
    chest_confirm_button: Tuple[float, float] = (0.50, 0.84)
    ultimate_confirm_button: Tuple[float, float] = (0.50, 0.82)
    game_over_confirm_button: Tuple[float, float] = (0.50, 0.84)
    main_menu_start_button: Tuple[float, float] = (0.50, 0.82)
    pause_resume_button: Tuple[float, float] = (0.50, 0.48)
    status_banner_region: Tuple[float, float, float, float] = (0.12, 0.08, 0.88, 0.22)
    game_over_region: Tuple[float, float, float, float] = (0.15, 0.15, 0.85, 0.36)
    subject_class_ocr_region: Tuple[float, float, float, float] = (0.06, 0.10, 0.94, 0.78)


@dataclass
class BotConfig:
    adb: ADBConfig
    gameplay: GameplayConfig
    vision: VisionConfig
    build: BuildConfig
    ultimate: UltimateConfig
    automation: AutomationConfig
    ui_regions: UIRegionsConfig

    @classmethod
    def load(cls, path: str | Path) -> "BotConfig":
        config_path = Path(path)
        if not config_path.exists():
            raise FileNotFoundError(f"Config file tidak ditemukan: {config_path}")

        with config_path.open("r", encoding="utf-8") as fh:
            raw = json.load(fh)

        adb_raw = raw.get("adb", {})
        joystick_mode = str(adb_raw.get("joystick_mode", "motionevent"))
        if joystick_mode not in {"motionevent", "swipe"}:
            raise ValueError(
                f"adb.joystick_mode tidak valid: {joystick_mode!r}. "
                "Gunakan 'motionevent' atau 'swipe'."
            )
        adb = ADBConfig(
            adb_path=adb_raw.get("adb_path", "adb"),
            device_serial=adb_raw.get("device_serial", ""),
            wireless_address=adb_raw.get("wireless_address", ""),
            target_package=str(adb_raw.get("target_package", "com.vkslrzm.Zombie")),
            auto_launch_game=bool(adb_raw.get("auto_launch_game", True)),
            pause_when_outside_game=bool(adb_raw.get("pause_when_outside_game", True)),
            stop_when_return_to_termux=bool(adb_raw.get("stop_when_return_to_termux", True)),
            use_raw_screencap=bool(adb_raw.get("use_raw_screencap", True)),
            joystick_mode=joystick_mode,
            capture_interval_sec=float(adb_raw.get("capture_interval_sec", 0.04)),
            foreground_check_interval_sec=float(adb_raw.get("foreground_check_interval_sec", 0.45)),
            command_timeout_sec=float(adb_raw.get("command_timeout_sec", 5.0)),
        )

        gp_raw = raw.get("gameplay", {})
        movement_mode = gp_raw.get("movement_mode", "hybrid")
        if movement_mode not in {"hybrid", "cv_only", "kiting_only"}:
            raise ValueError(
                f"gameplay.movement_mode tidak valid: {movement_mode!r}. "
                "Gunakan 'hybrid', 'cv_only', atau 'kiting_only'."
            )
        gameplay = GameplayConfig(
            movement_mode=movement_mode,
            kiting_pattern=gp_raw.get("kiting_pattern", "circle"),
            kiting_angular_speed_rad=float(gp_raw.get("kiting_angular_speed_rad", 0.85)),
            kiting_blend_weight=float(gp_raw.get("kiting_blend_weight", 0.30)),
            player_center=tuple(gp_raw.get("player_center", [0.5, 0.5])),
            joystick_anchor=tuple(gp_raw.get("joystick_anchor", [0.5, 0.84])),
            joystick_radius_ratio=float(gp_raw.get("joystick_radius_ratio", 0.15)),
            swipe_duration_ms=int(gp_raw.get("swipe_duration_ms", 220)),
            steering_smoothing=float(gp_raw.get("steering_smoothing", 0.65)),
            danger_radius_ratio=float(gp_raw.get("danger_radius_ratio", 0.28)),
            enemy_repulsion_weight=float(gp_raw.get("enemy_repulsion_weight", 3.2)),
            orb_attraction_weight=float(gp_raw.get("orb_attraction_weight", 1.25)),
            tap_jitter_px=int(gp_raw.get("tap_jitter_px", 4)),
        )

        vis_raw = raw.get("vision", {})
        orb_ranges = [
            OrbHSVRange(
                name=item["name"],
                lower=tuple(int(v) for v in item["lower"]),
                upper=tuple(int(v) for v in item["upper"]),
                weight=float(item.get("weight", 1.0)),
            )
            for item in vis_raw.get("orb_hsv_ranges", [])
        ]
        vision = VisionConfig(
            analysis_width=int(vis_raw.get("analysis_width", 360)),
            hud_top_mask_ratio=float(vis_raw.get("hud_top_mask_ratio", 0.12)),
            hud_bottom_mask_ratio=float(vis_raw.get("hud_bottom_mask_ratio", 0.06)),
            player_mask_radius_ratio=float(vis_raw.get("player_mask_radius_ratio", 0.085)),
            min_enemy_area_px=int(vis_raw.get("min_enemy_area_px", 120)),
            max_enemy_area_px=int(vis_raw.get("max_enemy_area_px", 18000)),
            enemy_brightness_delta=int(vis_raw.get("enemy_brightness_delta", 26)),
            min_orb_area_px=int(vis_raw.get("min_orb_area_px", 14)),
            max_orb_area_px=int(vis_raw.get("max_orb_area_px", 900)),
            orb_hsv_ranges=orb_ranges,
            card_border_threshold=int(vis_raw.get("card_border_threshold", 95)),
            modal_dark_overlay_max_mean=int(vis_raw.get("modal_dark_overlay_max_mean", 85)),
        )

        build_raw = raw.get("build", {})
        build = BuildConfig(
            prefer_magic_combination=bool(build_raw.get("prefer_magic_combination", True)),
            ocr_enabled=bool(build_raw.get("ocr_enabled", True)),
            ocr_lang=str(build_raw.get("ocr_lang", "eng")),
            fuzzy_match_cutoff=float(build_raw.get("fuzzy_match_cutoff", 0.58)),
            fallback_card_index=int(build_raw.get("fallback_card_index", 0)),
            magic_priority=list(build_raw.get("magic_priority", [])),
            artifact_priority=list(build_raw.get("artifact_priority", [])),
            avoid_list=list(build_raw.get("avoid_list", [])),
        )

        ult_raw = raw.get("ultimate", {})
        ultimate = UltimateConfig(
            enabled=bool(ult_raw.get("enabled", True)),
            auto_detect_from_screen=bool(ult_raw.get("auto_detect_from_screen", True)),
            subject=str(ult_raw.get("subject", "auto")),
            class_name=str(ult_raw.get("class_name", "auto")),
            preferred_ultimate=str(ult_raw.get("preferred_ultimate", "")),
            auto_prioritize_overmind_dem=bool(ult_raw.get("auto_prioritize_overmind_dem", False)),
            auto_trigger_combination_button=bool(ult_raw.get("auto_trigger_combination_button", True)),
            custom_recipes=list(ult_raw.get("custom_recipes", [])),
        )

        auto_raw = raw.get("automation", {})
        automation = AutomationConfig(
            auto_pick_upgrade=bool(auto_raw.get("auto_pick_upgrade", True)),
            auto_restart=bool(auto_raw.get("auto_restart", True)),
            post_tap_delay_sec=float(auto_raw.get("post_tap_delay_sec", 0.55)),
            save_debug_frames=bool(auto_raw.get("save_debug_frames", False)),
            debug_frame_dir=str(auto_raw.get("debug_frame_dir", "debug_frames")),
            debug_save_every_n_frames=int(auto_raw.get("debug_save_every_n_frames", 10)),
            max_run_minutes=float(auto_raw.get("max_run_minutes", 0.0)),
        )

        ui_raw = raw.get("ui_regions", {})
        upgrade_cards = [
            tuple(float(v) for v in box)
            for box in ui_raw.get(
                "upgrade_cards",
                [
                    [0.10, 0.24, 0.90, 0.41],
                    [0.10, 0.43, 0.90, 0.60],
                    [0.10, 0.62, 0.90, 0.79],
                ],
            )
        ]
        ui_regions = UIRegionsConfig(
            upgrade_cards=upgrade_cards,
            magic_combination_button=tuple(ui_raw.get("magic_combination_button", [0.76, 0.14])),
            chest_confirm_button=tuple(ui_raw.get("chest_confirm_button", [0.50, 0.84])),
            ultimate_confirm_button=tuple(ui_raw.get("ultimate_confirm_button", [0.50, 0.82])),
            game_over_confirm_button=tuple(ui_raw.get("game_over_confirm_button", [0.50, 0.84])),
            main_menu_start_button=tuple(ui_raw.get("main_menu_start_button", [0.50, 0.82])),
            pause_resume_button=tuple(ui_raw.get("pause_resume_button", [0.50, 0.48])),
            status_banner_region=tuple(ui_raw.get("status_banner_region", [0.12, 0.08, 0.88, 0.22])),
            game_over_region=tuple(ui_raw.get("game_over_region", [0.15, 0.15, 0.85, 0.36])),
            subject_class_ocr_region=tuple(ui_raw.get("subject_class_ocr_region", [0.06, 0.10, 0.94, 0.78])),
        )

        return cls(
            adb=adb,
            gameplay=gameplay,
            vision=vision,
            build=build,
            ultimate=ultimate,
            automation=automation,
            ui_regions=ui_regions,
        )

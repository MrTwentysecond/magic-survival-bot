"""Real-time OpenCV computer vision detector for Magic Survival."""

from __future__ import annotations

from dataclasses import dataclass, field
from enum import Enum
import math
from typing import List, Optional, Tuple

import cv2
import numpy as np

from bot.config import BotConfig


class GameState(str, Enum):
    PLAYING = "PLAYING"
    LEVEL_UP = "LEVEL_UP"
    CHEST_OR_ARTIFACT = "CHEST_OR_ARTIFACT"
    ULTIMATE_UNLOCK = "ULTIMATE_UNLOCK"
    GAME_OVER = "GAME_OVER"
    MAIN_MENU = "MAIN_MENU"
    UNKNOWN = "UNKNOWN"


@dataclass
class DetectedEntity:
    x: float  # pixel x (in analysis frame coordinates)
    y: float  # pixel y (in analysis frame coordinates)
    area: float
    distance: float  # pixel distance from player center
    weight: float = 1.0
    label: str = ""


@dataclass
class FrameAnalysis:
    state: GameState
    frame_size: Tuple[int, int]  # (width, height) of analysis frame
    player_pos: Tuple[float, float]
    enemies: List[DetectedEntity] = field(default_factory=list)
    orbs: List[DetectedEntity] = field(default_factory=list)
    card_scores: List[float] = field(default_factory=list)
    banner_text: str = ""


class VisionAnalyzer:
    """Analyzes Magic Survival screenshots for UI states, enemies, and mana orbs."""

    REFERENCE_WIDTH = 540.0

    def __init__(self, config: BotConfig) -> None:
        self.config = config
        self._cached_mask_shape: Optional[Tuple[int, int]] = None
        self._cached_playfield_mask: Optional[np.ndarray] = None

    def _prepare_frame(self, frame: np.ndarray) -> np.ndarray:
        """Downscale large phone screenshots to `analysis_width` for 10x+ faster OpenCV."""
        target_w = self.config.vision.analysis_width
        h, w = frame.shape[:2]
        if target_w > 0 and w > target_w:
            scale = target_w / float(w)
            new_h = max(1, int(round(h * scale)))
            return cv2.resize(frame, (target_w, new_h), interpolation=cv2.INTER_AREA)
        return frame

    def _area_scale(self, width: int) -> float:
        """Scale configured pixel-area thresholds proportionally to the analysis frame width."""
        ratio = float(width) / self.REFERENCE_WIDTH
        return max(0.15, ratio * ratio)

    def crop_norm(
        self, frame: np.ndarray, box: Tuple[float, float, float, float]
    ) -> np.ndarray:
        """Crop a normalized (x1, y1, x2, y2) region from `frame`."""
        h, w = frame.shape[:2]
        x1 = max(0, min(w - 1, int(box[0] * w)))
        y1 = max(0, min(h - 1, int(box[1] * h)))
        x2 = max(x1 + 1, min(w, int(box[2] * w)))
        y2 = max(y1 + 1, min(h, int(box[3] * h)))
        return frame[y1:y2, x1:x2]

    def is_magic_combination_ready(self, frame: np.ndarray) -> bool:
        """
        Check if the top-right Magic Combination star/pentagram icon on the Level Up
        screen is brightly lit/highlighted (pink/magenta/gold active indicator).
        """
        bx, by = self.config.ui_regions.magic_combination_button
        box = (max(0.0, bx - 0.06), max(0.0, by - 0.04), min(1.0, bx + 0.06), min(1.0, by + 0.04))
        roi = self.crop_norm(frame, box)
        if roi.size == 0:
            return False
        hsv = cv2.cvtColor(roi, cv2.COLOR_BGR2HSV)
        # Active Magic Combination icon glows vivid pink/magenta/red or gold
        pink_red = cv2.bitwise_or(
            cv2.inRange(hsv, np.array([135, 110, 140]), np.array([180, 255, 255])),
            cv2.inRange(hsv, np.array([0, 110, 140]), np.array([15, 255, 255])),
        )
        gold = cv2.inRange(hsv, np.array([16, 120, 150]), np.array([38, 255, 255]))
        glow_mask = cv2.bitwise_or(pink_red, gold)
        return float(np.mean(glow_mask > 0)) >= 0.08

    def _card_border_strength(self, gray: np.ndarray, box: Tuple[float, float, float, float]) -> float:
        """Measure rectangular border strength of a candidate upgrade card."""
        roi = self.crop_norm(gray, box)
        rh, rw = roi.shape[:2]
        if rh < 12 or rw < 12:
            return 0.0

        border_px = max(2, min(6, int(min(rh, rw) * 0.04)))
        top = roi[:border_px, :]
        bottom = roi[-border_px:, :]
        left = roi[:, :border_px]
        right = roi[:, -border_px:]
        inner = roi[border_px * 2 : -border_px * 2, border_px * 2 : -border_px * 2]
        if inner.size == 0:
            return 0.0

        border_mean = float(
            np.mean([np.mean(top), np.mean(bottom), np.mean(left), np.mean(right)])
        )
        inner_mean = float(np.mean(inner))
        edges = cv2.Canny(roi, 60, 150)
        edge_border_density = float(
            np.mean(
                [
                    np.mean(edges[: border_px * 2, :] > 0),
                    np.mean(edges[-border_px * 2 :, :] > 0),
                    np.mean(edges[:, : border_px * 2] > 0),
                    np.mean(edges[:, -border_px * 2 :] > 0),
                ]
            )
        )
        contrast = max(0.0, border_mean - inner_mean)
        return border_mean * 0.55 + contrast * 0.8 + edge_border_density * 90.0

    def detect_state(
        self, frame: np.ndarray, banner_text: str = "", game_over_text: str = ""
    ) -> Tuple[GameState, List[float]]:
        """Classify current Magic Survival screen state."""
        gray = cv2.cvtColor(frame, cv2.COLOR_BGR2GRAY)
        ui = self.config.ui_regions
        vis = self.config.vision

        banner_upper = banner_text.upper()
        go_upper = game_over_text.upper()

        if "ULTIMATE" in banner_upper or "ULTIMATE" in go_upper:
            return GameState.ULTIMATE_UNLOCK, []

        if any(k in go_upper or k in banner_upper for k in ("GAME OVER", "RESULT", "RETRY")):
            return GameState.GAME_OVER, []

        if any(k in banner_upper for k in ("ARTIFACT", "TREASURE", "CHEST", "RELIC", "MERCHANT")):
            scores = [self._card_border_strength(gray, box) for box in ui.upgrade_cards]
            return GameState.CHEST_OR_ARTIFACT, scores

        if any(k in banner_upper for k in ("LEVEL UP", "MAGIC COMBINATION", "CHOOSE", "COMBINATION", "SPECIAL")):
            scores = [self._card_border_strength(gray, box) for box in ui.upgrade_cards]
            return GameState.LEVEL_UP, scores

        if any(k in banner_upper or k in go_upper for k in ("START", "MAGIC SURVIVAL", "PLAY", "TEST SUBJECT", "CLASS")):
            return GameState.MAIN_MENU, []

        # Visual fallback (works even without OCR): check stacked upgrade card borders
        card_scores = [self._card_border_strength(gray, box) for box in ui.upgrade_cards]
        strong_cards = sum(1 for s in card_scores if s >= vis.card_border_threshold)
        if strong_cards >= 2:
            banner_roi = self.crop_norm(frame, ui.status_banner_region)
            hsv_banner = cv2.cvtColor(banner_roi, cv2.COLOR_BGR2HSV)
            gold_mask = cv2.inRange(hsv_banner, (15, 100, 120), (38, 255, 255))
            if float(np.mean(gold_mask > 0)) > 0.045:
                return GameState.CHEST_OR_ARTIFACT, card_scores
            return GameState.LEVEL_UP, card_scores

        h, w = gray.shape[:2]
        arena_mean = float(np.mean(gray[int(h * 0.25) : int(h * 0.75), int(w * 0.1) : int(w * 0.9)]))
        confirm_roi = self.crop_norm(gray, (0.28, 0.80, 0.72, 0.89))
        confirm_edges = float(np.mean(cv2.Canny(confirm_roi, 60, 150) > 0))
        if arena_mean < 32.0 and confirm_edges > 0.075 and float(np.mean(confirm_roi)) > 48.0:
            return GameState.GAME_OVER, card_scores

        return GameState.PLAYING, card_scores

    def _build_playfield_mask(self, width: int, height: int) -> np.ndarray:
        """Mask out HUD margins and the centered player sprite (cached per resolution)."""
        if self._cached_mask_shape == (width, height) and self._cached_playfield_mask is not None:
            return self._cached_playfield_mask

        vis = self.config.vision
        gp = self.config.gameplay
        mask = np.full((height, width), 255, dtype=np.uint8)

        top_cut = int(height * vis.hud_top_mask_ratio)
        bottom_cut = int(height * (1.0 - vis.hud_bottom_mask_ratio))
        mask[:top_cut, :] = 0
        mask[bottom_cut:, :] = 0

        px = int(gp.player_center[0] * width)
        py = int(gp.player_center[1] * height)
        pr = int(min(width, height) * vis.player_mask_radius_ratio)
        cv2.circle(mask, (px, py), pr, 0, -1)

        self._cached_mask_shape = (width, height)
        self._cached_playfield_mask = mask
        return mask

    def detect_orbs(
        self, frame: np.ndarray, hsv: np.ndarray, playfield_mask: np.ndarray
    ) -> Tuple[List[DetectedEntity], np.ndarray]:
        """Detect glowing mana orbs, runes, and chests using configured HSV ranges."""
        h, w = frame.shape[:2]
        px = self.config.gameplay.player_center[0] * w
        py = self.config.gameplay.player_center[1] * h
        vis = self.config.vision
        area_scale = self._area_scale(w)
        min_orb = max(4.0, vis.min_orb_area_px * area_scale)
        max_orb = max(min_orb + 10.0, vis.max_orb_area_px * area_scale)

        combined_orb_mask = np.zeros((h, w), dtype=np.uint8)
        orbs: List[DetectedEntity] = []
        kernel = cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (3, 3))

        for orb_range in vis.orb_hsv_ranges:
            lower = np.array(orb_range.lower, dtype=np.uint8)
            upper = np.array(orb_range.upper, dtype=np.uint8)
            mask = cv2.inRange(hsv, lower, upper)
            mask = cv2.bitwise_and(mask, playfield_mask)
            mask = cv2.morphologyEx(mask, cv2.MORPH_OPEN, kernel)
            combined_orb_mask = cv2.bitwise_or(combined_orb_mask, mask)

            contours, _ = cv2.findContours(mask, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
            for cnt in contours:
                area = cv2.contourArea(cnt)
                if area < min_orb or area > max_orb:
                    continue
                m = cv2.moments(cnt)
                if m["m00"] <= 0:
                    continue
                cx = m["m10"] / m["m00"]
                cy = m["m01"] / m["m00"]
                dist = math.hypot(cx - px, cy - py)
                orbs.append(
                    DetectedEntity(
                        x=cx,
                        y=cy,
                        area=area,
                        distance=dist,
                        weight=orb_range.weight,
                        label=orb_range.name,
                    )
                )

        return orbs, combined_orb_mask

    def detect_enemies(
        self,
        frame: np.ndarray,
        hsv: np.ndarray,
        playfield_mask: np.ndarray,
        orb_mask: np.ndarray,
    ) -> List[DetectedEntity]:
        """
        Detect Magic Survival enemy clusters (dark black silhouettes and/or vivid
        red/crimson glowing cores) while ignoring bright spell lines (e.g., Magic
        Circle, Spirit, Arcane Ray), mana orbs, and HUD regions.
        """
        h, w = frame.shape[:2]
        px = self.config.gameplay.player_center[0] * w
        py = self.config.gameplay.player_center[1] * h
        vis = self.config.vision
        area_scale = self._area_scale(w)
        min_enemy = max(28.0, vis.min_enemy_area_px * area_scale)
        max_enemy = max(min_enemy + 100.0, vis.max_enemy_area_px * area_scale)

        val = hsv[:, :, 2]

        # 1. Vivid red/crimson enemy cores & elite red skull markers
        red_low = cv2.inRange(hsv, np.array([0, 115, 85]), np.array([10, 255, 255]))
        red_high = cv2.inRange(hsv, np.array([170, 115, 85]), np.array([180, 255, 255]))
        red_mask = cv2.bitwise_or(red_low, red_high)

        # 2. Dark enemy silhouettes (strictly darker than surrounding floor)
        blurred_v = cv2.GaussianBlur(val, (5, 5), 0)
        bg_blur_k = max(21, (min(w, h) // 12) | 1)
        background_v = cv2.GaussianBlur(blurred_v, (bg_blur_k, bg_blur_k), 0)
        darker_than_bg = cv2.subtract(background_v, blurred_v)
        _, dark_delta_mask = cv2.threshold(
            darker_than_bg, max(22, vis.enemy_brightness_delta), 255, cv2.THRESH_BINARY
        )
        _, absolute_dark_mask = cv2.threshold(blurred_v, 36, 255, cv2.THRESH_BINARY_INV)
        dark_enemy_mask = cv2.bitwise_and(dark_delta_mask, absolute_dark_mask)

        enemy_mask = cv2.bitwise_or(red_mask, dark_enemy_mask)
        enemy_mask = cv2.bitwise_and(enemy_mask, playfield_mask)

        dilated_orbs = cv2.dilate(
            orb_mask, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (5, 5))
        )
        enemy_mask = cv2.bitwise_and(enemy_mask, cv2.bitwise_not(dilated_orbs))

        open_k = cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (3, 3))
        close_k = cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (7, 7))
        enemy_mask = cv2.morphologyEx(enemy_mask, cv2.MORPH_OPEN, open_k)
        enemy_mask = cv2.morphologyEx(enemy_mask, cv2.MORPH_CLOSE, close_k)

        contours, _ = cv2.findContours(
            enemy_mask, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE
        )

        enemies: List[DetectedEntity] = []
        for cnt in contours:
            area = cv2.contourArea(cnt)
            if area < min_enemy or area > max_enemy:
                continue
            m = cv2.moments(cnt)
            if m["m00"] <= 0:
                continue
            cx = m["m10"] / m["m00"]
            cy = m["m01"] / m["m00"]
            dist = math.hypot(cx - px, cy - py)
            threat_weight = max(1.0, math.sqrt(area / max(1.0, min_enemy)))
            enemies.append(
                DetectedEntity(
                    x=cx,
                    y=cy,
                    area=area,
                    distance=dist,
                    weight=threat_weight,
                    label="enemy",
                )
            )

        return enemies

    def analyze(
        self, frame: np.ndarray, banner_text: str = "", game_over_text: str = ""
    ) -> FrameAnalysis:
        """Run fast downscaled state detection and (when PLAYING) enemy + mana orb detection."""
        work = self._prepare_frame(frame)
        h, w = work.shape[:2]
        px = self.config.gameplay.player_center[0] * w
        py = self.config.gameplay.player_center[1] * h

        state, card_scores = self.detect_state(
            work, banner_text=banner_text, game_over_text=game_over_text
        )
        analysis = FrameAnalysis(
            state=state,
            frame_size=(w, h),
            player_pos=(px, py),
            card_scores=card_scores,
            banner_text=banner_text,
        )

        if state == GameState.PLAYING:
            playfield_mask = self._build_playfield_mask(w, h)
            hsv = cv2.cvtColor(work, cv2.COLOR_BGR2HSV)
            orbs, orb_mask = self.detect_orbs(work, hsv, playfield_mask)
            enemies = self.detect_enemies(work, hsv, playfield_mask, orb_mask)
            analysis.orbs = orbs
            analysis.enemies = enemies

        return analysis

    def render_debug_overlay(
        self,
        frame: np.ndarray,
        analysis: FrameAnalysis,
        steer_angle: Optional[float] = None,
    ) -> np.ndarray:
        """Draw detected enemies, orbs, danger radius, and steering arrow on a copy of frame."""
        canvas = self._prepare_frame(frame).copy()
        w, h = analysis.frame_size
        px, py = int(analysis.player_pos[0]), int(analysis.player_pos[1])
        danger_r = int(min(w, h) * self.config.gameplay.danger_radius_ratio)

        cv2.circle(canvas, (px, py), danger_r, (0, 165, 255), 2)
        cv2.circle(canvas, (px, py), 6, (255, 255, 255), -1)

        for orb in analysis.orbs:
            cv2.circle(canvas, (int(orb.x), int(orb.y)), 6, (255, 255, 0), 2)

        for enemy in analysis.enemies:
            r = max(8, int(math.sqrt(enemy.area / math.pi)))
            cv2.circle(canvas, (int(enemy.x), int(enemy.y)), r, (0, 0, 255), 2)

        if steer_angle is not None:
            arrow_len = int(min(w, h) * 0.16)
            ex = int(px + math.cos(steer_angle) * arrow_len)
            ey = int(py + math.sin(steer_angle) * arrow_len)
            cv2.arrowedLine(canvas, (px, py), (ex, ey), (0, 255, 0), 3, tipLength=0.3)

        if analysis.state in {GameState.LEVEL_UP, GameState.CHEST_OR_ARTIFACT}:
            for idx, box in enumerate(self.config.ui_regions.upgrade_cards):
                x1, y1, x2, y2 = (
                    int(box[0] * w),
                    int(box[1] * h),
                    int(box[2] * w),
                    int(box[3] * h),
                )
                cv2.rectangle(canvas, (x1, y1), (x2, y2), (255, 200, 0), 2)
                cv2.putText(
                    canvas,
                    f"Card {idx}",
                    (x1 + 6, y1 + 22),
                    cv2.FONT_HERSHEY_SIMPLEX,
                    0.55,
                    (255, 200, 0),
                    2,
                )

        hud_text = (
            f"{analysis.state.value} | E:{len(analysis.enemies)} O:{len(analysis.orbs)}"
        )
        cv2.rectangle(canvas, (0, 0), (w, 34), (0, 0, 0), -1)
        cv2.putText(
            canvas,
            hud_text,
            (8, 24),
            cv2.FONT_HERSHEY_SIMPLEX,
            0.58,
            (0, 255, 180),
            2,
        )
        return canvas

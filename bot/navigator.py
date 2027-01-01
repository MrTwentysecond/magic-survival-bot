"""Hybrid potential-field + kiting steering navigator for Magic Survival."""

from __future__ import annotations

from dataclasses import dataclass
import math
import time
from typing import Optional

from bot.config import GameplayConfig
from bot.vision import FrameAnalysis


@dataclass
class SteeringDecision:
    angle_rad: float
    repulsion_magnitude: float
    attraction_magnitude: float
    in_danger: bool
    mode_used: str


class Navigator:
    """Computes smooth evasion and mana-orb collection steering angles."""

    def __init__(self, config: GameplayConfig) -> None:
        self.config = config
        self._start_time = time.monotonic()
        self._last_angle: Optional[float] = None

    def _kiting_vector(self, elapsed_sec: float) -> tuple[float, float]:
        """Return unit vector along configured kiting trajectory."""
        omega = self.config.kiting_angular_speed_rad
        t = elapsed_sec * omega
        if self.config.kiting_pattern == "figure8":
            # Derivative of Lissajous figure-8: x = sin(t), y = sin(2t)
            dx = math.cos(t)
            dy = 2.0 * math.cos(2.0 * t)
            mag = math.hypot(dx, dy) or 1.0
            return dx / mag, dy / mag

        # Default: smooth circular kiting
        return math.cos(t), math.sin(t)

    def _smooth_angle(self, target_angle: float) -> float:
        """Apply circular exponential moving average to prevent rapid jitter."""
        if self._last_angle is None:
            self._last_angle = target_angle
            return target_angle

        alpha = max(0.05, min(1.0, self.config.steering_smoothing))
        # Shortest angular difference in [-pi, pi]
        diff = math.atan2(
            math.sin(target_angle - self._last_angle),
            math.cos(target_angle - self._last_angle),
        )
        smoothed = self._last_angle + alpha * diff
        smoothed = math.atan2(math.sin(smoothed), math.cos(smoothed))
        self._last_angle = smoothed
        return smoothed

    def compute_steering(
        self,
        analysis: FrameAnalysis,
        elapsed_sec: Optional[float] = None,
    ) -> SteeringDecision:
        """Compute optimal steering angle from enemy clusters, mana orbs, and kiting pattern."""
        elapsed = (time.monotonic() - self._start_time) if elapsed_sec is None else elapsed_sec
        w, h = analysis.frame_size
        min_dim = float(max(1, min(w, h)))
        px, py = analysis.player_pos
        danger_radius = min_dim * self.config.danger_radius_ratio

        kx, ky = self._kiting_vector(elapsed)

        if self.config.movement_mode == "kiting_only":
            angle = self._smooth_angle(math.atan2(ky, kx))
            return SteeringDecision(
                angle_rad=angle,
                repulsion_magnitude=0.0,
                attraction_magnitude=0.0,
                in_danger=False,
                mode_used="kiting_only",
            )

        # 1. Enemy repulsion force (inverse-square decay + extra boost inside danger radius)
        rep_x = 0.0
        rep_y = 0.0
        in_danger = False

        for enemy in analysis.enemies:
            dx = px - enemy.x
            dy = py - enemy.y
            dist = max(12.0, math.hypot(dx, dy))
            norm_dist = dist / min_dim

            force = enemy.weight / (norm_dist * norm_dist + 0.015)
            if dist <= danger_radius:
                in_danger = True
                force *= 2.5

            rep_x += (dx / dist) * force
            rep_y += (dy / dist) * force

        rep_mag = math.hypot(rep_x, rep_y)
        if rep_mag > 0:
            # Soft-cap repulsion vector so extreme clusters don't break blending completely
            scale = min(rep_mag, 12.0) / rep_mag
            rep_x *= scale
            rep_y *= scale
            rep_mag = math.hypot(rep_x, rep_y)

        # 2. Mana orb / chest attraction force (reduced when actively escaping immediate danger)
        att_x = 0.0
        att_y = 0.0
        for orb in analysis.orbs:
            dx = orb.x - px
            dy = orb.y - py
            dist = max(12.0, math.hypot(dx, dy))
            norm_dist = dist / min_dim
            # Slightly prefer closer orbs & higher-tier golden/pink orbs
            pull = orb.weight / (norm_dist + 0.12)
            att_x += (dx / dist) * pull
            att_y += (dy / dist) * pull

        att_mag = math.hypot(att_x, att_y)
        if att_mag > 0:
            scale = min(att_mag, 6.0) / att_mag
            att_x *= scale
            att_y *= scale
            att_mag = math.hypot(att_x, att_y)

        danger_orb_damp = 0.25 if in_danger else 1.0
        vx = (
            rep_x * self.config.enemy_repulsion_weight
            + att_x * self.config.orb_attraction_weight * danger_orb_damp
        )
        vy = (
            rep_y * self.config.enemy_repulsion_weight
            + att_y * self.config.orb_attraction_weight * danger_orb_damp
        )

        # 3. Blend with kiting vector in hybrid mode (or fallback if no entities detected)
        if self.config.movement_mode == "hybrid":
            kite_w = self.config.kiting_blend_weight * (0.4 if in_danger else 1.0)
            vx += kx * kite_w
            vy += ky * kite_w
        elif math.hypot(vx, vy) < 1e-4:
            vx, vy = kx, ky

        raw_angle = math.atan2(vy, vx)
        # Respond faster when immediate enemies enter danger radius
        if in_danger:
            prev = self._last_angle
            if prev is None:
                final_angle = raw_angle
            else:
                diff = math.atan2(math.sin(raw_angle - prev), math.cos(raw_angle - prev))
                final_angle = math.atan2(
                    math.sin(prev + 0.78 * diff),
                    math.cos(prev + 0.78 * diff),
                )
            self._last_angle = final_angle
        else:
            final_angle = self._smooth_angle(raw_angle)

        return SteeringDecision(
            angle_rad=final_angle,
            repulsion_magnitude=rep_mag,
            attraction_magnitude=att_mag,
            in_danger=in_danger,
            mode_used=self.config.movement_mode,
        )

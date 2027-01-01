"""Android ADB controller for screen capture, taps, and smooth joystick swipes."""

from __future__ import annotations

import logging
import math
import random
import re
import subprocess
import threading
from typing import Optional, Tuple

import cv2
import numpy as np

from bot.config import ADBConfig, GameplayConfig

logger = logging.getLogger(__name__)


class ADBError(RuntimeError):
    """Raised when an ADB command fails or no Android device is connected."""


class ADBController:
    """Controls an Android phone over USB or Wireless Debugging via ADB."""

    def __init__(
        self,
        adb_config: ADBConfig,
        gameplay_config: GameplayConfig,
        dry_run: bool = False,
    ) -> None:
        self.adb_config = adb_config
        self.gameplay_config = gameplay_config
        self.dry_run = dry_run
        self.serial: str = adb_config.device_serial.strip()
        self.screen_size: Tuple[int, int] = (1080, 2400)

        self._swipe_lock = threading.Lock()
        self._swipe_thread: Optional[threading.Thread] = None

    def _base_cmd(self) -> list[str]:
        cmd = [self.adb_config.adb_path]
        if self.serial:
            cmd.extend(["-s", self.serial])
        return cmd

    def _run(self, args: list[str], binary: bool = False) -> subprocess.CompletedProcess:
        cmd = self._base_cmd() + args
        try:
            result = subprocess.run(
                cmd,
                capture_output=True,
                timeout=self.adb_config.command_timeout_sec,
                check=False,
            )
        except FileNotFoundError as exc:
            raise ADBError(
                f"Binary ADB tidak ditemukan di '{self.adb_config.adb_path}'. "
                "Pastikan Android platform-tools terpasang dan ada di PATH."
            ) from exc
        except subprocess.TimeoutExpired as exc:
            raise ADBError(f"Perintah ADB timeout: {' '.join(cmd)}") from exc

        if result.returncode != 0:
            err = result.stderr.decode("utf-8", errors="replace").strip()
            raise ADBError(f"ADB gagal ({result.returncode}): {err or 'unknown error'}")
        return result

    def connect(self) -> str:
        """Connect to wireless ADB if configured, auto-detect device, and query resolution."""
        if self.adb_config.wireless_address.strip():
            addr = self.adb_config.wireless_address.strip()
            logger.info("Menghubungkan ADB wireless ke %s...", addr)
            subprocess.run(
                [self.adb_config.adb_path, "connect", addr],
                capture_output=True,
                timeout=self.adb_config.command_timeout_sec,
                check=False,
            )
            if not self.serial:
                self.serial = addr

        if not self.serial:
            self.serial = self.detect_first_device()

        self.screen_size = self.query_screen_size()
        logger.info(
            "Terhubung ke Android [%s] dengan resolusi %dx%d",
            self.serial,
            self.screen_size[0],
            self.screen_size[1],
        )
        return self.serial

    def detect_first_device(self) -> str:
        """Find the first ready Android device from `adb devices`."""
        res = subprocess.run(
            [self.adb_config.adb_path, "devices"],
            capture_output=True,
            timeout=self.adb_config.command_timeout_sec,
            check=False,
        )
        if res.returncode != 0:
            raise ADBError("Gagal menjalankan `adb devices`.")

        lines = res.stdout.decode("utf-8", errors="replace").splitlines()
        for line in lines[1:]:
            parts = line.strip().split()
            if len(parts) >= 2 and parts[1] == "device":
                return parts[0]

        raise ADBError(
            "Tidak ada HP Android yang terdeteksi oleh ADB. "
            "Aktifkan USB Debugging / Wireless Debugging dan izinkan komputer di layar HP."
        )

    def query_screen_size(self) -> Tuple[int, int]:
        """Return (width, height) of the Android screen."""
        res = self._run(["shell", "wm", "size"])
        text = res.stdout.decode("utf-8", errors="replace")
        # Prefer Override size if present, otherwise Physical size
        matches = re.findall(r"(\d+)x(\d+)", text)
        if matches:
            w, h = matches[-1]
            return int(w), int(h)
        return self.screen_size

    def capture_frame(self) -> np.ndarray:
        """Capture current Android screen directly into an OpenCV BGR image."""
        res = self._run(["exec-out", "screencap", "-p"], binary=True)
        raw = np.frombuffer(res.stdout, dtype=np.uint8)
        frame = cv2.imdecode(raw, cv2.IMREAD_COLOR)
        if frame is None:
            raise ADBError("Gagal mendekode tangkapan layar PNG dari ADB screencap.")
        h, w = frame.shape[:2]
        self.screen_size = (w, h)
        return frame

    def norm_to_px(self, x_norm: float, y_norm: float) -> Tuple[int, int]:
        """Convert normalized (0.0..1.0) coordinates to integer screen pixels."""
        w, h = self.screen_size
        x = int(max(0, min(w - 1, round(x_norm * w))))
        y = int(max(0, min(h - 1, round(y_norm * h))))
        return x, y

    def tap_norm(self, x_norm: float, y_norm: float) -> Tuple[int, int]:
        """Tap normalized screen coordinates with optional small pixel jitter."""
        x, y = self.norm_to_px(x_norm, y_norm)
        jitter = self.gameplay_config.tap_jitter_px
        if jitter > 0:
            x = max(0, min(self.screen_size[0] - 1, x + random.randint(-jitter, jitter)))
            y = max(0, min(self.screen_size[1] - 1, y + random.randint(-jitter, jitter)))

        if self.dry_run:
            logger.info("[DRY-RUN] tap (%d, %d) [norm=(%.3f, %.3f)]", x, y, x_norm, y_norm)
            return x, y

        self.wait_swipe_idle()
        self._run(["shell", "input", "tap", str(x), str(y)])
        return x, y

    def swipe_joystick(self, angle_rad: float, duration_ms: Optional[int] = None) -> None:
        """
        Issue a non-blocking virtual joystick swipe along `angle_rad`.

        If a previous swipe is still active, the new request is skipped so ADB input
        commands never queue up and cause lag.
        """
        w, h = self.screen_size
        ax, ay = self.norm_to_px(*self.gameplay_config.joystick_anchor)
        radius = int(min(w, h) * self.gameplay_config.joystick_radius_ratio)
        tx = int(max(10, min(w - 10, round(ax + math.cos(angle_rad) * radius))))
        ty = int(max(10, min(h - 10, round(ay + math.sin(angle_rad) * radius))))
        dur = duration_ms if duration_ms is not None else self.gameplay_config.swipe_duration_ms

        if self.dry_run:
            logger.debug(
                "[DRY-RUN] swipe (%d,%d)->(%d,%d) %dms (%.1f deg)",
                ax,
                ay,
                tx,
                ty,
                dur,
                math.degrees(angle_rad),
            )
            return

        with self._swipe_lock:
            if self._swipe_thread is not None and self._swipe_thread.is_alive():
                return

            def _worker() -> None:
                try:
                    self._run(
                        ["shell", "input", "swipe", str(ax), str(ay), str(tx), str(ty), str(dur)]
                    )
                except ADBError as exc:
                    logger.warning("Swipe joystick gagal: %s", exc)

            self._swipe_thread = threading.Thread(target=_worker, daemon=True)
            self._swipe_thread.start()

    def wait_swipe_idle(self) -> None:
        """Wait for any in-flight swipe command to finish before tapping UI buttons."""
        thread = self._swipe_thread
        if thread is not None and thread.is_alive():
            thread.join(timeout=1.5)

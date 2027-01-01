"""Android ADB controller with fast raw screencap, foreground guard, and continuous motionevent joystick."""

from __future__ import annotations

import logging
import math
import random
import re
import struct
import subprocess
import threading
import time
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

        self._raw_screencap_ok: bool = adb_config.use_raw_screencap
        self._shell_lock = threading.Lock()
        self._input_shell: Optional[subprocess.Popen] = None

        self._swipe_lock = threading.Lock()
        self._swipe_thread: Optional[threading.Thread] = None

        # Continuous motionevent joystick state
        self._joystick_pressed: bool = False
        self._last_touch_px: Tuple[int, int] = (0, 0)
        self._last_press_time: float = 0.0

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

    def _ensure_input_shell(self) -> subprocess.Popen:
        """Keep a single persistent `adb shell` process open for low-latency touch injection."""
        if self._input_shell is not None and self._input_shell.poll() is None:
            return self._input_shell

        cmd = self._base_cmd() + ["shell"]
        self._input_shell = subprocess.Popen(
            cmd,
            stdin=subprocess.PIPE,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            bufsize=0,
        )
        return self._input_shell

    def _send_shell_cmd(self, command: str) -> None:
        """Write a single non-blocking shell line to the persistent ADB input stream."""
        with self._shell_lock:
            proc = self._ensure_input_shell()
            if proc.stdin is None:
                raise ADBError("Persistent ADB input shell stdin tidak tersedia.")
            try:
                proc.stdin.write((command + "\n").encode("utf-8"))
                proc.stdin.flush()
            except BrokenPipeError:
                self._input_shell = None
                proc = self._ensure_input_shell()
                assert proc.stdin is not None
                proc.stdin.write((command + "\n").encode("utf-8"))
                proc.stdin.flush()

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
            "Terhubung ke Android [%s] dengan resolusi %dx%d (joystick=%s, raw_cap=%s)",
            self.serial,
            self.screen_size[0],
            self.screen_size[1],
            self.adb_config.joystick_mode,
            self._raw_screencap_ok,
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
        matches = re.findall(r"(\d+)x(\d+)", text)
        if matches:
            w, h = matches[-1]
            return int(w), int(h)
        return self.screen_size

    def launch_app(self, package_name: str) -> None:
        """Bring or launch the target Android app to the foreground."""
        if not package_name:
            return
        if self.dry_run:
            logger.info("[DRY-RUN] launch_app(%s)", package_name)
            return
        logger.info("Membuka aplikasi %s...", package_name)
        try:
            self._run(
                [
                    "shell",
                    "monkey",
                    "-p",
                    package_name,
                    "-c",
                    "android.intent.category.LAUNCHER",
                    "1",
                ]
            )
        except ADBError as exc:
            logger.warning("Gagal auto-launch %s: %s", package_name, exc)

    def get_foreground_package(self) -> str:
        """Return the Android package name currently focused in the foreground."""
        if self.dry_run:
            return self.adb_config.target_package

        try:
            res = self._run(
                [
                    "shell",
                    "dumpsys window | grep -E 'mCurrentFocus|mFocusedApp' | head -n 4",
                ]
            )
            text = res.stdout.decode("utf-8", errors="replace")
            # Matches patterns like `u0 com.vkslrzm.Zombie/com.unity3d.player.UnityPlayerActivity`
            matches = re.findall(r"([a-zA-Z0-9_]+(?:\.[a-zA-Z0-9_]+)+)/[a-zA-Z0-9_.$]+", text)
            if matches:
                return matches[-1]

            # Fallback via activity manager resumed activity
            res2 = self._run(
                [
                    "shell",
                    "dumpsys activity activities | grep -E 'topResumedActivity|mResumedActivity' | head -n 2",
                ]
            )
            text2 = res2.stdout.decode("utf-8", errors="replace")
            matches2 = re.findall(r"([a-zA-Z0-9_]+(?:\.[a-zA-Z0-9_]+)+)/[a-zA-Z0-9_.$]+", text2)
            if matches2:
                return matches2[-1]
        except ADBError as exc:
            logger.debug("Gagal membaca foreground package: %s", exc)
        return ""

    @staticmethod
    def decode_raw_screencap(raw_bytes: bytes) -> Optional[np.ndarray]:
        """Decode Android raw uncompressed `screencap` (RGBA8888, 12 or 16-byte header) to BGR."""
        if len(raw_bytes) < 16:
            return None
        w, h, fmt = struct.unpack_from("<III", raw_bytes, 0)
        if w <= 0 or h <= 0 or w > 8192 or h > 8192:
            return None
        # Pixel format 1 = RGBA_8888, 2 = RGBX_8888
        if fmt not in (1, 2):
            return None

        expected_pixels = w * h * 4
        header_len = len(raw_bytes) - expected_pixels
        if header_len not in (12, 16):
            return None

        rgba = np.frombuffer(raw_bytes, dtype=np.uint8, offset=header_len).reshape((h, w, 4))
        return cv2.cvtColor(rgba, cv2.COLOR_RGBA2BGR)

    def capture_frame(self) -> np.ndarray:
        """
        Capture current Android screen directly into an OpenCV BGR image.

        Uses uncompressed raw `screencap` when enabled (5x-10x faster on device),
        automatically falling back to PNG `screencap -p` if needed.
        """
        if self._raw_screencap_ok:
            try:
                res = self._run(["exec-out", "screencap"], binary=True)
                frame = self.decode_raw_screencap(res.stdout)
                if frame is not None:
                    h, w = frame.shape[:2]
                    self.screen_size = (w, h)
                    return frame
                logger.info("Raw screencap tidak cocok formatnya, beralih ke screencap PNG.")
                self._raw_screencap_ok = False
            except ADBError:
                self._raw_screencap_ok = False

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
        """Release joystick if held, then tap normalized screen coordinates."""
        self.release_joystick()
        x, y = self.norm_to_px(x_norm, y_norm)
        jitter = self.gameplay_config.tap_jitter_px
        if jitter > 0:
            x = max(0, min(self.screen_size[0] - 1, x + random.randint(-jitter, jitter)))
            y = max(0, min(self.screen_size[1] - 1, y + random.randint(-jitter, jitter)))

        if self.dry_run:
            logger.info("[DRY-RUN] tap (%d, %d) [norm=(%.3f, %.3f)]", x, y, x_norm, y_norm)
            return x, y

        self.wait_swipe_idle()
        self._send_shell_cmd(f"input touchscreen tap {x} {y}")
        return x, y

    def swipe_joystick(self, angle_rad: float, duration_ms: Optional[int] = None) -> None:
        """
        Steer the virtual joystick along `angle_rad`.

        - In `motionevent` mode (default): holds touch DOWN once on the joystick anchor and
          continuously streams MOVE coordinates through a persistent `adb shell` for instant,
          zero-gap directional control.
        - In `swipe` mode: sends fast non-blocking `input swipe` fallback gestures.
        """
        w, h = self.screen_size
        ax, ay = self.norm_to_px(*self.gameplay_config.joystick_anchor)
        radius = int(min(w, h) * self.gameplay_config.joystick_radius_ratio)
        tx = int(max(10, min(w - 10, round(ax + math.cos(angle_rad) * radius))))
        ty = int(max(10, min(h - 10, round(ay + math.sin(angle_rad) * radius))))

        if self.dry_run:
            logger.debug(
                "[DRY-RUN] joystick (%d,%d)->(%d,%d) mode=%s (%.1f deg)",
                ax,
                ay,
                tx,
                ty,
                self.adb_config.joystick_mode,
                math.degrees(angle_rad),
            )
            self._joystick_pressed = True
            self._last_touch_px = (tx, ty)
            return

        if self.adb_config.joystick_mode == "motionevent":
            now = time.monotonic()
            # Re-seat touch every 25s in case Android/Unity resets long continuous touches
            if not self._joystick_pressed or (now - self._last_press_time) > 25.0:
                if self._joystick_pressed:
                    lx, ly = self._last_touch_px
                    self._send_shell_cmd(f"input touchscreen motionevent UP {lx} {ly}")
                self._send_shell_cmd(
                    f"input touchscreen motionevent DOWN {ax} {ay} && "
                    f"input touchscreen motionevent MOVE {tx} {ty}"
                )
                self._joystick_pressed = True
                self._last_press_time = now
            else:
                self._send_shell_cmd(f"input touchscreen motionevent MOVE {tx} {ty}")
            self._last_touch_px = (tx, ty)
            return

        # Fallback: non-blocking short swipe mode
        dur = duration_ms if duration_ms is not None else self.gameplay_config.swipe_duration_ms
        with self._swipe_lock:
            if self._swipe_thread is not None and self._swipe_thread.is_alive():
                return

            def _worker() -> None:
                try:
                    self._run(
                        [
                            "shell",
                            "input",
                            "touchscreen",
                            "swipe",
                            str(ax),
                            str(ay),
                            str(tx),
                            str(ty),
                            str(dur),
                        ]
                    )
                except ADBError as exc:
                    logger.warning("Swipe joystick gagal: %s", exc)

            self._swipe_thread = threading.Thread(target=_worker, daemon=True)
            self._swipe_thread.start()

    def release_joystick(self) -> None:
        """Immediately lift the virtual joystick finger if currently held down."""
        if not self._joystick_pressed:
            return
        lx, ly = self._last_touch_px
        self._joystick_pressed = False
        if self.dry_run:
            logger.debug("[DRY-RUN] joystick UP (%d, %d)", lx, ly)
            return
        try:
            self._send_shell_cmd(f"input touchscreen motionevent UP {lx} {ly}")
        except ADBError as exc:
            logger.debug("Gagal melepas joystick: %s", exc)

    def wait_swipe_idle(self) -> None:
        """Wait for any in-flight fallback swipe command to finish."""
        thread = self._swipe_thread
        if thread is not None and thread.is_alive():
            thread.join(timeout=1.0)

    def close(self) -> None:
        """Release any held touch and cleanly terminate the persistent ADB shell."""
        self.release_joystick()
        self.wait_swipe_idle()
        with self._shell_lock:
            if self._input_shell is not None:
                try:
                    if self._input_shell.stdin is not None:
                        self._input_shell.stdin.write(b"exit\n")
                        self._input_shell.stdin.flush()
                    self._input_shell.wait(timeout=1.0)
                except Exception:
                    self._input_shell.kill()
                finally:
                    self._input_shell = None

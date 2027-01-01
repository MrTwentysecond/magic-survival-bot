#!/usr/bin/env python3
"""
Screen calibration helper for Magic Survival Bot.

Captures a screenshot from the connected Android phone (or loads a PNG via --image)
and overlays a normalized 0.0-1.0 grid plus all configured UI regions from config.json.
"""

from __future__ import annotations

import argparse
from pathlib import Path
import sys

import cv2
import numpy as np

from bot.adb_controller import ADBController, ADBError
from bot.config import BotConfig


def render_calibration_grid(frame: np.ndarray, config: BotConfig) -> np.ndarray:
    """Draw a 0.1-step normalized grid and all configured UI boxes/points on `frame`."""
    canvas = frame.copy()
    h, w = canvas.shape[:2]

    # Normalized grid lines every 0.1
    for i in range(1, 10):
        ratio = i / 10.0
        x = int(w * ratio)
        y = int(h * ratio)
        cv2.line(canvas, (x, 0), (x, h), (70, 70, 70), 1)
        cv2.line(canvas, (0, y), (w, y), (70, 70, 70), 1)
        cv2.putText(canvas, f"{ratio:.1f}", (x + 4, 24), cv2.FONT_HERSHEY_SIMPLEX, 0.5, (180, 180, 180), 1)
        cv2.putText(canvas, f"{ratio:.1f}", (6, y - 4), cv2.FONT_HERSHEY_SIMPLEX, 0.5, (180, 180, 180), 1)

    ui = config.ui_regions
    gp = config.gameplay

    # Upgrade cards (yellow)
    for idx, box in enumerate(ui.upgrade_cards):
        p1 = (int(box[0] * w), int(box[1] * h))
        p2 = (int(box[2] * w), int(box[3] * h))
        cv2.rectangle(canvas, p1, p2, (0, 220, 255), 3)
        cv2.putText(canvas, f"upgrade_card[{idx}]", (p1[0] + 8, p1[1] + 28), cv2.FONT_HERSHEY_SIMPLEX, 0.65, (0, 220, 255), 2)

    # Status banner & game over OCR regions (magenta / orange)
    for label, box, color in [
        ("status_banner", ui.status_banner_region, (255, 0, 255)),
        ("game_over_region", ui.game_over_region, (0, 140, 255)),
    ]:
        p1 = (int(box[0] * w), int(box[1] * h))
        p2 = (int(box[2] * w), int(box[3] * h))
        cv2.rectangle(canvas, p1, p2, color, 2)
        cv2.putText(canvas, label, (p1[0] + 6, p1[1] + 22), cv2.FONT_HERSHEY_SIMPLEX, 0.55, color, 2)

    # Key points (player center, joystick anchor, buttons)
    points = [
        ("player_center", gp.player_center, (0, 255, 0)),
        ("joystick_anchor", gp.joystick_anchor, (255, 255, 0)),
        ("magic_comb_btn", ui.magic_combination_button, (255, 160, 0)),
        ("chest/gameover_btn", ui.game_over_confirm_button, (0, 100, 255)),
        ("main_menu_start", ui.main_menu_start_button, (100, 255, 100)),
    ]
    for label, pt, color in points:
        cx, cy = int(pt[0] * w), int(pt[1] * h)
        cv2.circle(canvas, (cx, cy), 12, color, 3)
        cv2.putText(canvas, label, (cx + 14, cy + 5), cv2.FONT_HERSHEY_SIMPLEX, 0.55, color, 2)

    # Joystick swipe radius preview
    jx, jy = int(gp.joystick_anchor[0] * w), int(gp.joystick_anchor[1] * h)
    jr = int(min(w, h) * gp.joystick_radius_ratio)
    cv2.circle(canvas, (jx, jy), jr, (255, 255, 0), 2)

    # Danger radius around player
    px, py = int(gp.player_center[0] * w), int(gp.player_center[1] * h)
    dr = int(min(w, h) * gp.danger_radius_ratio)
    cv2.circle(canvas, (px, py), dr, (0, 0, 255), 2)

    return canvas


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Kalibrasi koordinat UI Magic Survival untuk HP Android")
    parser.add_argument("--config", default="config.json", help="Path ke config.json")
    parser.add_argument("--image", default="", help="Gunakan file PNG lokal alih-alih mengambil dari ADB")
    parser.add_argument("--device", default="", help="Serial ADB (opsional)")
    parser.add_argument("--wireless", default="", help="Alamat Wireless ADB ip:port (opsional)")
    parser.add_argument("--output", default="calibration_preview.png", help="File PNG hasil overlay")
    args = parser.parse_args(argv)

    config = BotConfig.load(args.config)
    if args.device:
        config.adb.device_serial = args.device
    if args.wireless:
        config.adb.wireless_address = args.wireless

    if args.image:
        frame = cv2.imread(args.image)
        if frame is None:
            print(f"Gagal membaca gambar: {args.image}", file=sys.stderr)
            return 1
    else:
        adb = ADBController(config.adb, config.gameplay, dry_run=True)
        try:
            adb.connect()
            frame = adb.capture_frame()
        except ADBError as exc:
            print(f"Error ADB: {exc}", file=sys.stderr)
            return 2

    annotated = render_calibration_grid(frame, config)
    out_path = Path(args.output)
    cv2.imwrite(str(out_path), annotated)
    print(f"Gambar kalibrasi tersimpan di: {out_path.resolve()}")
    print("Periksa apakah kotak kartu upgrade & titik tombol sudah pas, lalu sesuaikan ui_regions di config.json bila perlu.")
    return 0


if __name__ == "__main__":
    sys.exit(main())

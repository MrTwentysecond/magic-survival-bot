#!/usr/bin/env python3
"""CLI entrypoint for Magic Survival Android Auto-Bot."""

from __future__ import annotations

import argparse
import logging
import sys

from bot.adb_controller import ADBController, ADBError
from bot.config import BotConfig
from bot.runner import MagicSurvivalBot


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Magic Survival Auto-Bot v2 untuk HP Android (ADB + OpenCV Real-Time)",
    )
    parser.add_argument(
        "--config",
        default="config.json",
        help="Path ke file konfigurasi JSON (default: config.json)",
    )
    parser.add_argument(
        "--device",
        default="",
        help="Serial ADB HP Android (kosongkan untuk deteksi otomatis)",
    )
    parser.add_argument(
        "--wireless",
        default="",
        help="Alamat Wireless Debugging HP Android, contoh: 192.168.100.65:35563",
    )
    parser.add_argument(
        "--mode",
        choices=["hybrid", "cv_only", "kiting_only"],
        default=None,
        help="Override movement_mode dari config.json",
    )
    parser.add_argument(
        "--joystick-mode",
        choices=["motionevent", "swipe"],
        default=None,
        help="Override mode joystick: 'motionevent' (halus/real-time) atau 'swipe' (fallback)",
    )
    parser.add_argument(
        "--no-auto-launch",
        action="store_true",
        help="Jangan otomatis membuka Magic Survival saat bot mulai",
    )
    parser.add_argument(
        "--dry-run",
        action="store_true",
        help="Jalankan deteksi OpenCV & OCR tanpa mengirim sentuhan/swipe ke HP",
    )
    parser.add_argument(
        "--save-debug",
        action="store_true",
        help="Simpan screenshot dengan overlay deteksi musuh/orb ke debug_frames/",
    )
    parser.add_argument(
        "--debug-view",
        action="store_true",
        help="Tampilkan jendela preview real-time OpenCV (butuh GUI desktop)",
    )
    parser.add_argument(
        "--verbose",
        action="store_true",
        help="Tampilkan log detail (level DEBUG)",
    )
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)

    logging.basicConfig(
        level=logging.DEBUG if args.verbose else logging.INFO,
        format="%(asctime)s [%(levelname)s] %(message)s",
        datefmt="%H:%M:%S",
    )

    try:
        config = BotConfig.load(args.config)
    except Exception as exc:
        logging.error("Gagal memuat config '%s': %s", args.config, exc)
        return 1

    if args.device:
        config.adb.device_serial = args.device
    if args.wireless:
        config.adb.wireless_address = args.wireless
    if args.mode:
        config.gameplay.movement_mode = args.mode
    if args.joystick_mode:
        config.adb.joystick_mode = args.joystick_mode
    if args.no_auto_launch:
        config.adb.auto_launch_game = False
    if args.save_debug:
        config.automation.save_debug_frames = True

    adb = ADBController(config.adb, config.gameplay, dry_run=args.dry_run)
    bot = MagicSurvivalBot(config=config, adb=adb, debug_view=args.debug_view)

    try:
        bot.run()
    except ADBError as exc:
        logging.error("Tidak dapat menjalankan bot: %s", exc)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())

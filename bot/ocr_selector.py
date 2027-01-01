"""OCR text extraction and build-priority upgrade card selector."""

from __future__ import annotations

from dataclasses import dataclass
import difflib
import logging
import re
import shutil
from typing import List, Optional, Sequence, Tuple

import cv2
import numpy as np

from bot.config import BotConfig
from bot.vision import GameState, VisionAnalyzer

logger = logging.getLogger(__name__)

try:
    import pytesseract
except ImportError:  # pragma: no cover
    pytesseract = None  # type: ignore


@dataclass
class CardCandidate:
    index: int
    raw_text: str
    matched_name: Optional[str]
    score: float
    is_avoided: bool


@dataclass
class UpgradeChoice:
    card_index: int
    tap_norm: Tuple[float, float]
    reason: str
    candidates: List[CardCandidate]


class OCRUpgradeSelector:
    """Reads upgrade cards via Tesseract OCR and ranks them against config.json priorities."""

    def __init__(self, config: BotConfig, vision: VisionAnalyzer) -> None:
        self.config = config
        self.vision = vision
        self.tesseract_available = (
            config.build.ocr_enabled
            and pytesseract is not None
            and shutil.which("tesseract") is not None
        )
        if config.build.ocr_enabled and not self.tesseract_available:
            logger.warning(
                "Tesseract OCR tidak terdeteksi di sistem. Bot tetap berjalan dengan "
                "fallback_card_index=%d untuk memilih upgrade.",
                config.build.fallback_card_index,
            )

    @staticmethod
    def preprocess_for_ocr(roi: np.ndarray) -> np.ndarray:
        """Upscale and contrast-enhance a dark UI card crop for reliable OCR."""
        if roi.size == 0:
            return roi
        gray = cv2.cvtColor(roi, cv2.COLOR_BGR2GRAY) if roi.ndim == 3 else roi
        upscaled = cv2.resize(gray, None, fx=2.0, fy=2.0, interpolation=cv2.INTER_CUBIC)
        blur = cv2.GaussianBlur(upscaled, (3, 3), 0)
        # Magic Survival has light text on dark cards -> invert after Otsu threshold
        _, thresh = cv2.threshold(blur, 0, 255, cv2.THRESH_BINARY + cv2.THRESH_OTSU)
        if float(np.mean(thresh)) < 127.0:
            thresh = cv2.bitwise_not(thresh)
        return thresh

    def read_region_text(self, frame: np.ndarray, box: Tuple[float, float, float, float]) -> str:
        """Run OCR on a normalized screen region, returning cleaned text."""
        if not self.tesseract_available or pytesseract is None:
            return ""
        roi = self.vision.crop_norm(frame, box)
        processed = self.preprocess_for_ocr(roi)
        try:
            text = pytesseract.image_to_string(
                processed,
                lang=self.config.build.ocr_lang,
                config="--psm 6",
            )
        except Exception as exc:  # pragma: no cover
            logger.debug("OCR gagal pada region %s: %s", box, exc)
            return ""
        return self.clean_text(text)

    @staticmethod
    def clean_text(text: str) -> str:
        cleaned = re.sub(r"[^A-Za-z0-9'\s\-+]", " ", text)
        return re.sub(r"\s+", " ", cleaned).strip()

    def _best_match(
        self, text: str, targets: Sequence[str]
    ) -> Tuple[Optional[str], int, float]:
        """
        Match noisy OCR card text against an ordered priority list.

        Returns (matched_name, priority_index, similarity_ratio).
        """
        if not text or not targets:
            return None, -1, 0.0

        text_low = text.lower()
        # 1. Exact substring match (strongest signal, preserves priority ordering)
        for idx, name in enumerate(targets):
            if name.lower() in text_low:
                return name, idx, 1.0

        # 2. Fuzzy match line-by-line / n-gram windows against target names
        cutoff = self.config.build.fuzzy_match_cutoff
        words = text_low.split()
        windows = [text_low]
        for size in (1, 2, 3):
            for start in range(0, max(0, len(words) - size + 1)):
                windows.append(" ".join(words[start : start + size]))

        best_hit: Tuple[Optional[str], int, float] = (None, -1, 0.0)
        for idx, name in enumerate(targets):
            name_low = name.lower()
            for window in windows:
                ratio = difflib.SequenceMatcher(None, name_low, window).ratio()
                if ratio >= cutoff and ratio > best_hit[2]:
                    best_hit = (name, idx, ratio)
        return best_hit

    def score_card_texts(
        self,
        card_texts: Sequence[str],
        state: GameState,
    ) -> UpgradeChoice:
        """Choose the best card index from extracted card texts based on config.json."""
        priority_list = (
            self.config.build.artifact_priority
            if state == GameState.CHEST_OR_ARTIFACT
            else self.config.build.magic_priority
        )
        avoid_list = self.config.build.avoid_list
        cards = self.config.ui_regions.upgrade_cards

        candidates: List[CardCandidate] = []
        total_priorities = max(1, len(priority_list))

        for idx, raw_text in enumerate(card_texts):
            avoid_name, _, avoid_ratio = self._best_match(raw_text, avoid_list)
            is_avoided = avoid_name is not None and avoid_ratio >= 0.72

            match_name, p_idx, ratio = self._best_match(raw_text, priority_list)
            if is_avoided:
                score = -100.0
                matched = avoid_name
            elif match_name is not None:
                # Earlier items in config priority list earn much higher scores
                rank_score = (total_priorities - p_idx) * 10.0
                score = rank_score + ratio * 5.0
                matched = match_name
            else:
                score = 0.0
                matched = None

            candidates.append(
                CardCandidate(
                    index=idx,
                    raw_text=raw_text,
                    matched_name=matched,
                    score=score,
                    is_avoided=is_avoided,
                )
            )

        best = max(candidates, key=lambda c: c.score) if candidates else None
        if best is not None and best.score > 0:
            chosen_idx = best.index
            reason = f"prioritas '{best.matched_name}' (skor={best.score:.1f})"
        else:
            # Prefer a non-avoided fallback card if possible
            non_avoided = [c for c in candidates if not c.is_avoided]
            fallback_idx = max(0, min(len(cards) - 1, self.config.build.fallback_card_index))
            if non_avoided:
                fallback_matches = [c for c in non_avoided if c.index == fallback_idx]
                chosen_idx = fallback_matches[0].index if fallback_matches else non_avoided[0].index
            else:
                chosen_idx = fallback_idx
            reason = f"fallback kartu #{chosen_idx} (tidak ada nama cocok di daftar prioritas)"

        box = cards[min(chosen_idx, len(cards) - 1)]
        tap_x = (box[0] + box[2]) * 0.5
        tap_y = (box[1] + box[3]) * 0.5
        return UpgradeChoice(
            card_index=chosen_idx,
            tap_norm=(tap_x, tap_y),
            reason=reason,
            candidates=candidates,
        )

    def choose_upgrade(self, frame: np.ndarray, state: GameState) -> UpgradeChoice:
        """Read all upgrade cards on screen and return the chosen card and tap coordinates."""
        card_texts: List[str] = []
        for box in self.config.ui_regions.upgrade_cards:
            # Focus OCR on the upper ~55% of each card where the spell/artifact title sits
            title_box = (
                box[0],
                box[1],
                box[2],
                box[1] + (box[3] - box[1]) * 0.62,
            )
            card_texts.append(self.read_region_text(frame, title_box))
        return self.score_card_texts(card_texts, state)

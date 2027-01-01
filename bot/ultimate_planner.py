"""Automatic Character (Test Subject) + Class detection and Ultimate Magic build planner."""

from __future__ import annotations

from dataclasses import dataclass, field
import difflib
import logging
import re
from typing import Dict, List, Optional, Sequence, Tuple

logger = logging.getLogger(__name__)


@dataclass(frozen=True)
class UltimateRecipe:
    name: str
    subject: str
    class_name: str  # Exact class name, or "*" if any class works (e.g. Jack O'Lantern)
    combination: str
    primary_magic: str
    primary_attribute: str
    secondary_magic: str
    secondary_attribute: str
    combination_aliases: Tuple[str, ...] = ()
    subject_aliases: Tuple[str, ...] = ()
    class_aliases: Tuple[str, ...] = ()

    def required_skills(self) -> List[str]:
        """Ordered list of skill/combination/attribute names to prioritize for this Ultimate."""
        items: List[str] = [
            self.combination,
            *self.combination_aliases,
            self.primary_magic,
            self.primary_attribute,
            self.secondary_magic,
            self.secondary_attribute,
        ]
        # Preserve order while deduplicating empty/repeat strings
        seen: set[str] = set()
        result: List[str] = []
        for item in items:
            clean = item.strip()
            if clean and clean.lower() not in seen:
                seen.add(clean.lower())
                result.append(clean)
        return result


@dataclass
class UltimateDetection:
    subject: Optional[str] = None
    class_name: Optional[str] = None
    target_ultimate: Optional[UltimateRecipe] = None
    available_ultimates: List[UltimateRecipe] = field(default_factory=list)
    status_message: str = ""


# Complete Magic Survival Ultimate Magic registry (v0.97 - v0.994+)
BUILTIN_ULTIMATE_RECIPES: Tuple[UltimateRecipe, ...] = (
    UltimateRecipe(
        name="Aura Blade",
        subject="Summoner",
        class_name="Summoner",
        combination="Telekinetic Sword",
        combination_aliases=("Telekinetic Swords",),
        primary_magic="Spirit",
        primary_attribute="Magic Blade",
        secondary_magic="Electric Shock",
        secondary_attribute="Chain Lightning",
    ),
    UltimateRecipe(
        name="Valkyrie",
        subject="Summoner",
        class_name="Summoner",
        combination="Mana Spear",
        combination_aliases=("Spear of Magic",),
        primary_magic="Spirit",
        primary_attribute="Magic Missile",
        secondary_magic="Flash Shock",
        secondary_attribute="Wipeout",
    ),
    UltimateRecipe(
        name="Stormbringer",
        subject="Shaman",
        class_name="Shaman",
        combination="Empyrean Wrath",
        combination_aliases=("Fury of the Sky",),
        primary_magic="Thunderstorm",
        primary_attribute="Orbital Bombing",
        secondary_magic="Meteor",
        secondary_attribute="Meteor Shower",
    ),
    UltimateRecipe(
        name="Death Storm",
        subject="Shaman",
        class_name="Shaman",
        combination="Lightning Bolts",
        combination_aliases=("Lightning Blast",),
        primary_magic="Thunderstorm",
        primary_attribute="Judgment",
        secondary_magic="Electric Shock",
        secondary_attribute="Chain Lightning",
    ),
    UltimateRecipe(
        name="Ground Zero",
        subject="Warlock",
        class_name="Warlock",
        combination="War Climate",
        primary_magic="Meteor",
        primary_attribute="Meteor Shower",
        secondary_magic="Blizzard",
        secondary_attribute="Shooting Star",
    ),
    UltimateRecipe(
        name="Giant Impact",
        subject="Warlock",
        class_name="Warlock",
        combination="Great Impact",
        combination_aliases=("Collision", "Great Collision"),
        primary_magic="Meteor",
        primary_attribute="Asteroid",
        secondary_magic="Fireball",
        secondary_attribute="Big Explosion",
    ),
    UltimateRecipe(
        name="Nemesis",
        subject="Pyromancer",
        class_name="Pyromancer",
        combination="Demon Equation",
        combination_aliases=("Daemon Equation",),
        primary_magic="Fireball",
        primary_attribute="Big Explosion",
        secondary_magic="Energy Bolt",
        secondary_attribute="Flare",
    ),
    UltimateRecipe(
        name="Berserk",
        subject="Battlemage",
        class_name="Battlemage",
        subject_aliases=("Battle Mage",),
        class_aliases=("Battle Mage",),
        combination="Frenzy",
        primary_magic="Flash Shock",
        primary_attribute="Satan's Nails",
        secondary_magic="Magic Bolt",
        secondary_attribute="Fire at Will",
    ),
    UltimateRecipe(
        name="Ascension",
        subject="Battlemage",
        class_name="Battlemage",
        subject_aliases=("Battle Mage",),
        class_aliases=("Battle Mage",),
        combination="Gate",
        primary_magic="Flash Shock",
        primary_attribute="Ragnarok",
        secondary_magic="Spirit",
        secondary_attribute="Magic Blade",
    ),
    UltimateRecipe(
        name="Darkness",
        subject="Druid",
        class_name="Druid",
        combination="Vortex",
        primary_magic="Cyclone",
        primary_attribute="Void",
        secondary_magic="Satellite",
        secondary_attribute="Anti-Gravity",
    ),
    UltimateRecipe(
        name="Omega",
        subject="Druid",
        class_name="Druid",
        combination="Neutron Generation",
        primary_magic="Cyclone",
        primary_attribute="Hurricane",
        secondary_magic="Satellite",
        secondary_attribute="Nuclear Fusion",
    ),
    UltimateRecipe(
        name="Quantum Laser",
        subject="Occultist",
        class_name="Occultist",
        subject_aliases=("Mystic",),
        class_aliases=("Mystic",),
        combination="Plasma Ray",
        combination_aliases=("Plasma Beam",),
        primary_magic="Arcane Ray",
        primary_attribute="Devastation Beam",
        secondary_magic="Satellite",
        secondary_attribute="Nuclear Fusion",
    ),
    UltimateRecipe(
        name="Buster Beam",
        subject="Occultist",
        class_name="Occultist",
        subject_aliases=("Mystic",),
        class_aliases=("Mystic",),
        combination="Energy Saturation",
        primary_magic="Arcane Ray",
        primary_attribute="Laser",
        secondary_magic="Energy Bolt",
        secondary_attribute="Spark",
    ),
    UltimateRecipe(
        name="Inquisitor",
        subject="Warlord",
        class_name="Warlord",
        combination="Inferno",
        primary_magic="Incineration",
        primary_attribute="Flamestrike",
        secondary_magic="Lava Zone",
        secondary_attribute="Melt",
    ),
    UltimateRecipe(
        name="Brimstone",
        subject="Warlord",
        class_name="Warlord",
        combination="Hellfire",
        primary_magic="Incineration",
        primary_attribute="Cerberus Flame",
        secondary_magic="Blizzard",
        secondary_attribute="Blaze",
    ),
    UltimateRecipe(
        name="Mega Tsunami",
        subject="Arbiter",
        class_name="Arbiter",
        subject_aliases=("Elementalist",),
        class_aliases=("Elementalist",),
        combination="Deluge",
        combination_aliases=("Flood",),
        primary_magic="Tsunami",
        primary_attribute="Siren's Song",
        secondary_magic="Cyclone",
        secondary_attribute="Climate Change",
    ),
    UltimateRecipe(
        name="Zero Nova",
        subject="Cryomancer",
        class_name="Cryomancer",
        combination="Snowflake Blossom",
        combination_aliases=("Blooming Snowflakes",),
        primary_magic="Frost Nova",
        primary_attribute="Absolute Zero",
        secondary_magic="Tsunami",
        secondary_attribute="Pole",
    ),
    UltimateRecipe(
        name="Blitz",
        subject="Alchemist",
        class_name="Alchemist",
        combination="Origin Explosion",
        primary_magic="Energy Bolt",
        primary_attribute="Flare",
        secondary_magic="Fireball",
        secondary_attribute="Constellation",
    ),
    UltimateRecipe(
        name="Tempester",
        subject="Alchemist",
        class_name="Alchemist",
        combination="Light Bolt Blast",
        combination_aliases=("Crazed Spray", "Light Blast"),
        primary_magic="Energy Bolt",
        primary_attribute="Charged Particles",
        secondary_magic="Spirit",
        secondary_attribute="Familiar",
    ),
    UltimateRecipe(
        name="Abaddon",
        subject="Astronomer",
        class_name="Astronomer",
        combination="Hyperion",
        primary_magic="Satellite",
        primary_attribute="Nuclear Fusion",
        secondary_magic="Meteor",
        secondary_attribute="Asteroid",
    ),
    UltimateRecipe(
        name="Core",
        subject="Astronomer",
        class_name="Astronomer",
        combination="Magnetic Field",
        primary_magic="Satellite",
        primary_attribute="Anti-Gravity",
        secondary_magic="Electric Zone",
        secondary_attribute="EMP",
    ),
    UltimateRecipe(
        name="Equilibrium",
        subject="Wizard",
        class_name="Wizard",
        combination="Avatar",
        primary_magic="Magic Bolt",
        primary_attribute="Doppelganger",
        secondary_magic="Spirit",
        secondary_attribute="Magic Missile",
    ),
    UltimateRecipe(
        name="Arc",
        subject="Sorcerer",
        class_name="Sorcerer",
        combination="Heart of Lightning",
        primary_magic="Electric Shock",
        primary_attribute="Chain Lightning",
        secondary_magic="Energy Bolt",
        secondary_attribute="Charged Particles",
    ),
    UltimateRecipe(
        name="Lockdown",
        subject="Electromancer",
        class_name="Electromancer",
        combination="Meissner Effect",
        primary_magic="Electric Zone",
        primary_attribute="EMP",
        secondary_magic="Electric Shock",
        secondary_attribute="High Output",
    ),
    UltimateRecipe(
        name="Terminator",
        subject="Electromancer",
        class_name="Electromancer",
        combination="Destroyer",
        primary_magic="Electric Zone",
        primary_attribute="Electricity Blast",
        secondary_magic="Shield",
        secondary_attribute="Barrier",
    ),
    UltimateRecipe(
        name="Hallucination",
        subject="Jack O'Lantern",
        class_name="*",
        subject_aliases=("Jack O Lantern", "Jack-O-Lantern", "Jack OLantern"),
        combination="Teleport",
        combination_aliases=("Teleportation",),
        primary_magic="Cloaking",
        primary_attribute="Soul Harvest",
        secondary_magic="Electric Shock",
        secondary_attribute="Superconductivity",
    ),
    UltimateRecipe(
        name="Cosmos",
        subject="Mage",
        class_name="Mage",
        combination="Genesis",
        primary_magic="Blizzard",
        primary_attribute="Sub-Zero",
        secondary_magic="Meteor",
        secondary_attribute="Volcanic Eruption",
    ),
    UltimateRecipe(
        name="Overload",
        subject="Witch",
        class_name="Witch",
        combination="Age of the Sun",
        primary_magic="Lava Zone",
        primary_attribute="Crater",
        secondary_magic="Meteor",
        secondary_attribute="Volcanic Eruption",
    ),
)

# Extra known non-ultimate Subjects & Classes so OCR can still identify them cleanly
EXTRA_KNOWN_NAMES: Tuple[str, ...] = (
    "Archmage",
    "Archaeologist",
    "Scholar",
    "Bishop",
    "Magician",
    "Black Mage",
    "Arcanist",
    "Dark Mage",
    "Spirit",
    "Human",
    "Elf",
    "Demon",
)

OVERMIND_DEM_SKILLS: Tuple[str, ...] = (
    "Overmind",
    "Deus Ex Machina",
    "Magic Circle",
    "Great Magic Circle",
    "Intelligence",
)


class UltimatePlanner:
    """Detects Character (Test Subject) & Class and dynamically plans the matching Ultimate."""

    def __init__(
        self,
        enabled: bool = True,
        configured_subject: str = "auto",
        configured_class: str = "auto",
        preferred_ultimate: str = "",
        auto_prioritize_overmind_dem: bool = False,
        custom_recipes: Sequence[UltimateRecipe] = (),
    ) -> None:
        self.enabled = enabled
        self.configured_subject = configured_subject.strip()
        self.configured_class = configured_class.strip()
        self.preferred_ultimate = preferred_ultimate.strip()
        self.auto_prioritize_overmind_dem = auto_prioritize_overmind_dem
        self.recipes: List[UltimateRecipe] = list(BUILTIN_ULTIMATE_RECIPES) + list(custom_recipes)

        # Build canonical alias maps for Subjects and Classes
        self._subject_alias_map: Dict[str, str] = {}
        self._class_alias_map: Dict[str, str] = {}
        for r in self.recipes:
            self._subject_alias_map[r.subject.lower()] = r.subject
            for alias in r.subject_aliases:
                self._subject_alias_map[alias.lower()] = r.subject
            if r.class_name != "*":
                self._class_alias_map[r.class_name.lower()] = r.class_name
                for alias in r.class_aliases:
                    self._class_alias_map[alias.lower()] = r.class_name

        for name in EXTRA_KNOWN_NAMES:
            self._subject_alias_map.setdefault(name.lower(), name)
            self._class_alias_map.setdefault(name.lower(), name)

        self.active_detection: UltimateDetection = UltimateDetection()
        self._init_from_config()

    def _init_from_config(self) -> None:
        if not self.enabled:
            return
        subj = None if self.configured_subject.lower() in ("", "auto") else self.normalize_subject(self.configured_subject)
        cls = None if self.configured_class.lower() in ("", "auto") else self.normalize_class(self.configured_class)
        if subj or cls:
            self.active_detection = self.resolve_ultimate(subj, cls)
            if self.active_detection.status_message:
                logger.info(self.active_detection.status_message)

    def normalize_subject(self, raw: str) -> Optional[str]:
        return self._match_name(raw, self._subject_alias_map)

    def normalize_class(self, raw: str) -> Optional[str]:
        return self._match_name(raw, self._class_alias_map)

    @staticmethod
    def _match_name(raw: str, alias_map: Dict[str, str], cutoff: float = 0.72) -> Optional[str]:
        text = re.sub(r"[^A-Za-z0-9'\s\-]", " ", raw).strip().lower()
        text = re.sub(r"\s+", " ", text)
        if not text:
            return None

        # Exact or longest substring match first (handles e.g. "Battle Mage" vs "Mage")
        for alias in sorted(alias_map.keys(), key=len, reverse=True):
            if re.search(rf"(?<![a-z0-9]){re.escape(alias)}(?![a-z0-9])", text):
                return alias_map[alias]

        # Fuzzy fallback on n-grams
        words = text.split()
        windows = [text]
        for size in (1, 2, 3):
            for i in range(0, max(0, len(words) - size + 1)):
                windows.append(" ".join(words[i : i + size]))

        best_canonical: Optional[str] = None
        best_ratio = 0.0
        for alias, canonical in alias_map.items():
            for w in windows:
                ratio = difflib.SequenceMatcher(None, alias, w).ratio()
                if ratio >= cutoff and ratio > best_ratio:
                    best_ratio = ratio
                    best_canonical = canonical
        return best_canonical

    def extract_subject_and_class(self, screen_text: str) -> Tuple[Optional[str], Optional[str]]:
        """
        Parse OCR text from Main Menu / Character Select / Class Select / Pause Info screens
        to identify the active Test Subject (Character) and Class.
        """
        if not screen_text.strip():
            return None, None

        found_subject: Optional[str] = None
        found_class: Optional[str] = None

        # 1. Look for explicit labeled patterns (e.g. "Subject: Summoner", "Test Subject Summoner", "Class: Summoner")
        subj_match = re.search(
            r"(?:test\s*subject|subject|character)\s*[:\-]?\s*([A-Za-z'\-\s]{3,24})",
            screen_text,
            flags=re.IGNORECASE,
        )
        if subj_match:
            found_subject = self.normalize_subject(subj_match.group(1))

        cls_match = re.search(
            r"(?:class|school)\s*[:\-]?\s*([A-Za-z'\-\s]{3,24})",
            screen_text,
            flags=re.IGNORECASE,
        )
        if cls_match:
            found_class = self.normalize_class(cls_match.group(1))

        # 2. If screen shows both names without labels, scan ordered non-overlapping mentions
        if found_subject is None or found_class is None:
            text_low = screen_text.lower()
            hits: List[Tuple[int, str, str]] = []  # (position, kind, canonical)
            for alias in sorted(self._subject_alias_map.keys(), key=len, reverse=True):
                for m in re.finditer(rf"(?<![a-z0-9]){re.escape(alias)}(?![a-z0-9])", text_low):
                    hits.append((m.start(), "subject", self._subject_alias_map[alias]))
            hits.sort(key=lambda item: item[0])

            # Deduplicate overlapping spans
            ordered_names: List[str] = []
            last_pos = -999
            for pos, _, canonical in hits:
                if pos - last_pos >= 3:
                    ordered_names.append(canonical)
                    last_pos = pos

            if len(ordered_names) >= 2:
                if found_subject is None:
                    found_subject = ordered_names[0]
                if found_class is None:
                    found_class = ordered_names[1]
            elif len(ordered_names) == 1:
                # Check if screen title indicates Subject vs Class selection screen
                upper = screen_text.upper()
                if "SUBJECT" in upper or "CHARACTER" in upper:
                    found_subject = found_subject or ordered_names[0]
                elif "CLASS" in upper:
                    found_class = found_class or ordered_names[0]
                else:
                    # On pause/status HUD showing a single matching subject/class name
                    found_subject = found_subject or ordered_names[0]
                    found_class = found_class or ordered_names[0]

        return found_subject, found_class

    def resolve_ultimate(
        self,
        subject: Optional[str],
        class_name: Optional[str],
    ) -> UltimateDetection:
        """Determine which Ultimate Magic is unlockable for `(subject, class_name)`."""
        norm_subject = self.normalize_subject(subject) if subject else None
        norm_class = self.normalize_class(class_name) if class_name else None

        if not norm_subject and not norm_class:
            return UltimateDetection(
                status_message="[ULTIMATE] Character & Class belum terdeteksi."
            )

        matches: List[UltimateRecipe] = []
        for recipe in self.recipes:
            subj_ok = norm_subject is not None and recipe.subject.lower() == norm_subject.lower()
            if not subj_ok:
                continue
            if recipe.class_name == "*":
                matches.append(recipe)
            elif norm_class is not None and recipe.class_name.lower() == norm_class.lower():
                matches.append(recipe)

        if not matches:
            if norm_subject and not norm_class:
                msg = (
                    f"[ULTIMATE] Character terdeteksi: {norm_subject} "
                    "(menunggu deteksi Class yang cocok untuk mengaktifkan rencana Ultimate)."
                )
            elif norm_class and not norm_subject:
                msg = (
                    f"[ULTIMATE] Class terdeteksi: {norm_class} "
                    "(menunggu deteksi Character/Subject yang cocok)."
                )
            else:
                msg = (
                    f"[ULTIMATE] Character '{norm_subject}' + Class '{norm_class}' "
                    "tidak memiliki pasangan Ultimate (butuh Character & Class yang sama, "
                    "atau Character Jack O'Lantern). Menggunakan prioritas build standar."
                )
            return UltimateDetection(
                subject=norm_subject,
                class_name=norm_class,
                target_ultimate=None,
                available_ultimates=[],
                status_message=msg,
            )

        chosen = matches[0]
        if self.preferred_ultimate:
            pref_low = self.preferred_ultimate.lower()
            for candidate in matches:
                if (
                    candidate.name.lower() == pref_low
                    or candidate.combination.lower() == pref_low
                    or difflib.SequenceMatcher(None, candidate.name.lower(), pref_low).ratio() >= 0.72
                ):
                    chosen = candidate
                    break

        others = [m.name for m in matches if m.name != chosen.name]
        other_note = f" (opsi lain: {', '.join(others)})" if others else ""
        msg = (
            f"[ULTIMATE TERDETEKSI] Character: {norm_subject} | Class: {norm_class or 'Bebas'} -> "
            f"Target Ultimate: {chosen.name} | Kombinasi: {chosen.combination} "
            f"({chosen.primary_magic} [{chosen.primary_attribute}] + "
            f"{chosen.secondary_magic} [{chosen.secondary_attribute}]){other_note}"
        )
        return UltimateDetection(
            subject=norm_subject,
            class_name=norm_class,
            target_ultimate=chosen,
            available_ultimates=matches,
            status_message=msg,
        )

    def update_from_screen_text(self, screen_text: str) -> Optional[UltimateDetection]:
        """
        Update active Subject/Class/Ultimate plan from screen OCR text.

        Respects manual overrides in config.json (only auto-detects fields set to 'auto').
        Returns the new UltimateDetection if the plan changed, otherwise None.
        """
        if not self.enabled:
            return None

        det_subj, det_cls = self.extract_subject_and_class(screen_text)

        use_subj = (
            self.active_detection.subject
            if self.configured_subject.lower() not in ("", "auto")
            else (det_subj or self.active_detection.subject)
        )
        use_cls = (
            self.active_detection.class_name
            if self.configured_class.lower() not in ("", "auto")
            else (det_cls or self.active_detection.class_name)
        )

        if (
            use_subj == self.active_detection.subject
            and use_cls == self.active_detection.class_name
            and self.active_detection.target_ultimate is not None
        ):
            return None

        if use_subj == self.active_detection.subject and use_cls == self.active_detection.class_name:
            return None

        new_plan = self.resolve_ultimate(use_subj, use_cls)
        self.active_detection = new_plan
        if new_plan.status_message:
            logger.info(new_plan.status_message)
        return new_plan

    def get_dynamic_priority_boost(self) -> List[str]:
        """Return skills/combinations to prepend at top priority for the active Ultimate target."""
        if not self.enabled or self.active_detection.target_ultimate is None:
            return []

        boost = list(self.active_detection.target_ultimate.required_skills())
        if self.auto_prioritize_overmind_dem:
            for item in OVERMIND_DEM_SKILLS:
                if item not in boost:
                    boost.append(item)
        return boost

    def format_catalog(self) -> str:
        """Pretty-print all supported Ultimates for CLI `--list-ultimates`."""
        lines = ["Daftar Ultimate Magic (Character + Class -> Ultimate | Kombinasi):"]
        for r in self.recipes:
            cls_label = "Semua Class" if r.class_name == "*" else r.class_name
            lines.append(
                f"  - {r.name:<15} | Character: {r.subject:<14} | Class: {cls_label:<13} "
                f"| Combo: {r.combination} ({r.primary_magic}/{r.primary_attribute} + "
                f"{r.secondary_magic}/{r.secondary_attribute})"
            )
        return "\n".join(lines)

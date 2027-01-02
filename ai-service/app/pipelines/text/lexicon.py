"""Loader và bộ quét từ điển ngôn từ độc hại tiếng Việt có phiên bản.

Tất cả điểm số và tín hiệu từ lexicon chỉ mang tính cố vấn (advisory-only, RULE-A01),
hỗ trợ giải thích (`signals`) và bổ trợ cho mô hình NLP + kiểm duyệt viên người Việt 24/7.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from functools import lru_cache
import json
from pathlib import Path
import re
import unicodedata

from .normalizer import NormalizedTextResult, normalize_text

DEFAULT_LEXICON_PATH = (
    Path(__file__).resolve().parents[3] / "lexicons" / "vi_toxic_lexicon_v1.json"
)

# Thứ tự ưu tiên duyệt category để cụm dài / mức nặng che phủ span của từ đa nghĩa bên trong
_CATEGORY_PRIORITY: tuple[str, ...] = (
    "severe_profanity",
    "hate_discrimination",
    "insult_harassment",
    "obfuscated_slang",
    "context_sensitive_terms",
)
# Loại trừ đơn vị đo lường đứng sau chữ số (10 dm, 12.5 dm, 5 cc, 50 cc) để tránh nhầm với dm/cc
_NUMERIC_UNIT_DM_CC_RE = re.compile(r"\b\d+(?:[.,]\d+)?\s*(?:dm|cc)\b", re.IGNORECASE)
_SEP_STRIP_RE = re.compile(r"[.\-_*~|/]+")


def _compile_unicode_boundary_pattern(term: str) -> re.Pattern[str]:
    """Tạo regex khớp biên từ nhận thức đầy đủ ký tự Unicode tiếng Việt (NFC)."""
    clean_term = unicodedata.normalize("NFC", term.strip().lower())
    parts = [re.escape(part) for part in clean_term.split()]
    body = r"\s+".join(parts)
    # Nếu term chứa '*', chặn dính liền '*' hai đầu để tránh "đ*m*m" khớp đúp cụm con "đ*m"
    if "*" in clean_term:
        return re.compile(rf"(?<![\w*]){body}(?![\w*])", re.IGNORECASE)
    # Dùng (?<!\w) và (?!\w) vì trên Python 3 \w nhận diện chuẩn chữ cái tiếng Việt có dấu
    return re.compile(rf"(?<!\w){body}(?!\w)", re.IGNORECASE)


@dataclass(frozen=True)
class LexiconEntryCategory:
    """Cấu hình đã kiểm tra hợp lệ và biên dịch sẵn regex cho một nhóm từ điển."""

    name: str
    description: str
    weight: float
    max_score: float
    bonus_per_extra_term: float
    signals: tuple[str, ...]
    terms: tuple[str, ...]
    compiled_terms: tuple[tuple[str, re.Pattern[str]], ...]
    obfuscated_only_terms: frozenset[str] = field(default_factory=frozenset)
    compiled_obfuscated_only_terms: dict[str, re.Pattern[str]] = field(default_factory=dict)
    is_context_only: bool = False


@dataclass(frozen=True)
class ToxicLexicon:
    """Cấu trúc dữ liệu từ điển đã nạp và validate từ JSON."""

    lexicon_version: str
    language: str
    updated_at: str
    description: str
    categories: dict[str, LexiconEntryCategory]
    safe_whitelist_phrases: tuple[str, ...]
    compiled_whitelist: tuple[re.Pattern[str], ...]


@dataclass(frozen=True)
class LexiconMatchResult:
    """Kết quả đối chiếu từ điển cho một văn bản đầu vào (advisory-only)."""

    lexicon_version: str
    matched_terms: list[str] = field(default_factory=list)
    matched_categories: list[str] = field(default_factory=list)
    lexicon_score: float = 0.0
    signals: list[str] = field(default_factory=list)


def _validate_and_build_lexicon(raw_data: object) -> ToxicLexicon:
    if not isinstance(raw_data, dict):
        raise ValueError("Lexicon JSON phải là một object hợp lệ")

    for req_key in ("lexicon_version", "language", "updated_at", "categories"):
        if req_key not in raw_data or not raw_data[req_key]:
            raise ValueError(f"Thiếu trường bắt buộc trong lexicon JSON: '{req_key}'")

    lexicon_version = str(raw_data["lexicon_version"]).strip()
    language = str(raw_data["language"]).strip()
    updated_at = str(raw_data["updated_at"]).strip()
    description = str(raw_data.get("description", "")).strip()

    raw_categories = raw_data["categories"]
    if not isinstance(raw_categories, dict) or not raw_categories:
        raise ValueError("Trường 'categories' phải là dict không rỗng")

    categories: dict[str, LexiconEntryCategory] = {}
    for cat_name, cat_cfg in raw_categories.items():
        if not isinstance(cat_cfg, dict):
            raise ValueError(f"Cấu hình nhóm '{cat_name}' phải là dict")

        weight = float(cat_cfg.get("weight", 0.0))
        max_score = float(cat_cfg.get("max_score", weight))
        bonus = float(cat_cfg.get("bonus_per_extra_term", 0.03))
        if not (0.0 <= weight <= 1.0 and 0.0 <= max_score <= 1.0 and weight <= max_score):
            raise ValueError(
                f"Trọng số không hợp lệ ở nhóm '{cat_name}': weight={weight}, max_score={max_score}"
            )

        raw_terms = cat_cfg.get("terms")
        if not isinstance(raw_terms, list):
            raise ValueError(f"Nhóm '{cat_name}' phải có 'terms' dạng list")

        normalized_terms: list[str] = []
        seen_terms: set[str] = set()
        for item in raw_terms:
            if not isinstance(item, str) or not item.strip():
                raise ValueError(f"Từ không hợp lệ trong nhóm '{cat_name}'")
            clean_item = unicodedata.normalize("NFC", item.strip().lower())
            if clean_item not in seen_terms:
                seen_terms.add(clean_item)
                normalized_terms.append(clean_item)

        # Sắp xếp giảm dần theo độ dài để cụm đa từ khớp trước từ đơn
        normalized_terms.sort(key=len, reverse=True)
        compiled_terms = tuple(
            (term, _compile_unicode_boundary_pattern(term)) for term in normalized_terms
        )

        raw_obf_only = cat_cfg.get("obfuscated_only_terms", [])
        if not isinstance(raw_obf_only, list):
            raise ValueError(f"Nhóm '{cat_name}' có 'obfuscated_only_terms' không phải list")
        obf_only_set = frozenset(
            unicodedata.normalize("NFC", str(t).strip().lower())
            for t in raw_obf_only
            if str(t).strip()
        )
        compiled_obf_only = {
            term: _compile_unicode_boundary_pattern(term) for term in obf_only_set
        }

        raw_signals = cat_cfg.get("signals", [])
        if not isinstance(raw_signals, list):
            raise ValueError(f"Nhóm '{cat_name}' có 'signals' không phải list")
        signals = tuple(str(s).strip() for s in raw_signals if str(s).strip())

        categories[cat_name] = LexiconEntryCategory(
            name=cat_name,
            description=str(cat_cfg.get("description", "")).strip(),
            weight=weight,
            max_score=max_score,
            bonus_per_extra_term=bonus,
            signals=signals,
            terms=tuple(normalized_terms),
            compiled_terms=compiled_terms,
            obfuscated_only_terms=obf_only_set,
            compiled_obfuscated_only_terms=compiled_obf_only,
            is_context_only=bool(cat_cfg.get("is_context_only", False)),
        )

    raw_whitelist = raw_data.get("safe_whitelist_phrases", [])
    if not isinstance(raw_whitelist, list):
        raise ValueError("Trường 'safe_whitelist_phrases' phải là list")

    whitelist_phrases = sorted(
        {
            unicodedata.normalize("NFC", str(p).strip().lower())
            for p in raw_whitelist
            if isinstance(p, str) and p.strip()
        },
        key=len,
        reverse=True,
    )
    compiled_whitelist = tuple(_compile_unicode_boundary_pattern(p) for p in whitelist_phrases)

    return ToxicLexicon(
        lexicon_version=lexicon_version,
        language=language,
        updated_at=updated_at,
        description=description,
        categories=categories,
        safe_whitelist_phrases=tuple(whitelist_phrases),
        compiled_whitelist=compiled_whitelist,
    )


@lru_cache(maxsize=4)
def _load_lexicon_cached(resolved_path: str) -> ToxicLexicon:
    path = Path(resolved_path)
    if not path.is_file():
        raise FileNotFoundError(f"Không tìm thấy tệp từ điển lexicon tại: {path}")
    raw_data = json.loads(path.read_text(encoding="utf-8"))
    return _validate_and_build_lexicon(raw_data)


def load_lexicon(path: str | Path | None = None) -> ToxicLexicon:
    """Nạp và cache singleton đối tượng ToxicLexicon từ tệp JSON."""
    target = Path(path) if path is not None else DEFAULT_LEXICON_PATH
    return _load_lexicon_cached(str(target.resolve()))


def _mask_whitelist(text: str, patterns: tuple[re.Pattern[str], ...]) -> str:
    """Che đơn vị đo (dm, cc) sau chữ số và cụm whitelist, giữ nguyên vị trí span."""
    if not text:
        return text
    masked = _NUMERIC_UNIT_DM_CC_RE.sub(lambda m: " " * (m.end() - m.start()), text)
    if not patterns:
        return masked
    for pattern in patterns:
        masked = pattern.sub(lambda m: " " * (m.end() - m.start()), masked)
    return masked


def _span_overlaps(start: int, end: int, occupied: list[tuple[int, int]]) -> bool:
    for occ_start, occ_end in occupied:
        if start < occ_end and end > occ_start:
            return True
    return False


class ToxicLexiconMatcher:
    """Bộ đối chiếu từ điển biên từ Unicode có chống false positive bằng whitelist."""

    def __init__(self, lexicon: ToxicLexicon | None = None) -> None:
        self._lexicon = lexicon or load_lexicon()

    @property
    def lexicon(self) -> ToxicLexicon:
        return self._lexicon

    def match(self, text_or_result: str | NormalizedTextResult | None) -> LexiconMatchResult:
        if isinstance(text_or_result, NormalizedTextResult):
            norm = text_or_result
        else:
            norm = normalize_text(text_or_result)

        if not norm.normalized_text and not norm.deobfuscated_text:
            return LexiconMatchResult(lexicon_version=self._lexicon.lexicon_version)

        # Che đơn vị đo (10 dm, 50 cc) và cụm an toàn ("lon sữa", "nguyên tố cl"...) trước khi quét
        has_distinct_norm = norm.deobfuscated_text != norm.normalized_text
        masked_deob = _mask_whitelist(norm.deobfuscated_text, self._lexicon.compiled_whitelist)
        masked_norm = (
            _mask_whitelist(norm.normalized_text, self._lexicon.compiled_whitelist)
            if has_distinct_norm
            else masked_deob
        )

        ordered_names = [n for n in _CATEGORY_PRIORITY if n in self._lexicon.categories]
        ordered_names.extend(n for n in self._lexicon.categories if n not in ordered_names)

        matched_terms: list[str] = []
        seen_terms: set[str] = set()
        matched_categories: list[str] = []
        category_hits: dict[str, list[str]] = {}
        signals: list[str] = []
        seen_signals: set[str] = set()

        occupied_norm: list[tuple[int, int]] = []
        occupied_deob: list[tuple[int, int]] = []
        triggered_obfuscation_match = False

        def _add_signal(sig: str) -> None:
            if sig not in seen_signals:
                seen_signals.add(sig)
                signals.append(sig)

        def _record_hit(cat_name: str, term: str) -> None:
            category_hits.setdefault(cat_name, [])
            if term not in category_hits[cat_name]:
                category_hits[cat_name].append(term)
            if term not in seen_terms:
                seen_terms.add(term)
                matched_terms.append(term)

        # Tập từ đã bị lách luật (vd: l0n -> lon, c@c -> cac, n-g-u -> ngu)
        obfuscated_token_set = set(norm.obfuscated_tokens)

        for cat_name in ordered_names:
            cat = self._lexicon.categories[cat_name]

            # 1. Quét trên deobfuscated_text (bắt biến thể đ.m, v.c.l, n-g-u, đ m)
            for term, pattern in cat.compiled_terms:
                for m in pattern.finditer(masked_deob):
                    if _span_overlaps(m.start(), m.end(), occupied_deob):
                        continue
                    occupied_deob.append((m.start(), m.end()))
                    _record_hit(cat_name, term)
                    if "*" in term or term in obfuscated_token_set:
                        triggered_obfuscation_match = True

            # 2. Quét bổ sung trên normalized_text khi khác với deobfuscated_text
            if has_distinct_norm:
                for term, pattern in cat.compiled_terms:
                    for m in pattern.finditer(masked_norm):
                        if _span_overlaps(m.start(), m.end(), occupied_norm):
                            continue
                        occupied_norm.append((m.start(), m.end()))
                        # Tránh đếm 2 category cho 1 biến thể (v*c*l đã khớp vcl ở severe_profanity)
                        collapsed_term = _SEP_STRIP_RE.sub("", term)
                        if term not in seen_terms and collapsed_term not in seen_terms:
                            _record_hit(cat_name, term)
                        if "*" in term:
                            triggered_obfuscation_match = True

            # 3. Các từ chỉ khớp khi phát sinh từ hành vi lách luật (l0n, c@c, đ3o, n-g-u...)
            if cat.compiled_obfuscated_only_terms and obfuscated_token_set:
                for obf_tok in norm.obfuscated_tokens:
                    tok_pattern = cat.compiled_obfuscated_only_terms.get(obf_tok)
                    if tok_pattern is not None and obf_tok not in seen_terms:
                        # Đảm bảo token đó vẫn còn tồn tại trong chuỗi sau khi che whitelist
                        m = tok_pattern.search(masked_deob)
                        if m is not None and not _span_overlaps(m.start(), m.end(), occupied_deob):
                            occupied_deob.append((m.start(), m.end()))
                            _record_hit(cat_name, obf_tok)
                            triggered_obfuscation_match = True

        # Tổng hợp danh sách nhóm khớp, tín hiệu và điểm số advisory
        non_context_scores: list[float] = []
        context_only_scores: list[float] = []

        for cat_name in ordered_names:
            hits = category_hits.get(cat_name)
            if not hits:
                continue
            cat = self._lexicon.categories[cat_name]
            matched_categories.append(cat_name)
            for sig in cat.signals:
                _add_signal(sig)

            cat_score = min(
                cat.max_score,
                cat.weight + cat.bonus_per_extra_term * (len(hits) - 1),
            )
            if cat.is_context_only:
                context_only_scores.append(cat_score)
            else:
                non_context_scores.append(cat_score)

        # Chỉ phát tín hiệu obfuscation_detected khi lách luật dẫn đến khớp từ điển
        if (norm.has_obfuscation and matched_terms) or triggered_obfuscation_match:
            _add_signal("obfuscation_detected")

        if non_context_scores:
            base_score = max(non_context_scores)
            multi_cat_bonus = 0.03 * (len(non_context_scores) - 1)
            obf_bonus = 0.03 if "obfuscation_detected" in seen_signals else 0.0
            final_score = min(0.95, base_score + multi_cat_bonus + obf_bonus)
        elif context_only_scores:
            # Từ đa nghĩa theo ngữ cảnh tuyệt đối bị chặn trần <= 0.30, không gây chặn oan
            final_score = min(0.30, max(context_only_scores))
        else:
            final_score = 0.0

        return LexiconMatchResult(
            lexicon_version=self._lexicon.lexicon_version,
            matched_terms=matched_terms,
            matched_categories=matched_categories,
            lexicon_score=round(final_score, 4),
            signals=signals,
        )


@lru_cache(maxsize=4)
def _get_default_matcher(resolved_path: str | None) -> ToxicLexiconMatcher:
    lexicon = load_lexicon(resolved_path)
    return ToxicLexiconMatcher(lexicon)


def match_lexicon(
    text_or_result: str | NormalizedTextResult | None,
    lexicon_path: str | Path | None = None,
) -> LexiconMatchResult:
    """Hàm tiện ích quét từ điển bằng singleton matcher được cache trong bộ nhớ."""
    resolved = str(Path(lexicon_path).resolve()) if lexicon_path is not None else None
    return _get_default_matcher(resolved).match(text_or_result)

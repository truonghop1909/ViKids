"""Pipeline chuẩn hóa văn bản tiếng Việt và quét từ điển có phiên bản."""

from .lexicon import (
    LexiconEntryCategory,
    LexiconMatchResult,
    ToxicLexicon,
    ToxicLexiconMatcher,
    load_lexicon,
    match_lexicon,
)
from .normalizer import (
    NormalizedTextResult,
    compute_normalized_text_hash,
    normalize_text,
    strip_vietnamese_accents,
)

__all__ = [
    "LexiconEntryCategory",
    "LexiconMatchResult",
    "NormalizedTextResult",
    "ToxicLexicon",
    "ToxicLexiconMatcher",
    "compute_normalized_text_hash",
    "load_lexicon",
    "match_lexicon",
    "normalize_text",
    "strip_vietnamese_accents",
]

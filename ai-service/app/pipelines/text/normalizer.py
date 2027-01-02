"""Bộ chuẩn hóa văn bản tiếng Việt dùng chung cho Training và Inference.

Dùng duy nhất Python stdlib để giữ CI nhẹ và đảm bảo nhất quán tuyệt đối
giữa huấn luyện (training/) và suy luận (app/), chống training-serving skew.
"""

from __future__ import annotations

from dataclasses import dataclass, field
import hashlib
import re
import unicodedata

# Phiên bản bộ chuẩn hóa văn bản tiếng Việt ghi vào metadata model để đồng bộ Training–Serving
NORMALIZER_VERSION = "vi-normalizer-v1"

# Ký tự vô hình / zero-width thường bị lợi dụng để chia tách từ cấm (lách bộ lọc).
# Chỉ xóa ZWJ (\u200d) khi kẹp giữa hai chữ/số để bảo toàn emoji (🤷‍♀️, 🙆🏻‍♀️, 👨‍👩‍👧‍👦).
_ZERO_WIDTH_RE = re.compile(
    r"[\u200b\u200c\u200e\u200f\u202a-\u202e\u2060-\u206f\ufeff\u00ad\u034f\u061c\u180e]"
    r"|(?<=[a-zà-ỹ0-9])\u200d+(?=[a-zà-ỹ0-9])",
    re.IGNORECASE,
)
_WHITESPACE_RE = re.compile(r"\s+")
_URL_RE = re.compile(r"(?:https?://|www\.)\S+", re.IGNORECASE)
# Chỉ khớp @mention đứng độc lập (kể cả tên tiếng Việt có dấu) để không nuốt '@' giữa từ (c@c, r@c)
_MENTION_RE = re.compile(r"(?<![a-zA-ZÀ-ỹ0-9_@])@[a-zA-ZÀ-ỹ0-9_][a-zA-ZÀ-ỹ0-9._-]{1,63}")
# Chuỗi chữ số lặp bất thường (>= 5 chữ số giống nhau)
_REPEATED_DIGIT_RE = re.compile(r"(?<!\w)(\d)\1{4,}(?!\w)")
# Chuẩn hóa dấu câu lặp quá mức nhưng vẫn giữ dấu câu cảm xúc (!, ?, ...) cho Transformer
_EXCESS_BANG_RE = re.compile(r"!{2,}")
_EXCESS_QUESTION_RE = re.compile(r"\?{2,}")
_EXCESS_DOT_RE = re.compile(r"\.{4,}")
# Ký tự chữ cái lặp liên tiếp >= 3 lần (tiếng Việt chuẩn không có 3 chữ cái giống nhau liền kề)
_ELONGATED_CHAR_RE = re.compile(r"([a-zà-ỹ])\1{2,}", re.IGNORECASE)
# Nguyên âm có dấu thanh kéo dài bằng chính nguyên âm gốc không dấu (vd: quáaaaa, chóooo, nhéeee)
# Không gom 'ứ' + 'u' để bảo toàn từ hợp lệ như "cứu", "nghiên cứu"
_ACCENTED_VOWEL_ELONGATED_RE = re.compile(
    r"([àáảãạ])a{2,}"
    r"|([ằắẳẵặ])ă{2,}"
    r"|([ầấẩẫậ])â{2,}"
    r"|([èéẻẽẹ])e{2,}"
    r"|([ềếểễệ])ê{2,}"
    r"|([ìíỉĩị])i{2,}"
    r"|([òóỏõọ])o{2,}"
    r"|([ồốổỗộ])ô{2,}"
    r"|([ờớởỡợ])ơ{2,}"
    r"|([ùúủũụ])u{2,}"
    r"|([ừứửữự])ư{2,}"
    r"|([ỳýỷỹỵ])y{2,}",
    re.IGNORECASE,
)
_XOONG_ELONGATED_RE = re.compile(r"\b([xbs])o{3,}ng\b", re.IGNORECASE)
_DOUBLE_M_SLANG_RE = re.compile(r"\b(đ|d|c|cl)m{3,}\b", re.IGNORECASE)

# Tách chữ cái đơn bị chèn dấu phân tách (đ.m, n-g-u, v.c.l, d_m_m)
_SEP_SINGLE_CHAR_RE = re.compile(
    r"(?<![a-zà-ỹ0-9])"
    r"([a-zà-ỹ@013457!$])"
    r"(?:\s*[.\-_*~|/]+\s*([a-zà-ỹ@013457!$])){1,10}"
    r"(?![a-zà-ỹ0-9])",
    re.IGNORECASE,
)
# Tách từng chữ cái bằng khoảng trắng (>= 3 chữ đơn liên tiếp như "n g u", "v c l", "đ c m")
_SPACE_SINGLE_3PLUS_RE = re.compile(
    r"(?<![a-zà-ỹ0-9])"
    r"([a-zà-ỹ])(?:\s+([a-zà-ỹ])){2,8}"
    r"(?![a-zà-ỹ0-9])",
    re.IGNORECASE,
)
# Chỉ gom cặp 2 chữ đơn cách khoảng trắng hoặc dấu phân tách thuộc tập viết tắt lách luật đã biết
_SPACE_SINGLE_2_KNOWN = frozenset({"đm", "dm", "vl", "cc", "cl", "đụ"})
_SPACE_SINGLE_2_RE = re.compile(
    r"(?<![a-zà-ỹ0-9])([a-zà-ỹ])\s+([a-zà-ỹ])(?![a-zà-ỹ0-9])",
    re.IGNORECASE,
)
# Tập viết tắt thuần phụ âm thực sự là ngôn từ tục/lách luật (tránh gom tên viết tắt Đ.M.Q, T.H.P.T)
_KNOWN_CONSONANT_OBFUSCATIONS = frozenset(
    {
        "đm",
        "dm",
        "đmm",
        "dmm",
        "đcm",
        "dcm",
        "đkm",
        "dkm",
        "vcl",
        "vkl",
        "clm",
        "clmm",
        "cmm",
        "vl",
        "cc",
        "cl",
        "sml",
        "đbrr",
        "dbrr",
        "djt",
        "đjt",
        "clgt",
        "wtf",
        "stfu",
        "fck",
    }
)
# Nguyên âm tiếng Việt (loại trừ đ/Đ) để nhận diện âm tiết hoàn chỉnh vs mảnh tách ký tự
_HAS_VI_VOWEL_RE = re.compile(
    r"[aeiouyàáảãạăằắẳẵặâầấẩẫậèéẻẽẹêềếểễệìíỉĩịòóỏõọôồốổỗộơờớởỡợùúủũụưừứửữựỳýỷỹỵ]",
    re.IGNORECASE,
)
_COMMON_DOT_ABBREVS = frozenset(
    {
        "tp.hcm",
        "t.p",
        "c.ty",
        "m.n",
        "v.v",
        "s.d.t",
        "s.đ.t",
        "t.h.p.t",
        "t.h.c.s",
        "h.c.m",
        "k.o",
        "d.c",
        "đ.c",
        "n.y",
        "b.n",
        "t.g",
        "h.n",
        "p.s",
        "e.g",
        "i.e",
    }
)
_COMMON_TLDS = frozenset(
    {
        "vn",
        "com",
        "net",
        "org",
        "edu",
        "gov",
        "io",
        "co",
        "me",
        "info",
        "biz",
        "tv",
        "ai",
        "app",
        "dev",
        "gg",
        "ly",
        "xyz",
        "top",
        "site",
        "online",
        "store",
        "shop",
        "tech",
        "uk",
        "us",
        "jp",
        "kr",
        "cn",
        "sg",
        "au",
        "de",
        "fr",
    }
)
_EMAIL_RE = re.compile(r"^[a-z0-9._%+-]+@[a-z0-9.-]+\.[a-z]{2,}$", re.IGNORECASE)
# Loại bỏ dấu chấm/gạch dưới chèn lạc lõng vào giữa một từ (vd: n.gu, đ.éo, l_ồn)
# Không khớp liền kề '@' để bảo toàn địa chỉ email (vd: ban.hoc@gmail.com)
_INTERNAL_DOT_UNDERSCORE_RE = re.compile(
    r"(?<![a-zà-ỹ0-9@])([a-zà-ỹ]+(?:[._][a-zà-ỹ]+)+)(?![a-zà-ỹ0-9@])",
    re.IGNORECASE,
)

# Nhận diện token leetspeak nghi vấn: trộn chữ cái với ký tự thay thế (@, 0, 1, !, 3, $, 4, 5, 7)
_TOKEN_WITH_PUNCT_RE = re.compile(r"[^\s]+")
_HAS_LETTER_RE = re.compile(r"[a-zà-ỹ]", re.IGNORECASE)
_HAS_LEET_CHAR_RE = re.compile(r"[@01!3$457]")
_EDGE_NON_CORE_RE = re.compile(r"^([^a-zà-ỹ0-9@$]*)(.*?)([^a-zà-ỹ0-9@$]*)$", re.IGNORECASE)
_LEET_SUBSPLIT_RE = re.compile(r"([/\-.=()\[\],;:+])")
_LEET_INTERNAL_BANG_RE = re.compile(r"(?<=[a-zà-ỹ])!(?=[a-zà-ỹ])", re.IGNORECASE)
_BENIGN_ALNUM_RE = re.compile(
    r"^(?:"
    r"[1-9]\d*[a-z]\d*"
    r"|\d+(?:[.,]\d+)?(?:k|m|g|kg|cm|mm|dm|km|h|p|s|l|ml|cc|gb|mb|tb|kb|d|đ|vnđ|vnd|tr|tỷ|tỉ|ty|ti|triệu|trieu|ngàn|ngan|nghìn|nghin|phút|phut|giờ|gio|giây|giay|like|sub|view|st|nd|rd|th)"
    r"|\d{1,2}h\d{1,2}p?"
    r"|2k\d{1,2}"
    r"|in4"
    r"|[a-z]{1,8}\d{2,4}(?:\.\d+)?"
    r"|(?:vtv|htv|vtc|thvl|ps|mp|ip|usb|ddr|wifi|hd|v|p|k|q|c|b|a|l|t|h|u|f|g|r|s|x)\d(?:\.\d+)?"
    r"|(?:h2o|h2o2|h2s|h2so4|h2co3|h3po4|hno3|co2|so2|so3|no2|n2o|o2|o3|h2|n2|cl2|nh3|ch4|c2h5oh|c6h12o6|fe2o3|fe3o4|al2o3|caco3|na2co3|nahco3|cuso4|baso4|bacl2|mgcl2|cacl2|kclo3|kmno4)"
    r")$",
    re.IGNORECASE,
)
_LEET_TRANSLATION = str.maketrans(
    {
        "@": "a",
        "0": "o",
        "1": "i",
        "3": "e",
        "$": "s",
        "4": "a",
        "5": "s",
        "7": "t",
    }
)

# Bảng teencode giữ nguyên ngữ nghĩa câu cho mô hình Transformer (ViSoBERT/PhoBERT/TF-IDF)
_TRANSFORMER_TEENCODE_MAP: dict[str, str] = {
    "ko": "không",
    "k": "không",
    "kh": "không",
    "hok": "không",
    "hk": "không",
    "khg": "không",
    "k0": "không",
    "đc": "được",
    "dc": "được",
    "vs": "với",
    "ng": "người",
    "ngta": "người ta",
    "nta": "người ta",
    "mn": "mọi người",
    "mng": "mọi người",
    "cx": "cũng",
    "bt": "bình thường",
    "bth": "bình thường",
    "mk": "mình",
    "mik": "mình",
    "mjh": "mình",
    "bn": "bạn",
    "j": "gì",
    "gj": "gì",
    "zì": "gì",
    "r": "rồi",
    "ntn": "như thế nào",
    "nc": "nói chuyện",
    "nch": "nói chuyện",
    "kb": "kết bạn",
    "ib": "nhắn tin",
    "tks": "cảm ơn",
    "ths": "cảm ơn",
    "sr": "xin lỗi",
    "sry": "xin lỗi",
    "bik": "biết",
    "bit": "biết",
    "thik": "thích",
    "thík": "thích",
    "zậy": "vậy",
    "zay": "vậy",
    "wa": "quá",
    "wá": "quá",
    "lun": "luôn",
    "nhìu": "nhiều",
    "chx": "chưa",
    "đag": "đang",
    "dag": "đang",
    "trg": "trong",
    "nma": "nhưng mà",
    "nhg": "nhưng",
    "trc": "trước",
    "bh": "bây giờ",
    "hqua": "hôm qua",
    "hnay": "hôm nay",
    "ny": "người yêu",
    "m": "mày",
    "t": "tao",
}

# Bảng mở rộng thêm dành riêng cho deobfuscated_text phục vụ lexicon matcher
_LEXICON_EXTRA_TEENCODE_MAP: dict[str, str] = {
    "đéo": "đéo",
    "đm": "đm",
    "dm": "dm",
    "dmm": "dmm",
    "đmm": "đmm",
    "đcm": "đcm",
    "dcm": "dcm",
    "vkl": "vkl",
    "vcl": "vcl",
    "loz": "loz",
    "clgt": "cl",
    "đkm": "đkm",
    "dkm": "dkm",
    "djt": "djt",
    "đjt": "djt",
    "nguu": "ngu",
    "occho": "óc chó",
    "dongu": "đồ ngu",
    "suxvat": "súc vật",
    "matday": "mất dạy",
    "vohoc": "vô học",
    "racruoi": "rác rưởi",
    "ditme": "dit me",
    "duma": "du ma",
}


_CONTEXT_SENSITIVE_SINGLE_CHAR_TEENCODE = frozenset({"m", "t", "k", "r"})
_INITIAL_DOT_SINGLE_CHAR_TEENCODE = frozenset({"m", "t", "k"})
_PRECEDED_BY_NUMBER_RE = re.compile(r"(?<![a-zà-ỹ])\d+(?:[.,]\d+)?\s+$")
_PRECEDED_BY_MATH_OR_BRACKET_RE = re.compile(r"[=+\-*/^<>≤≥×÷(\[]\s*$")
_FOLLOWED_BY_MATH_OR_BRACKET_RE = re.compile(r"^\s*[=+\-*/^<>≤≥×÷()\[\]]")
_FOLLOWED_BY_DOT_RE = re.compile(r"^\.")
_PRECEDED_BY_LETTER_BANG_RE = re.compile(r"[a-zà-ỹ]!$")


def _build_word_boundary_map_regex(mapping: dict[str, str]) -> re.Pattern[str]:
    escaped = sorted((re.escape(k) for k in mapping), key=len, reverse=True)
    return re.compile(
        r"(?<![a-zà-ỹ0-9_*\-./])("
        + "|".join(escaped)
        + r")(?![a-zà-ỹ0-9_*\-/])(?!\.[a-zà-ỹ])"
    )


_TRANSFORMER_TEENCODE_RE = _build_word_boundary_map_regex(_TRANSFORMER_TEENCODE_MAP)
_LEXICON_EXTRA_TEENCODE_RE = _build_word_boundary_map_regex(_LEXICON_EXTRA_TEENCODE_MAP)


@dataclass(frozen=True)
class NormalizedTextResult:
    """Kết quả chuẩn hóa văn bản với cả biến thể cho Transformer và cho Lexicon."""

    raw_text: str
    normalized_text: str
    ascii_folded_text: str
    deobfuscated_text: str
    applied_rules: list[str] = field(default_factory=list)
    has_teencode: bool = False
    has_obfuscation: bool = False
    obfuscated_tokens: list[str] = field(default_factory=list)


def strip_vietnamese_accents(text: str) -> str:
    """Chuyển chuỗi tiếng Việt sang dạng không dấu ASCII-folded (xử lý đúng chữ đ/Đ)."""
    if not text:
        return ""
    replaced = text.replace("đ", "d").replace("Đ", "D")
    decomposed = unicodedata.normalize("NFD", replaced)
    stripped = "".join(ch for ch in decomposed if unicodedata.category(ch) != "Mn")
    return unicodedata.normalize("NFC", stripped)


def _collapse_elongated_chars(text: str) -> tuple[str, bool]:
    changed = False

    def _replace_xoong(match: re.Match[str]) -> str:
        nonlocal changed
        changed = True
        return f"{match.group(1)}oong"

    def _replace_double_m(match: re.Match[str]) -> str:
        nonlocal changed
        changed = True
        return f"{match.group(1)}mm"

    def _replace_generic(match: re.Match[str]) -> str:
        nonlocal changed
        changed = True
        ch = match.group(1)
        # Giữ "kk" (tiếng cười) và "zz" (ngủ) để không biến nhầm thành teencode "k" -> "không"
        if ch in ("k", "z"):
            return ch * 2
        return ch

    def _replace_accented_vowel(match: re.Match[str]) -> str:
        nonlocal changed
        changed = True
        return next(g for g in match.groups() if g is not None)

    result = _XOONG_ELONGATED_RE.sub(_replace_xoong, text)
    result = _DOUBLE_M_SLANG_RE.sub(_replace_double_m, result)
    result = _ACCENTED_VOWEL_ELONGATED_RE.sub(_replace_accented_vowel, result)
    result = _ELONGATED_CHAR_RE.sub(_replace_generic, result)
    return result, changed


def _translate_leetspeak(text: str) -> str:
    """Giải mã leetspeak an toàn: chỉ biến '!' -> 'i' khi kẹp giữa hai chữ cái."""
    converted = _LEET_INTERNAL_BANG_RE.sub("i", text)
    return converted.translate(_LEET_TRANSLATION)


def _expand_teencode(
    text: str, mapping: dict[str, str], pattern: re.Pattern[str]
) -> tuple[str, bool]:
    replaced = False

    def _sub(match: re.Match[str]) -> str:
        nonlocal replaced
        token = match.group(1)
        target = mapping.get(token, token)
        if target == token:
            return token
        if token in _CONTEXT_SENSITIVE_SINGLE_CHAR_TEENCODE:
            before = text[: match.start()]
            after = text[match.end() :]
            if (
                _PRECEDED_BY_NUMBER_RE.search(before)
                or _PRECEDED_BY_MATH_OR_BRACKET_RE.search(before)
                or _FOLLOWED_BY_MATH_OR_BRACKET_RE.match(after)
                or _PRECEDED_BY_LETTER_BANG_RE.search(before)
                or (
                    token in _INITIAL_DOT_SINGLE_CHAR_TEENCODE
                    and _FOLLOWED_BY_DOT_RE.match(after)
                )
            ):
                return token
        replaced = True
        return target

    return pattern.sub(_sub, text), replaced


def _deobfuscate_separators(text: str) -> tuple[str, list[str]]:
    """Gom các ký tự đơn bị tách bằng dấu chấm/gạch ngang/khoảng trắng (đ.m, n-g-u, v.c.l, đ m)."""
    obfuscated_tokens: list[str] = []

    def _collapse_sep_chars(match: re.Match[str]) -> str:
        raw_chunk = match.group(0)
        # Giữ nguyên cụm chỉ chứa chữ số như 1.5, 3.14 hoặc ký hiệu có '*' che nguyên âm (đ*t, l*n)
        if not _HAS_LETTER_RE.search(raw_chunk):
            return raw_chunk
        if "*" in raw_chunk and len(re.findall(r"[a-zà-ỹ0-9]", raw_chunk, re.IGNORECASE)) <= 2:
            return raw_chunk
        compact = re.sub(r"[\s.\-_*~|/]+", "", raw_chunk)
        if len(compact) < 2:
            return raw_chunk
        # Với cụm 2 ký tự đơn (vd: t.p, m.n, v.v, s / t), chỉ gom nếu thuộc tập lách luật đã biết
        if len(compact) == 2:
            if compact in _SPACE_SINGLE_2_KNOWN:
                obfuscated_tokens.append(compact)
                return compact
            return raw_chunk
        # Với cụm >= 3 ký tự thuần phụ âm (vd: Đ.M.Q, T.H.P.T), chỉ gom nếu là viết tắt tục đã biết
        translated = _translate_leetspeak(compact)
        if (
            not _HAS_VI_VOWEL_RE.search(translated)
            and translated not in _KNOWN_CONSONANT_OBFUSCATIONS
        ):
            return raw_chunk
        obfuscated_tokens.append(compact)
        return compact

    result = _SEP_SINGLE_CHAR_RE.sub(_collapse_sep_chars, text)

    def _collapse_internal_dots(match: re.Match[str]) -> str:
        raw_chunk = match.group(1)
        if raw_chunk in _COMMON_DOT_ABBREVS:
            return raw_chunk
        parts = re.split(r"[._]", raw_chunk)
        # Không gom tên miền (edu.vn, fb.com, google.com...)
        if "." in raw_chunk and parts[-1] in _COMMON_TLDS:
            return raw_chunk
        compact = "".join(parts)
        if compact == raw_chunk or len(compact) > 8:
            return raw_chunk
        # Chỉ gom khi có dấu hiệu tách ký tự rõ ràng vào 1 từ ngắn (ít nhất 1 mảnh thiếu nguyên âm)
        # để không gom 2 âm tiết hoàn chỉnh do quên dấu cách sau dấu chấm (đâu.pải, bo.moi)
        has_vowelless_part = any(not _HAS_VI_VOWEL_RE.search(p) for p in parts)
        if not has_vowelless_part:
            return raw_chunk
        # Nếu mọi mảnh đều không có nguyên âm (tp.hcm, đ.m.q), chỉ gom khi là từ lách luật đã biết
        all_vowelless = all(not _HAS_VI_VOWEL_RE.search(p) for p in parts)
        if all_vowelless and compact not in _KNOWN_CONSONANT_OBFUSCATIONS:
            return raw_chunk
        obfuscated_tokens.append(compact)
        return compact

    result = _INTERNAL_DOT_UNDERSCORE_RE.sub(_collapse_internal_dots, result)

    def _collapse_spaced_3plus(match: re.Match[str]) -> str:
        raw_chunk = match.group(0)
        compact = re.sub(r"\s+", "", raw_chunk)
        # Không xem chuỗi lặp cùng 1 chữ cái (vd: "ộ ộ ộ ộ", "a a a") là lách luật tách từ
        if len(set(compact)) <= 1:
            return raw_chunk
        obfuscated_tokens.append(compact)
        return compact

    result = _SPACE_SINGLE_3PLUS_RE.sub(_collapse_spaced_3plus, result)

    def _collapse_spaced_2_known(match: re.Match[str]) -> str:
        pair = f"{match.group(1)}{match.group(2)}"
        if pair in _SPACE_SINGLE_2_KNOWN:
            obfuscated_tokens.append(pair)
            return pair
        return match.group(0)

    result = _SPACE_SINGLE_2_RE.sub(_collapse_spaced_2_known, result)
    return result, obfuscated_tokens


def _decode_leetspeak_tokens(text: str) -> tuple[str, list[str]]:
    """Giải mã leetspeak trong token nghi vấn trộn chữ và số/ký hiệu (@,0,1,!,3,$,4,5,7)."""
    decoded_tokens: list[str] = []

    def _decode_part(part: str) -> str:
        if not part:
            return part
        if not (_HAS_LETTER_RE.search(part) and _HAS_LEET_CHAR_RE.search(part)):
            return part
        if _BENIGN_ALNUM_RE.match(part):
            return part
        decoded = _translate_leetspeak(part)
        if decoded != part:
            decoded_tokens.append(decoded)
            return decoded
        return part

    def _replace_token(match: re.Match[str]) -> str:
        token = match.group(0)
        if token in ("<url>", "<user>", "<num>"):
            return token

        # Tách sạch dấu câu, emoji và ký tự ngoài bảng chữ-số-leet ở hai đầu token
        edge_match = _EDGE_NON_CORE_RE.match(token)
        if edge_match is None:
            return token
        prefix, core, suffix = edge_match.groups()
        if not core:
            return token
        # Bảo toàn địa chỉ email (vd: ban.hoc@gmail.com)
        if _EMAIL_RE.fullmatch(core):
            return token

        if _LEET_SUBSPLIT_RE.search(core):
            subparts = _LEET_SUBSPLIT_RE.split(core)
            rebuilt = "".join(
                sp if _LEET_SUBSPLIT_RE.fullmatch(sp) else _decode_part(sp)
                for sp in subparts
            )
            if rebuilt != core:
                return f"{prefix}{rebuilt}{suffix}"
            return token

        decoded = _decode_part(core)
        if decoded != core:
            return f"{prefix}{decoded}{suffix}"
        return token

    result = _TOKEN_WITH_PUNCT_RE.sub(_replace_token, text)
    return result, decoded_tokens


def _extract_zero_width_tokens(text: str) -> list[str]:
    """Trích xuất token sạch từ các cụm bị chèn ký tự zero-width để lách bộ lọc."""
    tokens: list[str] = []
    for raw_token in _TOKEN_WITH_PUNCT_RE.findall(text):
        if not _ZERO_WIDTH_RE.search(raw_token):
            continue
        subparts = (
            _LEET_SUBSPLIT_RE.split(raw_token)
            if _LEET_SUBSPLIT_RE.search(raw_token)
            else [raw_token]
        )
        for subpart in subparts:
            if not subpart or not _ZERO_WIDTH_RE.search(subpart):
                continue
            cleaned = _ZERO_WIDTH_RE.sub("", subpart).lower()
            edge_match = _EDGE_NON_CORE_RE.match(cleaned)
            core = edge_match.group(2) if edge_match is not None else cleaned
            if len(core) >= 2 and _HAS_LETTER_RE.search(core):
                tokens.append(core)
    return tokens


def normalize_text(text: str | None) -> NormalizedTextResult:
    """Chuẩn hóa văn bản tiếng Việt và sinh đầy đủ biến thể cho Transformer & Lexicon."""
    raw = text if isinstance(text, str) else ""
    if not raw:
        return NormalizedTextResult(
            raw_text="",
            normalized_text="",
            ascii_folded_text="",
            deobfuscated_text="",
            applied_rules=[],
            has_teencode=False,
            has_obfuscation=False,
            obfuscated_tokens=[],
        )

    applied_rules: list[str] = []
    has_obfuscation = False
    obfuscated_tokens: list[str] = []

    # 1. Chuẩn hóa Unicode NFC (gom dấu tổ hợp tiếng Việt)
    working = unicodedata.normalize("NFC", raw)
    if working != raw:
        applied_rules.append("unicode_nfc")

    # 2. Loại bỏ ký tự vô hình / zero-width (chống lách luật bằng ký tự ẩn)
    zw_tokens = _extract_zero_width_tokens(working)
    cleaned_zw = _ZERO_WIDTH_RE.sub("", working)
    if cleaned_zw != working:
        applied_rules.append("zero_width_removed")
        has_obfuscation = True
        obfuscated_tokens.extend(zw_tokens)
        working = cleaned_zw

    # 3. Hạ chữ thường & chuẩn hóa khoảng trắng
    lowered = working.lower()
    if lowered != working:
        applied_rules.append("lowercased")
    ws_cleaned = _WHITESPACE_RE.sub(" ", lowered).strip()
    if ws_cleaned != lowered:
        applied_rules.append("whitespace_normalized")
    working = ws_cleaned

    # 4. Chuẩn hóa URL, @mention và chuỗi số lặp bất thường
    url_replaced = _URL_RE.sub("<url>", working)
    if url_replaced != working:
        applied_rules.append("url_normalized")
        working = url_replaced

    mention_replaced = _MENTION_RE.sub("<user>", working)
    if mention_replaced != working:
        applied_rules.append("mention_normalized")
        working = mention_replaced

    digit_replaced = _REPEATED_DIGIT_RE.sub("<num>", working)
    if digit_replaced != working:
        applied_rules.append("repeated_digits_normalized")
        working = digit_replaced

    # 5. Giữ dấu câu cảm xúc cơ bản nhưng thu gọn chuỗi dấu lặp quá mức
    punct_cleaned = _EXCESS_BANG_RE.sub("!", working)
    punct_cleaned = _EXCESS_QUESTION_RE.sub("?", punct_cleaned)
    punct_cleaned = _EXCESS_DOT_RE.sub("...", punct_cleaned)
    if punct_cleaned != working:
        applied_rules.append("punctuation_normalized")
        working = punct_cleaned

    # 6. Nhánh cho Transformer: rút gọn kéo dài ký tự + giải nén teencode bảo toàn ngữ nghĩa
    collapsed_for_model, elongated = _collapse_elongated_chars(working)
    if elongated:
        applied_rules.append("elongated_chars_collapsed")

    normalized_text, has_teencode = _expand_teencode(
        collapsed_for_model,
        _TRANSFORMER_TEENCODE_MAP,
        _TRANSFORMER_TEENCODE_RE,
    )
    if has_teencode:
        applied_rules.append("teencode_expanded")

    ascii_folded_text = strip_vietnamese_accents(normalized_text)

    # 7. Nhánh cho Lexicon: gỡ tách ký tự (đ.m, n-g-u, v.c.l, đ m) + giải mã leetspeak
    deob_step, sep_tokens = _deobfuscate_separators(working)
    if sep_tokens:
        applied_rules.append("separator_obfuscation_collapsed")
        has_obfuscation = True
        obfuscated_tokens.extend(sep_tokens)

    deob_step, leet_tokens = _decode_leetspeak_tokens(deob_step)
    if leet_tokens:
        applied_rules.append("leetspeak_decoded")
        has_obfuscation = True
        obfuscated_tokens.extend(leet_tokens)

    deob_step, deob_elongated = _collapse_elongated_chars(deob_step)
    if deob_elongated and "elongated_chars_collapsed" not in applied_rules:
        applied_rules.append("elongated_chars_collapsed")

    deob_step, deob_tc = _expand_teencode(
        deob_step,
        _TRANSFORMER_TEENCODE_MAP,
        _TRANSFORMER_TEENCODE_RE,
    )
    deob_step, extra_tc = _expand_teencode(
        deob_step,
        _LEXICON_EXTRA_TEENCODE_MAP,
        _LEXICON_EXTRA_TEENCODE_RE,
    )
    if (deob_tc or extra_tc) and not has_teencode:
        has_teencode = True
        applied_rules.append("teencode_expanded")

    deobfuscated_text = _WHITESPACE_RE.sub(" ", deob_step).strip()

    # Khử trùng obfuscated_tokens nhưng giữ thứ tự ổn định (kèm bản rút gọn kéo dài ký tự)
    unique_obfuscated: list[str] = []
    seen_obf: set[str] = set()
    for tok in obfuscated_tokens:
        cleaned_tok, _ = _collapse_elongated_chars(_translate_leetspeak(tok))
        if cleaned_tok and cleaned_tok not in seen_obf:
            seen_obf.add(cleaned_tok)
            unique_obfuscated.append(cleaned_tok)

    return NormalizedTextResult(
        raw_text=raw,
        normalized_text=normalized_text,
        ascii_folded_text=ascii_folded_text,
        deobfuscated_text=deobfuscated_text,
        applied_rules=applied_rules,
        has_teencode=has_teencode,
        has_obfuscation=has_obfuscation,
        obfuscated_tokens=unique_obfuscated,
    )


def compute_normalized_text_hash(text_or_result: str | NormalizedTextResult) -> str:
    """Tính mã băm SHA-256 của normalized_text phục vụ cache/dedup suy luận (P4-06)."""
    if isinstance(text_or_result, NormalizedTextResult):
        normalized = text_or_result.normalized_text
    else:
        normalized = normalize_text(text_or_result).normalized_text
    return hashlib.sha256(normalized.encode("utf-8")).hexdigest()

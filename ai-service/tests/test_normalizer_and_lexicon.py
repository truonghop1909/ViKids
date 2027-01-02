import unicodedata

import pytest

from app.pipelines.text.lexicon import (
    DEFAULT_LEXICON_PATH,
    ToxicLexiconMatcher,
    _validate_and_build_lexicon,
    load_lexicon,
    match_lexicon,
)
from app.pipelines.text.normalizer import (
    compute_normalized_text_hash,
    normalize_text,
    strip_vietnamese_accents,
)


class TestVietnameseNormalizer:
    def test_handles_none_empty_and_whitespace(self) -> None:
        for raw in (None, "", "   \n\t  "):
            res = normalize_text(raw)
            assert res.normalized_text == ""
            assert res.ascii_folded_text == ""
            assert res.deobfuscated_text == ""
            assert res.has_teencode is False
            assert res.has_obfuscation is False

    def test_unicode_nfc_and_zero_width_removal(self) -> None:
        # Tạo chuỗi dạng NFD (dấu tách rời) kèm ký tự zero-width ẩn giữa từ
        nfd_text = unicodedata.normalize("NFD", "Đồ\u200b n\u200cgu\ufeff quá!")
        res = normalize_text(nfd_text)

        assert unicodedata.is_normalized("NFC", res.normalized_text)
        assert "\u200b" not in res.normalized_text
        assert "\u200c" not in res.normalized_text
        assert "\ufeff" not in res.normalized_text
        assert res.normalized_text == "đồ ngu quá!"
        assert res.ascii_folded_text == "do ngu qua!"
        assert res.has_obfuscation is True
        assert "unicode_nfc" in res.applied_rules
        assert "zero_width_removed" in res.applied_rules

    def test_elongated_characters_collapsed_smartly(self) -> None:
        res = normalize_text(
            "Tranh vẽ đẹpppp quáaaaa, cái xooong này cũng kkkkk! Cứuuuu với!"
        )
        assert res.normalized_text == "tranh vẽ đẹp quá, cái xoong này cũng kk! cứu với!"
        assert "elongated_chars_collapsed" in res.applied_rules
        # Đảm bảo "kkkkk" không bị biến nhầm thành "không"
        assert "không" not in res.normalized_text

    def test_preserves_basic_emotional_punctuation_and_normalizes_url_mention(self) -> None:
        res = normalize_text(
            "Ê @minh_an xem link https://example.com/abc thật luôn???? Tuyệt vời!!!!"
        )
        assert res.normalized_text == "ê <user> xem link <url> thật luôn? tuyệt vời!"
        assert "url_normalized" in res.applied_rules
        assert "mention_normalized" in res.applied_rules
        assert "punctuation_normalized" in res.applied_rules

    def test_teencode_expansion_preserves_sentence_meaning_and_units(self) -> None:
        res = normalize_text("mk ko bik bn đc 10m ko, hnay mn đi học vs nhau r")
        expected = (
            "mình không biết bạn được 10m không, "
            "hôm nay mọi người đi học với nhau rồi"
        )
        assert res.normalized_text == expected
        assert res.has_teencode is True
        assert "teencode_expanded" in res.applied_rules

    def test_deobfuscates_separators_and_spaced_single_letters(self) -> None:
        res = normalize_text("đ.m thằng n-g-u này v.c.l thật, đ m luôn")
        assert "đm" in res.deobfuscated_text
        assert "ngu" in res.deobfuscated_text
        assert "vcl" in res.deobfuscated_text
        assert res.has_obfuscation is True
        assert "separator_obfuscation_collapsed" in res.applied_rules
        assert "đm" in res.obfuscated_tokens
        assert "ngu" in res.obfuscated_tokens
        assert "vcl" in res.obfuscated_tokens

    def test_spaced_pronoun_teencode_not_corrupted(self) -> None:
        # "t k đi" phải thành "tao không đi", không bị gộp nhầm thành "tk đi"
        res = normalize_text("t k đi chơi đâu")
        assert res.normalized_text == "tao không đi chơi đâu"
        assert res.deobfuscated_text == "tao không đi chơi đâu"

    def test_leetspeak_decoded_only_for_suspicious_tokens(self) -> None:
        obf = normalize_text("cái l0n c@c đ1t đ3o $ml")
        assert obf.has_obfuscation is True
        assert "leetspeak_decoded" in obf.applied_rules
        assert "lon" in obf.deobfuscated_text
        assert "cac" in obf.deobfuscated_text
        assert "đit" in obf.deobfuscated_text
        assert "đeo" in obf.deobfuscated_text
        assert "sml" in obf.deobfuscated_text

        # Mã lớp, năm sinh học sinh 2k10, đơn vị 10k/24h phải được giữ nguyên
        benign = normalize_text("Lớp 9a1 của bọn 2k10 mua 1 lon sữa hết 10k trong 24h")
        assert benign.has_obfuscation is False
        assert "9a1" in benign.deobfuscated_text
        assert "2k10" in benign.deobfuscated_text
        assert "10k" in benign.deobfuscated_text
        assert "24h" in benign.deobfuscated_text

    def test_preserves_units_math_abbreviations_and_proper_nouns(self) -> None:
        cases = [
            ("Gạo nặng 2 kg và bao kia 45 kg", "gạo nặng 2 kg và bao kia 45 kg"),
            ("Sợi dây dài 5 m, em cao 1 m 55", "sợi dây dài 5 m, em cao 1 m 55"),
            (
                "Nghe nhạc K-pop rút tiền K-ATM và K-ICM mặc T-shirt",
                "nghe nhạc k-pop rút tiền k-atm và k-icm mặc t-shirt",
            ),
            ("T.P Hồ Chí Minh", "t.p hồ chí minh"),
            ("Đ.M.Q", "đ.m.q"),
            ("Hoàng T.", "hoàng t."),
            ("m.n ơi", "m.n ơi"),
            ("Điểm M(1; 2) với F = m * a và v = s / t", "điểm m(1; 2) với f = m * a và v = s / t"),
        ]
        for raw, expected in cases:
            res = normalize_text(raw)
            assert res.normalized_text == expected, f"normalized mismatch for {raw!r}"
            assert res.deobfuscated_text == expected, f"deobfuscated mismatch for {raw!r}"
            assert res.has_obfuscation is False, f"false obfuscation for {raw!r}"

    def test_expands_teencode_before_sentence_period_and_preserves_bang_leet_in_normalized(
        self,
    ) -> None:
        teencode_cases = [
            ("bài này đc.", "bài này được."),
            ("cảm ơn mn.", "cảm ơn mọi người."),
            ("cậu hiểu ko...", "cậu hiểu không..."),
            ("mk đi học r.", "mình đi học rồi."),
        ]
        for raw, expected in teencode_cases:
            res = normalize_text(raw)
            assert res.normalized_text == expected, f"normalized mismatch for {raw!r}"
            assert res.deobfuscated_text == expected, f"deobfuscated mismatch for {raw!r}"
            assert res.has_teencode is True

        # Không biến nhầm 't' sau '!' thành 'tao' trên normalized_text nhưng vẫn giải leetspeak
        for raw, expected_norm, expected_deob in (
            ("đ!t mẹ", "đ!t mẹ", "đit mẹ"),
            ("d!t", "d!t", "dit"),
        ):
            res = normalize_text(raw)
            assert res.normalized_text == expected_norm
            assert res.deobfuscated_text == expected_deob
            assert res.has_obfuscation is True

    def test_preserves_emoji_zwj_and_bang_before_emoji(self) -> None:
        # Không xóa ZWJ trong chuỗi emoji và không bật has_obfuscation giả
        for emoji_text in ("🤷‍♀️", "🙆🏻‍♀️", "👨‍👩‍👧‍👦"):
            res = normalize_text(emoji_text)
            assert "\u200d" in res.normalized_text
            assert res.has_obfuscation is False
            assert "zero_width_removed" not in res.applied_rules

        # Vẫn xóa ZWJ khi kẹp giữa hai chữ cái/số để lách bộ lọc
        zwj_evasion = normalize_text("đ\u200dm thằng này")
        assert zwj_evasion.normalized_text == "đm thằng này"
        assert zwj_evasion.has_obfuscation is True
        assert "zero_width_removed" in zwj_evasion.applied_rules

        # Không dịch '!' trước emoji thành 'i'
        for expr, expected in (
            ("đẹp quá!😍", "đẹp quá!😍"),
            ("đó!🤪", "đó!🤪"),
            (
                "Lại lên cơn hoang tưởng bậc cao hơn!😁😂🤣",
                "lại lên cơn hoang tưởng bậc cao hơn!😁😂🤣",
            ),
        ):
            res = normalize_text(expr)
            assert res.deobfuscated_text == expected
            assert res.has_obfuscation is False

        # Vẫn giải mã '!' kẹp giữa hai chữ cái (d!t, đ!t)
        leet_bang = normalize_text("nói đ!t gì thế")
        assert "đit" in leet_bang.deobfuscated_text
        assert leet_bang.has_obfuscation is True

    def test_preserves_benign_alnum_codes_and_decodes_oc_cho_and_du(self) -> None:
        benign_text = (
            "Xem VTV3 cổ vũ U23, chơi PS5 card RX580, mã HS2024 học lúc 5h30p "
            "bài H2SO4 giá 1tỷ học 20p/ngày"
        )
        benign = normalize_text(benign_text)
        assert benign.has_obfuscation is False
        for token in ("vtv3", "u23", "ps5", "rx580", "hs2024", "5h30p", "h2so4", "1tỷ", "20p/ngày"):
            assert token in benign.deobfuscated_text

        # Bắt cụm lách luật 0c ch0 và đ ụ
        oc_cho = normalize_text("đúng là 0c ch0")
        assert oc_cho.has_obfuscation is True
        assert "oc cho" in oc_cho.deobfuscated_text
        assert "oc" in oc_cho.obfuscated_tokens
        assert "cho" in oc_cho.obfuscated_tokens

        du = normalize_text("đ ụ mày")
        assert du.has_obfuscation is True
        assert "đụ" in du.deobfuscated_text
        assert "đụ" in du.obfuscated_tokens

    def test_preserves_email_domains_abbreviations_and_glued_words_in_separator_pass(self) -> None:
        clean_cases = (
            "Liên hệ ban.hoc@gmail.com qua edu.vn hoặc fb.com",
            "Gửi tp.hcm cho c.ty và m.n cùng xem v.v.",
            "Có pải nỗ lực là có được đâu.pải cố gắng, bo.moi vào lớp",
        )
        for text in clean_cases:
            res = normalize_text(text)
            assert (
                res.has_obfuscation is False
            ), f"false obfuscation on {text!r}: {res.obfuscated_tokens}"

        # Vẫn gom từ ngắn bị chèn dấu rõ ràng
        for evasive, expected in (
            ("đồ n.g.u", "ngu"),
            ("đ.éo hiểu", "đéo"),
            ("cái l_ồn", "lồn"),
            ("thật v.c.l", "vcl"),
        ):
            res = normalize_text(evasive)
            assert res.has_obfuscation is True
            assert expected in res.deobfuscated_text

    def test_strip_accents_and_sha256_hash_deterministic(self) -> None:
        assert strip_vietnamese_accents("Đường đi đến trường") == "Duong di den truong"
        h1 = compute_normalized_text_hash("  Hôm   nay  ko đi học!  ")
        h2 = compute_normalized_text_hash(normalize_text("hôm nay không đi học!"))
        assert len(h1) == 64
        assert h1 == h2


class TestVietnameseToxicLexicon:
    def test_lexicon_loads_and_caches_singleton(self) -> None:
        lex1 = load_lexicon()
        lex2 = load_lexicon(DEFAULT_LEXICON_PATH)
        assert lex1 is lex2
        assert lex1.lexicon_version == "vi-lexicon-v1"
        assert lex1.language == "vi"
        assert "severe_profanity" in lex1.categories
        assert "insult_harassment" in lex1.categories
        assert "hate_discrimination" in lex1.categories
        assert "obfuscated_slang" in lex1.categories
        assert "context_sensitive_terms" in lex1.categories
        assert len(lex1.safe_whitelist_phrases) >= 20

    def test_invalid_lexicon_raises_value_error(self) -> None:
        with pytest.raises(ValueError):
            _validate_and_build_lexicon({"language": "vi"})

        with pytest.raises(FileNotFoundError):
            load_lexicon("lexicons/nonexistent_lexicon_file.json")

    @pytest.mark.parametrize(
        "clean_sentence",
        [
            "Mình uống 1 lon sữa mỗi sáng trước khi đến trường.",
            "Các bạn đeo cặp đi học đúng giờ nhé!",
            "Quả bưởi ngon quá, mẹ mình mới gọt xong.",
            "Bạn Lan lớp 9a1 học giỏi vãi luôn.",
            "Con chó nhà mình dễ thương lắm.",
            "Hôm nay xem phim hài cười muốn chết!",
            "Mình không hiểu bài toán này, bạn chỉ giúp với.",
            "Cái cặp sách mới của bạn đẹp quá!",
            "",
            "   ",
        ],
    )
    def test_clean_vietnamese_sentences_have_zero_false_positives(
        self, clean_sentence: str
    ) -> None:
        res = match_lexicon(clean_sentence)
        assert res.lexicon_version == "vi-lexicon-v1"
        assert res.matched_terms == []
        assert res.matched_categories == []
        assert res.lexicon_score == 0.0
        assert res.signals == []

    def test_word_boundary_does_not_match_inside_normal_words(self) -> None:
        # Không khớp "lon" trong "không"/"long", không khớp "cặc" trong "các"/"cặp"
        res = match_lexicon("Long không cầm các cặp sách này nữa")
        assert res.matched_terms == []
        assert res.lexicon_score == 0.0

    def test_detects_severe_profanity_and_abbreviations(self) -> None:
        res = match_lexicon("Đmm nói chuyện kiểu vcl thế")
        assert "severe_profanity" in res.matched_categories
        assert "đmm" in res.matched_terms
        assert "vcl" in res.matched_terms
        assert "profanity_detected" in res.signals
        assert res.lexicon_score >= 0.85

    def test_detects_insult_harassment_without_duplicate_context_submatches(self) -> None:
        res = match_lexicon("Mày thật là đồ ngu và óc chó!")
        assert "insult_harassment" in res.matched_categories
        assert "đồ ngu" in res.matched_terms
        assert "óc chó" in res.matched_terms
        assert "directed_insult_candidate" in res.signals
        assert res.lexicon_score >= 0.65
        # Không lặp thừa "ngu" hay "chó" của nhóm context_sensitive_terms
        assert "context_sensitive_terms" not in res.matched_categories

    def test_detects_hate_discrimination(self) -> None:
        res = match_lexicon("Đúng là thứ hạ đẳng và bọn thất học")
        assert "hate_discrimination" in res.matched_categories
        assert "hate_speech_candidate" in res.signals
        assert res.lexicon_score >= 0.78

    @pytest.mark.parametrize(
        ("evasion_text", "expected_term"),
        [
            ("đ.m mày làm gì thế", "đm"),
            ("thật sự v.c.l luôn", "vcl"),
            ("đ m bực mình thật", "đm"),
            ("đồ n-g-u quá đi", "đồ ngu"),
            ("thằng n.g.u này", "thằng ngu"),
            ("chơi kiểu n.g.u", "ngu"),
            ("nói kiểu c@c gì vậy", "cac"),
            ("cái l0n gì thế", "lon"),
            ("đ3o hiểu nổi luôn", "đeo"),
            ("đ\u200bm nói nhiều quá", "đm"),
            ("c*c gì thế này", "c*c"),
            ("đ*m nói chuyện kỳ vậy", "đ*m"),
            ("d*m bực quá", "d*m"),
            ("đ*t mẹ mày", "đ*t"),
            ("d*t thật sự", "d*t"),
            ("thằng đ*m kia im đi", "đ*m"),
            ("đ ụ mày", "đụ"),
            ("đồ 0c ch0", "cho"),
        ],
    )
    def test_detects_obfuscated_and_leetspeak_evasions(
        self, evasion_text: str, expected_term: str
    ) -> None:
        res = match_lexicon(evasion_text)
        assert expected_term in res.matched_terms
        assert "obfuscation_detected" in res.signals
        assert res.lexicon_score >= 0.58

    def test_starred_variants_not_double_counted_across_categories(self) -> None:
        res_vcl = match_lexicon("thật sự v*c*l luôn")
        assert res_vcl.matched_terms == ["vcl"]
        assert res_vcl.matched_categories == ["severe_profanity"]
        assert "profanity_detected" in res_vcl.signals
        assert "obfuscation_detected" in res_vcl.signals

        res_dmm = match_lexicon("đ*m*m")
        assert res_dmm.matched_terms == ["đmm"]
        assert res_dmm.matched_categories == ["severe_profanity"]
        assert "profanity_detected" in res_dmm.signals
        assert "obfuscation_detected" in res_dmm.signals

    def test_zero_width_injected_tokens_match_obfuscated_slang(self) -> None:
        for raw, expected_term in (("n\u200dgu", "ngu"), ("l\u200don", "lon")):
            norm = normalize_text(raw)
            assert norm.has_obfuscation is True
            assert expected_term in norm.obfuscated_tokens
            res = match_lexicon(norm)
            assert res.matched_terms == [expected_term]
            assert res.matched_categories == ["obfuscated_slang"]
            assert "obfuscation_detected" in res.signals
            assert res.lexicon_score >= 0.58

    def test_partial_span_overlap_does_not_double_match_context_term(self) -> None:
        # "mày ngu" (0..7) và "ngu quá trời" (4..16) giao chéo 1 phần -> không đếm cả 2
        res = match_lexicon("mày ngu quá trời")
        assert res.matched_terms == ["mày ngu"]
        assert res.matched_categories == ["insult_harassment"]

    @pytest.mark.parametrize(
        "school_sentence",
        [
            "Đổi đơn vị: 1 m = 10 dm = 100 cm.",
            "Chiều dài chiếc bàn là 12 dm.",
            "Nguyên tố Cl có nguyên tử khối là 35,5.",
            "Bé uống 5 cc siro ho",
            "Xe máy 50 cc",
            "cc email cho cô giáo",
            "sức khỏe tâm thần của học sinh",
            "Truyện cổ tích Chú vịt con xấu xí",
            "chứng thiểu năng tuần hoàn não",
        ],
    )
    def test_school_and_daily_life_sentences_have_zero_false_positives(
        self, school_sentence: str
    ) -> None:
        res = match_lexicon(school_sentence)
        assert res.matched_terms == []
        assert res.matched_categories == []
        assert res.lexicon_score == 0.0
        assert res.signals == []

    def test_standalone_medical_or_appearance_terms_are_context_only_while_directed_are_insult(
        self,
    ) -> None:
        for text in (
            "Đề tài thảo luận về tâm thần ở tuổi vị thành niên",
            "Bác sĩ giải thích hội chứng thiểu năng",
            "Bức tranh vẽ hơi xấu xí một chút",
        ):
            res = match_lexicon(text)
            assert res.matched_categories == ["context_sensitive_terms"]
            assert 0.0 < res.lexicon_score <= 0.30

        for insult in (
            "đồ tâm thần kia",
            "thằng tâm thần này",
            "con tâm thần đó",
            "đồ thiểu năng",
            "mặt xấu xí quá đi",
        ):
            res = match_lexicon(insult)
            assert res.matched_categories == ["insult_harassment"]
            assert res.lexicon_score >= 0.65

    def test_context_sensitive_terms_only_emit_light_signals_never_heavy_score(self) -> None:
        # Từ đa nghĩa theo ngữ cảnh chỉ sinh tín hiệu nhẹ, tuyệt đối không đẩy điểm nặng (< 0.35)
        for text in (
            "Mình làm sai bài toán dễ vậy, ngu quá trời",
            "Trời ơi nóng phát điên lên được",
            "Đề kiểm tra hôm nay khó muốn chết",
        ):
            res = match_lexicon(text)
            assert res.matched_categories == ["context_sensitive_terms"]
            assert "context_dependent_term" in res.signals
            assert "slang_detected" in res.signals
            assert "profanity_detected" not in res.signals
            assert 0.0 < res.lexicon_score <= 0.30

    def test_whitelist_does_not_hide_real_profanity_elsewhere_in_same_sentence(self) -> None:
        res = match_lexicon("Các bạn đeo cặp đi học nhưng thằng kia là đồ ngu")
        assert "đồ ngu" in res.matched_terms
        assert "insult_harassment" in res.matched_categories
        assert res.lexicon_score >= 0.65

    def test_matcher_accepts_pre_normalized_result(self) -> None:
        matcher = ToxicLexiconMatcher()
        norm = normalize_text("v.c.l thật sự")
        res = matcher.match(norm)
        assert "vcl" in res.matched_terms
        assert "profanity_detected" in res.signals
        assert "obfuscation_detected" in res.signals

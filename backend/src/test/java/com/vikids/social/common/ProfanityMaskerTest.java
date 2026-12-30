package com.vikids.social.common;

import com.vikids.social.config.ViKidsProperties;
import org.junit.jupiter.api.Test;

import java.text.Normalizer;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ProfanityMaskerTest {

    private static ProfanityMasker maskerWithEnabled(boolean enabled) {
        ViKidsProperties props = new ViKidsProperties(
                new ViKidsProperties.Cors(List.of("http://localhost:3000")),
                new ViKidsProperties.Ai("http://127.0.0.1:8000", "test-token", 3000, 15000),
                new ViKidsProperties.Worker(false, 1000L, 5, 90, 30000L, 3, 3, 60),
                new ViKidsProperties.Jwt("test-secret-at-least-32-bytes-long", 86400),
                new ViKidsProperties.Security(5, 15),
                new ViKidsProperties.RateLimit(true, 5, 3),
                new ViKidsProperties.ProfanityMask(enabled),
                new ViKidsProperties.Media("../storage/uploads", 20_971_520L, 5_242_880L, 12_000, 50_000_000L, 24, "0 0 3 * * *")
        );
        return new ProfanityMasker(props);
    }

    @Test
    void masksSevereProfanitiesCaseInsensitivelyWithWordBoundaries() {
        ProfanityMasker masker = maskerWithEnabled(true);

        assertThat(masker.mask("Thật là đm quá đi!")).isEqualTo("Thật là *** quá đi!");
        assertThat(masker.mask("ĐCM, đừng nói vcl nữa.")).isEqualTo("***, đừng nói *** nữa.");
        assertThat(masker.mask("Địt mẹ và ĐỤ MÁ đều phải che.")).isEqualTo("*** và *** đều phải che.");
        assertThat(masker.mask("Không dùng từ lồn, cặc, buồi, đéo, đếch ở đây!")).isEqualTo(
                "Không dùng từ ***, ***, ***, ***, *** ở đây!"
        );
        assertThat(masker.mask("Đừng nói FUCK hay Bitch nhé")).isEqualTo("Đừng nói *** hay *** nhé");
    }

    @Test
    void doesNotMaskWhenConfigFlagDisabled() {
        ProfanityMasker masker = maskerWithEnabled(false);

        String original = "Nội dung gốc có từ đm và vcl không bị che khi tắt cờ";
        assertThat(masker.isEnabled()).isFalse();
        assertThat(masker.mask(original)).isEqualTo(original);
    }

    @Test
    void handlesNullAndEmptySafely() {
        ProfanityMasker masker = maskerWithEnabled(true);

        assertThat(masker.mask(null)).isNull();
        assertThat(masker.mask("")).isEmpty();
        assertThat(masker.mask("   ")).isEqualTo("   ");
    }

    @Test
    void doesNotFalsePositiveNormalOrPolysemousVietnameseWords() {
        ProfanityMasker masker = maskerWithEnabled(true);

        // Từ đa nghĩa theo ngữ cảnh (chó, điên, chết, ngu) phải nhường AI xử lý, không che cứng
        String polysemous = "Con chó nhà mình dễ thương lắm, trời nóng phát điên, cây hoa chết khô rồi, bài toán không ngu đâu.";
        assertThat(masker.mask(polysemous)).isEqualTo(polysemous);

        // Từ tiếng Việt bình thường dễ nhầm với dạng không dấu hoặc chuỗi con
        String normalWords = "Các bạn mua lon nước cam cho buổi học chiều nay, đoạn đường khá dài, đọc sách và làm bài tập.";
        assertThat(masker.mask(normalWords)).isEqualTo(normalWords);

        // Chuỗi con nằm giữa từ (không đúng word boundary) tuyệt đối không bị che
        String embeddedSubstrings = "admin, command, document, class, vclx123, dcm_test";
        assertThat(masker.mask(embeddedSubstrings)).isEqualTo(embeddedSubstrings);
    }

    @Test
    void masksVietnameseProfanityEncodedInUnicodeNfd() {
        ProfanityMasker masker = maskerWithEnabled(true);

        String nfdText = Normalizer.normalize("Thật là địt mẹ, đụ má, lồn, buồi, đéo, đếch luôn!", Normalizer.Form.NFD);
        assertThat(Normalizer.isNormalized(nfdText, Normalizer.Form.NFC)).isFalse();
        assertThat(masker.mask(nfdText)).isEqualTo("Thật là ***, ***, ***, ***, ***, *** luôn!");

        // Kiểm tra đúng word boundary ngay cả khi chuỗi ở dạng NFD (không che nếu dính liền chữ/số)
        String nfdEmbedded = Normalizer.normalize("Từ đéo123 hoặc xđịt_abc không được che nhầm, còn đéo thì che.", Normalizer.Form.NFD);
        assertThat(masker.mask(nfdEmbedded)).isEqualTo("Từ đéo123 hoặc xđịt_abc không được che nhầm, còn *** thì che.");

        // Tiếng Việt bình thường gõ NFD không bị che nhầm
        String nfdNormal = Normalizer.normalize("Con chó điên đọc sách buổi chiều rất vui.", Normalizer.Form.NFD);
        assertThat(masker.mask(nfdNormal)).isEqualTo(Normalizer.normalize(nfdNormal, Normalizer.Form.NFC));
    }
}

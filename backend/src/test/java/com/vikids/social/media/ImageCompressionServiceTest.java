package com.vikids.social.media;

import com.vikids.social.common.HashUtils;
import com.vikids.social.common.exception.BadRequestException;
import com.vikids.social.config.ViKidsProperties;
import com.vikids.social.media.service.ImageCompressionService;
import com.vikids.social.media.service.ImageCompressionService.ProcessedImage;
import com.vikids.social.media.service.LocalMediaStorageService;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.Resource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.zip.CRC32;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ImageCompressionServiceTest {

    private static final long MAX_UPLOAD_BYTES = 20_971_520L;
    private static final long MAX_STORED_BYTES = 5_242_880L;

    private static ViKidsProperties testProperties(Path storageDir) {
        return new ViKidsProperties(
                new ViKidsProperties.Cors(List.of("http://localhost:3000")),
                new ViKidsProperties.Ai("http://127.0.0.1:8000", "test-token", 3000, 15000),
                new ViKidsProperties.Worker(false, 1000L, 5, 90, 30000L, 3, 3, 60),
                new ViKidsProperties.Jwt("test-secret-at-least-32-bytes-long", 86400),
                new ViKidsProperties.Security(5, 15),
                new ViKidsProperties.RateLimit(true, 5, 3),
                new ViKidsProperties.ProfanityMask(true),
                new ViKidsProperties.Media(
                        storageDir.toString(),
                        MAX_UPLOAD_BYTES,
                        MAX_STORED_BYTES,
                        12_000,
                        50_000_000L,
                        24,
                        "0 0 3 * * *"
                )
        );
    }

    @Test
    void jpegWithExifOrientationAndGpsMetadataIsNormalizedAndStripped(@TempDir Path tempDir) throws Exception {
        ImageCompressionService service = new ImageCompressionService(testProperties(tempDir));

        // Tạo ảnh JPEG 120x60 gắn thẻ APP1 EXIF thật chứa Orientation=6 (xoay 90° CW) + GPS/Make
        byte[] rawJpeg = encodeBufferedImage(createTestImage(120, 60, BufferedImage.TYPE_INT_RGB), "jpeg");
        byte[] jpegWithExif = injectApp1ExifWithOrientationAndGps(rawJpeg, 6, "ViKidsTestCam", "GPS-21.0285N-105.8542E");
        assertThat(containsAscii(jpegWithExif, "Exif")).isTrue();
        assertThat(containsAscii(jpegWithExif, "ViKidsTestCam")).isTrue();
        assertThat(containsAscii(jpegWithExif, "GPS-21.0285N")).isTrue();
        assertThat(hasJpegApp1Marker(jpegWithExif)).isTrue();

        ProcessedImage result = service.processBytes(jpegWithExif);

        assertThat(result.mimeType()).isEqualTo("image/jpeg");
        assertThat(result.extension()).isEqualTo("jpg");
        assertThat(result.fileSizeBytes()).isEqualTo(result.bytes().length);
        assertThat(result.fileSizeBytes()).isLessThanOrEqualTo(MAX_STORED_BYTES);
        assertThat(result.sha256Checksum()).isEqualTo(HashUtils.sha256Hex(result.bytes()));

        // Orientation=6 phải xoay 120x60 -> 60x120 và xóa sạch 100% APP1/EXIF/GPS
        BufferedImage decodedOut = ImageIO.read(new ByteArrayInputStream(result.bytes()));
        assertThat(decodedOut).isNotNull();
        assertThat(decodedOut.getWidth()).isEqualTo(60);
        assertThat(decodedOut.getHeight()).isEqualTo(120);
        assertThat(hasJpegApp1Marker(result.bytes())).isFalse();
        assertThat(containsAscii(result.bytes(), "Exif")).isFalse();
        assertThat(containsAscii(result.bytes(), "ViKidsTestCam")).isFalse();
        assertThat(containsAscii(result.bytes(), "GPS-21.0285N")).isFalse();
    }

    @Test
    void pngIsReencodedAndStripsTextMetadata(@TempDir Path tempDir) throws Exception {
        ImageCompressionService service = new ImageCompressionService(testProperties(tempDir));

        byte[] basePng = encodeBufferedImage(createTestImage(100, 80, BufferedImage.TYPE_INT_ARGB), "png");
        byte[] pngWithText = injectPngTextChunk(basePng, "Location", "Home-GPS-Secret-123");
        assertThat(containsAscii(pngWithText, "Home-GPS-Secret-123")).isTrue();

        ProcessedImage result = service.processBytes(pngWithText);

        assertThat(result.mimeType()).isEqualTo("image/png");
        assertThat(result.extension()).isEqualTo("png");
        assertThat(result.width()).isEqualTo(100);
        assertThat(result.height()).isEqualTo(80);
        assertThat(result.sha256Checksum()).isEqualTo(HashUtils.sha256Hex(result.bytes()));
        assertThat(containsAscii(result.bytes(), "Home-GPS-Secret-123")).isFalse();
    }

    @Test
    void webpIsDecodedAndReencodedCleanly(@TempDir Path tempDir) throws Exception {
        ImageCompressionService service = new ImageCompressionService(testProperties(tempDir));

        byte[] webpBytes = encodeBufferedImage(createTestImage(128, 96, BufferedImage.TYPE_INT_RGB), "webp");
        assertThat(webpBytes.length).isGreaterThan(12);
        assertThat(new String(webpBytes, 0, 4, StandardCharsets.US_ASCII)).isEqualTo("RIFF");
        assertThat(new String(webpBytes, 8, 4, StandardCharsets.US_ASCII)).isEqualTo("WEBP");

        ProcessedImage result = service.processBytes(webpBytes);

        assertThat(result.mimeType()).isEqualTo("image/webp");
        assertThat(result.extension()).isEqualTo("webp");
        assertThat(result.width()).isEqualTo(128);
        assertThat(result.height()).isEqualTo(96);
        assertThat(new String(result.bytes(), 0, 4, StandardCharsets.US_ASCII)).isEqualTo("RIFF");
        assertThat(new String(result.bytes(), 8, 4, StandardCharsets.US_ASCII)).isEqualTo("WEBP");
        assertThat(result.sha256Checksum()).isEqualTo(HashUtils.sha256Hex(result.bytes()));
    }

    @Test
    void rejectsSpoofedTextOrSvgWithJpgExtensionAndMime(@TempDir Path tempDir) {
        ImageCompressionService service = new ImageCompressionService(testProperties(tempDir));

        byte[] svgPayload = "<svg xmlns='http://www.w3.org/2000/svg'><script>alert(1)</script></svg>"
                .getBytes(StandardCharsets.UTF_8);
        MockMultipartFile spoofed = new MockMultipartFile("file", "avatar.jpg", "image/jpeg", svgPayload);

        assertThatThrownBy(() -> service.process(spoofed))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void rejectsFileExceeding20MbDoSLimit(@TempDir Path tempDir) {
        ImageCompressionService service = new ImageCompressionService(testProperties(tempDir));

        byte[] oversized = new byte[(int) MAX_UPLOAD_BYTES + 1];
        MockMultipartFile file = new MockMultipartFile("file", "huge.jpg", "image/jpeg", oversized);

        assertThatThrownBy(() -> service.process(file))
                .isInstanceOf(MaxUploadSizeExceededException.class);
    }

    @Test
    void rejectsImageBombBeforeFullDecode(@TempDir Path tempDir) {
        ImageCompressionService service = new ImageCompressionService(testProperties(tempDir));

        // Header PNG IHDR khai báo 20000x20000 (400MP > 50MP) mà không cần dữ liệu pixel thật
        byte[] bombHeader = buildMinimalPngHeader(20_000, 20_000);

        assertThatThrownBy(() -> service.processBytes(bombHeader))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void compressesLargeImageOver5MbDownToAtMost5Mb(@TempDir Path tempDir) throws Exception {
        ImageCompressionService service = new ImageCompressionService(testProperties(tempDir));

        // Ảnh PNG nhiễu ngẫu nhiên 1800x1800 (~9.7MB ở dạng PNG lossless, vẫn <= 20MB)
        BufferedImage noisy = createHighEntropyImage(1800, 1800);
        byte[] largePng = encodeBufferedImage(noisy, "png");
        assertThat(largePng.length).isGreaterThan((int) MAX_STORED_BYTES);
        assertThat(largePng.length).isLessThanOrEqualTo((int) MAX_UPLOAD_BYTES);

        ProcessedImage result = service.processBytes(largePng);

        assertThat(result.fileSizeBytes()).isLessThanOrEqualTo(MAX_STORED_BYTES);
        assertThat(result.fileSizeBytes()).isEqualTo(result.bytes().length);
        assertThat(result.sha256Checksum()).isEqualTo(HashUtils.sha256Hex(result.bytes()));
        assertThat(ImageIO.read(new ByteArrayInputStream(result.bytes()))).isNotNull();
    }

    @Test
    void localStorageStoresLoadsDeletesAndBlocksPathTraversal(@TempDir Path tempDir) throws Exception {
        LocalMediaStorageService storage = new LocalMediaStorageService(testProperties(tempDir));
        UUID mediaId = UUID.randomUUID();
        byte[] payload = "test-image-bytes".getBytes(StandardCharsets.UTF_8);

        String path = storage.store(mediaId, "jpg", payload);
        assertThat(path).isEqualTo(mediaId + ".jpg");

        Resource loaded = storage.loadAsResource(path);
        assertThat(loaded.getContentAsByteArray()).isEqualTo(payload);

        assertThat(storage.deleteIfExists(path)).isTrue();
        assertThat(storage.deleteIfExists(path)).isFalse();

        assertThatThrownBy(() -> storage.loadAsResource("../outside.jpg"))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> storage.deleteIfExists("../../evil.jpg"))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void webpVp8xWithExifChunkIsDecodedAndStripsExifGpsMetadata(@TempDir Path tempDir) throws Exception {
        ImageCompressionService service = new ImageCompressionService(testProperties(tempDir));

        byte[] baseWebp = encodeBufferedImage(createTestImage(120, 80, BufferedImage.TYPE_INT_RGB), "webp");
        byte[] webpWithExif = wrapWebpAsVp8xWithExif(baseWebp, 120, 80, "ViKidsWebpCam", "GPS-16.0544N-108.2022E");

        assertThat(new String(webpWithExif, 0, 4, StandardCharsets.US_ASCII)).isEqualTo("RIFF");
        assertThat(new String(webpWithExif, 8, 4, StandardCharsets.US_ASCII)).isEqualTo("WEBP");
        assertThat(containsAscii(webpWithExif, "VP8X")).isTrue();
        assertThat(containsAscii(webpWithExif, "EXIF")).isTrue();
        assertThat(containsAscii(webpWithExif, "ViKidsWebpCam")).isTrue();
        assertThat(containsAscii(webpWithExif, "GPS-16.0544N-108.2022E")).isTrue();

        ProcessedImage result = service.processBytes(webpWithExif);

        assertThat(result.mimeType()).isEqualTo("image/webp");
        assertThat(result.extension()).isEqualTo("webp");
        assertThat(result.width()).isEqualTo(120);
        assertThat(result.height()).isEqualTo(80);
        assertThat(result.fileSizeBytes()).isEqualTo(result.bytes().length);
        assertThat(result.sha256Checksum()).isEqualTo(HashUtils.sha256Hex(result.bytes()));
        assertThat(containsAscii(result.bytes(), "EXIF")).isFalse();
        assertThat(containsAscii(result.bytes(), "ViKidsWebpCam")).isFalse();
        assertThat(containsAscii(result.bytes(), "GPS-16.0544N-108.2022E")).isFalse();

        BufferedImage decodedOut = ImageIO.read(new ByteArrayInputStream(result.bytes()));
        assertThat(decodedOut).isNotNull();
        assertThat(decodedOut.getWidth()).isEqualTo(120);
        assertThat(decodedOut.getHeight()).isEqualTo(80);
    }

    @Test
    void webpWithAlphaChannelIsDecodedAndReencodedCleanly(@TempDir Path tempDir) throws Exception {
        ImageCompressionService service = new ImageCompressionService(testProperties(tempDir));

        BufferedImage alphaImage = new BufferedImage(96, 64, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = alphaImage.createGraphics();
        try {
            // Giữ nền trong suốt hoàn toàn, chỉ vẽ hình tròn bán trong suốt và hình chữ nhật đục ở giữa
            g.setColor(new Color(20, 180, 120, 140));
            g.fillOval(12, 8, 48, 48);
            g.setColor(new Color(240, 90, 40, 255));
            g.fillRect(48, 16, 32, 32);
        } finally {
            g.dispose();
        }
        byte[] alphaWebp = encodeBufferedImage(alphaImage, "webp");

        ProcessedImage result = service.processBytes(alphaWebp);

        assertThat(result.mimeType()).isEqualTo("image/webp");
        assertThat(result.extension()).isEqualTo("webp");
        assertThat(result.width()).isEqualTo(96);
        assertThat(result.height()).isEqualTo(64);
        assertThat(new String(result.bytes(), 0, 4, StandardCharsets.US_ASCII)).isEqualTo("RIFF");
        assertThat(new String(result.bytes(), 8, 4, StandardCharsets.US_ASCII)).isEqualTo("WEBP");
        assertThat(result.sha256Checksum()).isEqualTo(HashUtils.sha256Hex(result.bytes()));
        BufferedImage decodedOut = ImageIO.read(new ByteArrayInputStream(result.bytes()));
        assertThat(decodedOut).isNotNull();
        assertThat(decodedOut.getWidth()).isEqualTo(96);
        assertThat(decodedOut.getHeight()).isEqualTo(64);
    }

    @Test
    void rejectsJpegImageBombHeaderAndTruncatedCorruptImages(@TempDir Path tempDir) throws Exception {
        ImageCompressionService service = new ImageCompressionService(testProperties(tempDir));

        // 1. JPEG Image Bomb: header SOF0 khai báo 15000x15000 (vượt trần 12000px & 50MP) mà không có pixel thật
        byte[] jpegBomb = buildMinimalJpegHeader(15_000, 15_000);
        assertThatThrownBy(() -> service.processBytes(jpegBomb))
                .isInstanceOf(BadRequestException.class);

        // 2. JPEG bị cắt cụt giữa chừng sau magic header
        byte[] validJpeg = encodeBufferedImage(createTestImage(100, 80, BufferedImage.TYPE_INT_RGB), "jpeg");
        byte[] truncatedJpeg = Arrays.copyOf(validJpeg, 24);
        assertThatThrownBy(() -> service.processBytes(truncatedJpeg))
                .isInstanceOf(BadRequestException.class);

        // 3. PNG hợp lệ ở header IHDR nhưng bị cắt cụt ở dữ liệu pixel IDAT
        byte[] validPng = encodeBufferedImage(createTestImage(100, 80, BufferedImage.TYPE_INT_RGB), "png");
        byte[] truncatedPng = Arrays.copyOf(validPng, Math.min(validPng.length - 12, 48));
        assertThatThrownBy(() -> service.processBytes(truncatedPng))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void localStorageRejectsNullBytePathAsBadRequest(@TempDir Path tempDir) {
        LocalMediaStorageService storage = new LocalMediaStorageService(testProperties(tempDir));

        assertThatThrownBy(() -> storage.loadAsResource("bad\0name.jpg"))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> storage.deleteIfExists("bad\0name.jpg"))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void localStorageBlocksSymlinkPointingOutsideRootDir(@TempDir Path tempDir, @TempDir Path outsideDir) throws Exception {
        LocalMediaStorageService storage = new LocalMediaStorageService(testProperties(tempDir));
        Path outsideFile = outsideDir.resolve("secret.jpg");
        Files.writeString(outsideFile, "outside-secret-content", StandardCharsets.UTF_8);

        Path symlinkPath = tempDir.resolve("escape-link.jpg");
        boolean symlinkCreated = false;
        try {
            Files.createSymbolicLink(symlinkPath, outsideFile);
            symlinkCreated = true;
        } catch (IOException | UnsupportedOperationException | SecurityException ignored) {
            // Một số môi trường Windows không bật Developer Mode / quyền SeCreateSymbolicLinkPrivilege
        }

        if (symlinkCreated) {
            assertThatThrownBy(() -> storage.loadAsResource("escape-link.jpg"))
                    .isInstanceOf(BadRequestException.class);
            assertThatThrownBy(() -> storage.deleteIfExists("escape-link.jpg"))
                    .isInstanceOf(BadRequestException.class);
            assertThat(Files.exists(outsideFile)).isTrue();
            return;
        }

        // Dự phòng trên Windows không cần quyền Admin: tạo NTFS directory junction trỏ ra ngoài rootDir
        // để kiểm chứng trực tiếp lớp phòng vệ resolved.toRealPath().startsWith(realRootDir)
        Path junctionDir = tempDir.resolve("escape-dir");
        boolean junctionCreated = tryCreateWindowsDirectoryJunction(junctionDir, outsideDir);
        Assumptions.assumeTrue(junctionCreated, "OS không cấp quyền tạo symbolic link hoặc directory junction");
        try {
            assertThatThrownBy(() -> storage.loadAsResource("escape-dir/secret.jpg"))
                    .isInstanceOf(BadRequestException.class);
            assertThatThrownBy(() -> storage.deleteIfExists("escape-dir/secret.jpg"))
                    .isInstanceOf(BadRequestException.class);
            assertThat(Files.exists(outsideFile)).isTrue();
        } finally {
            Files.deleteIfExists(junctionDir);
        }
    }

    private static boolean tryCreateWindowsDirectoryJunction(Path junctionDir, Path targetDir) {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        if (!os.contains("win")) {
            return false;
        }
        try {
            Process process = new ProcessBuilder(
                    "cmd", "/c", "mklink", "/J",
                    junctionDir.toAbsolutePath().toString(),
                    targetDir.toAbsolutePath().toString()
            ).redirectErrorStream(true).start();
            return process.waitFor() == 0 && Files.exists(junctionDir);
        } catch (IOException | InterruptedException ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return false;
        }
    }

    private static BufferedImage createTestImage(int width, int height, int type) {
        BufferedImage img = new BufferedImage(width, height, type);
        Graphics2D g = img.createGraphics();
        try {
            g.setColor(new Color(45, 136, 255));
            g.fillRect(0, 0, width, height);
            g.setColor(Color.YELLOW);
            g.fillRect(5, 5, Math.max(10, width / 4), Math.max(10, height / 4));
        } finally {
            g.dispose();
        }
        return img;
    }

    private static BufferedImage createHighEntropyImage(int width, int height) {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Random random = new Random(42L);
        int[] pixels = new int[width * height];
        for (int i = 0; i < pixels.length; i++) {
            pixels[i] = random.nextInt() & 0x00FFFFFF;
        }
        img.setRGB(0, 0, width, height, pixels, 0, width);
        return img;
    }

    private static byte[] encodeBufferedImage(BufferedImage image, String format) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        boolean written = ImageIO.write(image, format, out);
        assertThat(written).as("ImageIO writer available for " + format).isTrue();
        return out.toByteArray();
    }

    // Dựng phân đoạn APP1 EXIF chuẩn TIFF big-endian gồm Orientation + Make + Software/GPS marker
    private static byte[] injectApp1ExifWithOrientationAndGps(
            byte[] jpegBytes,
            int orientation,
            String make,
            String gpsMarker
    ) throws IOException {
        byte[] makeBytes = (make + "\0").getBytes(StandardCharsets.US_ASCII);
        byte[] gpsBytes = (gpsMarker + "\0").getBytes(StandardCharsets.US_ASCII);

        // TIFF header (8) + IFD0 count (2) + 3 entries (36) + next IFD offset (4) = 50 bytes
        int dataOffset = 8 + 2 + (3 * 12) + 4;
        int gpsOffset = dataOffset + makeBytes.length;

        ByteArrayOutputStream tiff = new ByteArrayOutputStream();
        // Big-endian "MM", magic 42, IFD0 offset = 8
        tiff.write(new byte[]{'M', 'M', 0x00, 0x2A, 0x00, 0x00, 0x00, 0x08});
        // 3 IFD entries
        writeShortBE(tiff, 3);
        // Entry 1: Make (0x010F), ASCII (2)
        writeShortBE(tiff, 0x010F);
        writeShortBE(tiff, 2);
        writeIntBE(tiff, makeBytes.length);
        writeIntBE(tiff, dataOffset);
        // Entry 2: Orientation (0x0112), SHORT (3), count 1, inline value
        writeShortBE(tiff, 0x0112);
        writeShortBE(tiff, 3);
        writeIntBE(tiff, 1);
        writeShortBE(tiff, orientation);
        writeShortBE(tiff, 0);
        // Entry 3: ImageDescription (0x010E) chứa chuỗi GPS/device test
        writeShortBE(tiff, 0x010E);
        writeShortBE(tiff, 2);
        writeIntBE(tiff, gpsBytes.length);
        writeIntBE(tiff, gpsOffset);
        // Next IFD = 0
        writeIntBE(tiff, 0);
        // Data area
        tiff.write(makeBytes);
        tiff.write(gpsBytes);

        byte[] exifHeader = new byte[]{'E', 'x', 'i', 'f', 0x00, 0x00};
        byte[] tiffBytes = tiff.toByteArray();
        int app1Length = 2 + exifHeader.length + tiffBytes.length;

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // SOI (FF D8)
        out.write(jpegBytes, 0, 2);
        // APP1 marker (FF E1)
        out.write(0xFF);
        out.write(0xE1);
        writeShortBE(out, app1Length);
        out.write(exifHeader);
        out.write(tiffBytes);
        // Phần còn lại của JPEG gốc
        out.write(jpegBytes, 2, jpegBytes.length - 2);
        return out.toByteArray();
    }

    private static byte[] injectPngTextChunk(byte[] pngBytes, String keyword, String value) throws IOException {
        byte[] data = (keyword + "\0" + value).getBytes(StandardCharsets.ISO_8859_1);
        byte[] type = "tEXt".getBytes(StandardCharsets.US_ASCII);

        CRC32 crc = new CRC32();
        crc.update(type);
        crc.update(data);

        // Chèn chunk tEXt ngay sau signature (8) + IHDR chunk (25) = offset 33
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(pngBytes, 0, 33);
        writeIntBE(out, data.length);
        out.write(type);
        out.write(data);
        writeIntBE(out, (int) crc.getValue());
        out.write(pngBytes, 33, pngBytes.length - 33);
        return out.toByteArray();
    }

    private static byte[] buildMinimalPngHeader(int width, int height) {
        ByteBuffer ihdr = ByteBuffer.allocate(13);
        ihdr.putInt(width);
        ihdr.putInt(height);
        ihdr.put((byte) 8); // bit depth
        ihdr.put((byte) 2); // RGB
        ihdr.put((byte) 0);
        ihdr.put((byte) 0);
        ihdr.put((byte) 0);
        byte[] ihdrData = ihdr.array();
        byte[] ihdrType = "IHDR".getBytes(StandardCharsets.US_ASCII);

        CRC32 crc = new CRC32();
        crc.update(ihdrType);
        crc.update(ihdrData);

        ByteBuffer buf = ByteBuffer.allocate(8 + 4 + 4 + 13 + 4);
        buf.put(new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A});
        buf.putInt(13);
        buf.put(ihdrType);
        buf.put(ihdrData);
        buf.putInt((int) crc.getValue());
        return buf.array();
    }

    // Dựng header JPEG SOI + SOF0 tối thiểu để khai báo kích thước vượt ngưỡng trước khi decode
    private static byte[] buildMinimalJpegHeader(int width, int height) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // SOI
        out.write(0xFF);
        out.write(0xD8);
        // SOF0 (Baseline DCT), 3 components -> length = 17
        out.write(0xFF);
        out.write(0xC0);
        writeShortBE(out, 17);
        out.write(8); // sample precision
        writeShortBE(out, height);
        writeShortBE(out, width);
        out.write(3); // components
        out.write(new byte[]{1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1});
        // EOI
        out.write(0xFF);
        out.write(0xD9);
        return out.toByteArray();
    }

    // Bọc luồng WebP đơn giản thành container chuẩn VP8X + chunk hình ảnh gốc + chunk EXIF chứa metadata giả lập
    private static byte[] wrapWebpAsVp8xWithExif(
            byte[] baseWebp,
            int width,
            int height,
            String make,
            String gpsMarker
    ) throws IOException {
        byte[] makeBytes = (make + "\0").getBytes(StandardCharsets.US_ASCII);
        byte[] gpsBytes = (gpsMarker + "\0").getBytes(StandardCharsets.US_ASCII);
        int dataOffset = 8 + 2 + (2 * 12) + 4;
        int gpsOffset = dataOffset + makeBytes.length;

        ByteArrayOutputStream exifPayload = new ByteArrayOutputStream();
        exifPayload.write(new byte[]{'M', 'M', 0x00, 0x2A, 0x00, 0x00, 0x00, 0x08});
        writeShortBE(exifPayload, 2);
        writeShortBE(exifPayload, 0x010F);
        writeShortBE(exifPayload, 2);
        writeIntBE(exifPayload, makeBytes.length);
        writeIntBE(exifPayload, dataOffset);
        writeShortBE(exifPayload, 0x010E);
        writeShortBE(exifPayload, 2);
        writeIntBE(exifPayload, gpsBytes.length);
        writeIntBE(exifPayload, gpsOffset);
        writeIntBE(exifPayload, 0);
        exifPayload.write(makeBytes);
        exifPayload.write(gpsBytes);
        byte[] exifBytes = exifPayload.toByteArray();

        int flags = 0x08; // bit 3 = EXIF
        int imageChunksOffset = 12;
        if (baseWebp.length >= 30 && "VP8X".equals(new String(baseWebp, 12, 4, StandardCharsets.US_ASCII))) {
            flags |= (baseWebp[20] & 0xFF);
            imageChunksOffset = 30;
        }
        int imageChunksLen = baseWebp.length - imageChunksOffset;

        ByteArrayOutputStream chunks = new ByteArrayOutputStream();
        chunks.write("WEBP".getBytes(StandardCharsets.US_ASCII));

        // Chunk VP8X (10 bytes payload)
        chunks.write("VP8X".getBytes(StandardCharsets.US_ASCII));
        writeIntLE(chunks, 10);
        chunks.write(flags);
        chunks.write(new byte[]{0, 0, 0});
        writeUInt24LE(chunks, width - 1);
        writeUInt24LE(chunks, height - 1);

        // Các chunk dữ liệu ảnh gốc (VP8 / VP8L / ALPH...)
        chunks.write(baseWebp, imageChunksOffset, imageChunksLen);
        if ((imageChunksLen & 1) == 1) {
            chunks.write(0);
        }

        // Chunk EXIF (RIFF pad về độ dài chẵn nếu cần)
        chunks.write("EXIF".getBytes(StandardCharsets.US_ASCII));
        writeIntLE(chunks, exifBytes.length);
        chunks.write(exifBytes);
        if ((exifBytes.length & 1) == 1) {
            chunks.write(0);
        }

        byte[] riffBody = chunks.toByteArray();
        ByteArrayOutputStream riff = new ByteArrayOutputStream(8 + riffBody.length);
        riff.write("RIFF".getBytes(StandardCharsets.US_ASCII));
        writeIntLE(riff, riffBody.length);
        riff.write(riffBody);
        return riff.toByteArray();
    }

    private static void writeIntLE(ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 24) & 0xFF);
    }

    private static void writeUInt24LE(ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write((value >>> 16) & 0xFF);
    }

    private static boolean hasJpegApp1Marker(byte[] jpeg) {
        int i = 2;
        while (i + 3 < jpeg.length) {
            if ((jpeg[i] & 0xFF) != 0xFF) {
                break;
            }
            int marker = jpeg[i + 1] & 0xFF;
            if (marker == 0xDA || marker == 0xD9) {
                break;
            }
            if (marker == 0xE1) {
                return true;
            }
            int segmentLen = ((jpeg[i + 2] & 0xFF) << 8) | (jpeg[i + 3] & 0xFF);
            if (segmentLen < 2) {
                break;
            }
            i += 2 + segmentLen;
        }
        return false;
    }

    private static boolean containsAscii(byte[] haystack, String needle) {
        byte[] needleBytes = needle.getBytes(StandardCharsets.US_ASCII);
        outer:
        for (int i = 0; i <= haystack.length - needleBytes.length; i++) {
            for (int j = 0; j < needleBytes.length; j++) {
                if (haystack[i + j] != needleBytes[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private static void writeShortBE(ByteArrayOutputStream out, int value) {
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    private static void writeIntBE(ByteArrayOutputStream out, int value) {
        out.write((value >>> 24) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }
}

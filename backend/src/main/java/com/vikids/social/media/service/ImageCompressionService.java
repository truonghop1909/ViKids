package com.vikids.social.media.service;

import com.vikids.social.common.HashUtils;
import com.vikids.social.common.exception.BadRequestException;
import com.vikids.social.config.ViKidsProperties;
import net.coobird.thumbnailator.Thumbnails;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.Locale;

// Kiểm tra magic bytes, chặn Image Bomb, chuẩn hóa hướng EXIF & xóa sạch 100% EXIF/GPS cho MỌI ảnh,
// nén/resize giữ tỷ lệ xuống <= 5MB khi cần rồi tính SHA-256 trên tệp cuối (RULE-S05)
@Service
public class ImageCompressionService {

    public static final String MIME_JPEG = "image/jpeg";
    public static final String MIME_PNG = "image/png";
    public static final String MIME_WEBP = "image/webp";

    private static final int MAX_COMPRESSED_LONG_EDGE = 2048;
    private static final int MIN_RESIZE_LONG_EDGE = 640;
    private static final float[] QUALITY_STEPS = {0.85f, 0.75f, 0.65f, 0.55f};
    private static final int MAX_DOWNSCALE_ROUNDS = 4;

    public record ProcessedImage(
            byte[] bytes,
            String mimeType,
            String extension,
            long fileSizeBytes,
            String sha256Checksum,
            int width,
            int height
    ) {}

    private enum ImageFormat {
        JPEG(MIME_JPEG, "jpg", "jpeg"),
        PNG(MIME_PNG, "png", "png"),
        WEBP(MIME_WEBP, "webp", "webp");

        final String mimeType;
        final String extension;
        final String imageIoFormat;

        ImageFormat(String mimeType, String extension, String imageIoFormat) {
            this.mimeType = mimeType;
            this.extension = extension;
            this.imageIoFormat = imageIoFormat;
        }
    }

    private final long maxUploadBytes;
    private final long maxStoredBytes;
    private final int maxImageDimension;
    private final long maxImagePixels;

    public ImageCompressionService(ViKidsProperties properties) {
        ViKidsProperties.Media media = properties.media();
        this.maxUploadBytes = media != null && media.maxUploadBytes() > 0 ? media.maxUploadBytes() : 20_971_520L;
        this.maxStoredBytes = media != null && media.maxStoredBytes() > 0 ? media.maxStoredBytes() : 5_242_880L;
        this.maxImageDimension = media != null && media.maxImageDimension() > 0 ? media.maxImageDimension() : 12_000;
        this.maxImagePixels = media != null && media.maxImagePixels() > 0 ? media.maxImagePixels() : 50_000_000L;
    }

    public ProcessedImage process(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BadRequestException("Vui lòng chọn tệp ảnh hợp lệ để tải lên");
        }
        if (file.getSize() > maxUploadBytes) {
            throw new MaxUploadSizeExceededException(maxUploadBytes);
        }
        try {
            return processBytes(file.getBytes());
        } catch (IOException ex) {
            throw new BadRequestException("Không thể đọc dữ liệu tệp ảnh tải lên");
        }
    }

    public ProcessedImage processBytes(byte[] rawBytes) {
        if (rawBytes == null || rawBytes.length == 0) {
            throw new BadRequestException("Tệp ảnh rỗng hoặc không hợp lệ");
        }
        if (rawBytes.length > maxUploadBytes) {
            throw new MaxUploadSizeExceededException(maxUploadBytes);
        }

        // 1. Xác thực magic bytes thực tế (không tin Content-Type hay đuôi file client gửi)
        ImageFormat detectedFormat = detectFormatByMagicBytes(rawBytes);

        // 2. Đọc kích thước header trước khi decode pixel để chặn Image Bomb / OOM
        validateDimensionsBeforeDecode(rawBytes, detectedFormat);

        // 3. Decode + chuẩn hóa hướng EXIF orientation (chỉ giữ pixel, loại bỏ hoàn toàn EXIF/GPS/XMP/IPTC)
        BufferedImage decoded = decodeAndNormalizeOrientation(rawBytes, detectedFormat);

        // 4. Luôn re-encode sạch để đảm bảo 100% ảnh (kể cả <= 5MB) không còn bất kỳ metadata nào
        ImageFormat outputFormat = detectedFormat;
        BufferedImage currentImage = prepareColorModel(decoded, outputFormat);
        byte[] finalBytes = encodeClean(currentImage, outputFormat, 0.90f);

        // 5. Nếu sau khi xóa EXIF dung lượng vẫn > 5MB mới nén/resize giữ tỷ lệ xuống <= 5MB
        if (finalBytes.length > maxStoredBytes) {
            CompressedResult compressed = compressToFit(currentImage, outputFormat);
            currentImage = compressed.image();
            outputFormat = compressed.format();
            finalBytes = compressed.bytes();
        }

        if (finalBytes.length > maxStoredBytes) {
            throw new BadRequestException("Không thể nén ảnh xuống dưới 5MB. Vui lòng chọn ảnh có dung lượng nhỏ hơn.");
        }

        // 6. Tính SHA-256 trên tệp byte cuối cùng sau khi xóa EXIF/GPS và nén
        String sha256 = HashUtils.sha256Hex(finalBytes);
        return new ProcessedImage(
                finalBytes,
                outputFormat.mimeType,
                outputFormat.extension,
                finalBytes.length,
                sha256,
                currentImage.getWidth(),
                currentImage.getHeight()
        );
    }

    private record CompressedResult(BufferedImage image, ImageFormat format, byte[] bytes) {}

    private ImageFormat detectFormatByMagicBytes(byte[] bytes) {
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xFF
                && (bytes[1] & 0xFF) == 0xD8
                && (bytes[2] & 0xFF) == 0xFF) {
            return ImageFormat.JPEG;
        }
        if (bytes.length >= 8
                && (bytes[0] & 0xFF) == 0x89
                && bytes[1] == 0x50
                && bytes[2] == 0x4E
                && bytes[3] == 0x47
                && bytes[4] == 0x0D
                && bytes[5] == 0x0A
                && bytes[6] == 0x1A
                && bytes[7] == 0x0A) {
            return ImageFormat.PNG;
        }
        if (bytes.length >= 12
                && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P') {
            return ImageFormat.WEBP;
        }
        throw new BadRequestException("Định dạng tệp không hợp lệ. Chỉ chấp nhận ảnh JPEG, PNG hoặc WebP.");
    }

    private void validateDimensionsBeforeDecode(byte[] rawBytes, ImageFormat format) {
        try (ImageInputStream iis = ImageIO.createImageInputStream(new ByteArrayInputStream(rawBytes))) {
            if (iis == null) {
                throw new BadRequestException("Không thể đọc cấu trúc tệp ảnh");
            }
            ImageReader reader = findReader(iis, format);
            if (reader == null) {
                throw new BadRequestException("Định dạng ảnh không được hỗ trợ trên máy chủ");
            }
            try {
                reader.setInput(iis, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0) {
                    throw new BadRequestException("Kích thước ảnh không hợp lệ");
                }
                if (width > maxImageDimension || height > maxImageDimension) {
                    throw new BadRequestException("Kích thước ảnh vượt quá giới hạn cho phép");
                }
                long totalPixels = (long) width * (long) height;
                if (totalPixels > maxImagePixels) {
                    throw new BadRequestException("Độ phân giải ảnh vượt quá giới hạn cho phép");
                }
            } finally {
                reader.dispose();
            }
        } catch (BadRequestException ex) {
            throw ex;
        } catch (IOException | RuntimeException ex) {
            throw new BadRequestException("Tệp ảnh bị lỗi hoặc không thể giải mã");
        }
    }

    private static ImageReader findReader(ImageInputStream iis, ImageFormat format) {
        Iterator<ImageReader> readers = ImageIO.getImageReadersByMIMEType(format.mimeType);
        if (readers.hasNext()) {
            return readers.next();
        }
        readers = ImageIO.getImageReadersByFormatName(format.imageIoFormat);
        if (readers.hasNext()) {
            return readers.next();
        }
        readers = ImageIO.getImageReaders(iis);
        return readers.hasNext() ? readers.next() : null;
    }

    private BufferedImage decodeAndNormalizeOrientation(byte[] rawBytes, ImageFormat format) {
        try {
            if (format == ImageFormat.JPEG) {
                // Thumbnailator tự đọc thẻ EXIF Orientation từ luồng JPEG gốc và xoay pixel về hướng chuẩn
                return Thumbnails.of(new ByteArrayInputStream(rawBytes))
                        .scale(1.0)
                        .useExifOrientation(true)
                        .asBufferedImage();
            }
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(rawBytes));
            if (image == null) {
                throw new BadRequestException("Không thể giải mã tệp ảnh");
            }
            return image;
        } catch (BadRequestException ex) {
            throw ex;
        } catch (IOException | RuntimeException ex) {
            throw new BadRequestException("Tệp ảnh bị lỗi hoặc không thể giải mã");
        }
    }

    private CompressedResult compressToFit(BufferedImage source, ImageFormat initialFormat) {
        BufferedImage working = resizeIfExceedsLongEdge(source, MAX_COMPRESSED_LONG_EDGE);
        ImageFormat format = initialFormat;

        // Chỉ thử giữ nguyên PNG khi ảnh thực sự đã được resize nhỏ hơn MAX_COMPRESSED_LONG_EDGE;
        // nếu chưa resize (working == source) thì bước 4 đã encode PNG và vượt 5MB nên chuyển thẳng sang JPEG
        if (format == ImageFormat.PNG) {
            if (working != source) {
                BufferedImage cleanPng = prepareColorModel(working, ImageFormat.PNG);
                byte[] pngBytes = encodeClean(cleanPng, ImageFormat.PNG, 0.90f);
                if (pngBytes.length <= maxStoredBytes) {
                    return new CompressedResult(cleanPng, ImageFormat.PNG, pngBytes);
                }
            }
            format = ImageFormat.JPEG;
            working = prepareColorModel(working, ImageFormat.JPEG);
        }

        byte[] bestBytes = null;
        for (int round = 0; round <= MAX_DOWNSCALE_ROUNDS; round++) {
            BufferedImage candidateImage = prepareColorModel(working, format);
            for (float quality : QUALITY_STEPS) {
                bestBytes = encodeClean(candidateImage, format, quality);
                if (bestBytes.length <= maxStoredBytes) {
                    return new CompressedResult(candidateImage, format, bestBytes);
                }
            }

            int longest = Math.max(working.getWidth(), working.getHeight());
            int nextLongest = Math.max(MIN_RESIZE_LONG_EDGE, (int) Math.round(longest * 0.80));
            if (nextLongest >= longest) {
                break;
            }
            working = resizeIfExceedsLongEdge(working, nextLongest);
        }

        if (bestBytes != null && bestBytes.length <= maxStoredBytes) {
            return new CompressedResult(working, format, bestBytes);
        }
        throw new BadRequestException("Không thể nén ảnh xuống dưới 5MB. Vui lòng chọn ảnh có dung lượng nhỏ hơn.");
    }

    private BufferedImage resizeIfExceedsLongEdge(BufferedImage source, int maxLongEdge) {
        int longest = Math.max(source.getWidth(), source.getHeight());
        if (longest <= maxLongEdge) {
            return source;
        }
        try {
            return Thumbnails.of(source)
                    .size(maxLongEdge, maxLongEdge)
                    .keepAspectRatio(true)
                    .asBufferedImage();
        } catch (IOException ex) {
            throw new BadRequestException("Không thể thu gọn kích thước ảnh");
        }
    }

    private BufferedImage prepareColorModel(BufferedImage source, ImageFormat targetFormat) {
        boolean preserveAlpha = targetFormat != ImageFormat.JPEG && source.getColorModel().hasAlpha();
        int targetType = preserveAlpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;

        // Luôn dựng lại BufferedImage thuần pixel để tách hoàn toàn khỏi metadata/profile nguồn
        BufferedImage clean = new BufferedImage(source.getWidth(), source.getHeight(), targetType);
        Graphics2D g = clean.createGraphics();
        try {
            if (!preserveAlpha) {
                g.setColor(Color.WHITE);
                g.fillRect(0, 0, source.getWidth(), source.getHeight());
            }
            g.drawImage(source, 0, 0, null);
        } finally {
            g.dispose();
        }
        return clean;
    }

    private byte[] encodeClean(BufferedImage image, ImageFormat format, float quality) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName(format.imageIoFormat);
        if (!writers.hasNext()) {
            throw new BadRequestException("Máy chủ không hỗ trợ ghi định dạng ảnh " + format.mimeType);
        }
        ImageWriter writer = writers.next();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(ios);
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (format != ImageFormat.PNG && param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                String[] compressionTypes = param.getCompressionTypes();
                if (compressionTypes != null && compressionTypes.length > 0) {
                    String selectedType = selectLossyCompressionType(compressionTypes);
                    param.setCompressionType(selectedType);
                }
                param.setCompressionQuality(Math.max(0.1f, Math.min(1.0f, quality)));
            }
            // Truyền metadata = null để không ghi bất kỳ thẻ EXIF/GPS/XMP nào vào tệp đầu ra
            writer.write(null, new IIOImage(image, null, null), param);
            ios.flush();
            return out.toByteArray();
        } catch (IOException ex) {
            throw new BadRequestException("Không thể mã hóa lại tệp ảnh");
        } finally {
            writer.dispose();
        }
    }

    private static String selectLossyCompressionType(String[] compressionTypes) {
        for (String type : compressionTypes) {
            if (type != null && type.toLowerCase(Locale.ROOT).contains("lossy")) {
                return type;
            }
        }
        return compressionTypes[0];
    }
}

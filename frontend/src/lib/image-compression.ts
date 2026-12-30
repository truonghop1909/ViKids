/**
 * Nén và thu nhỏ ảnh phía trình duyệt bằng HTML5 Canvas API thuần (RULE-S05).
 * Giảm tải băng thông cho ảnh > 5MB hoặc cạnh dài > 2048px; Backend vẫn luôn chạy lớp xóa 100% EXIF/GPS.
 */

export const ALLOWED_IMAGE_MIME_TYPES = [
  "image/jpeg",
  "image/png",
  "image/webp",
] as const;

export type AllowedImageMimeType = (typeof ALLOWED_IMAGE_MIME_TYPES)[number];

export const ALLOWED_IMAGE_ACCEPT = ALLOWED_IMAGE_MIME_TYPES.join(",");

/** Trần cứng chống DoS đồng bộ với spring.servlet.multipart.max-file-size = 20MB (RULE-S05). */
export const MAX_RAW_IMAGE_BYTES = 20 * 1024 * 1024;

/** Giới hạn dung lượng sau nén đồng bộ với media_files.file_size_bytes <= 5MB. */
export const MAX_COMPRESSED_IMAGE_BYTES = 5 * 1024 * 1024;

/** Cạnh dài tối đa (px) khi resize ảnh trên Client. */
export const MAX_IMAGE_DIMENSION = 2048;

const QUALITY_STEPS = [0.88, 0.8, 0.72, 0.64, 0.55, 0.45] as const;
const MIN_FALLBACK_DIMENSION = 480;
const MAX_RESIZE_ROUNDS = 4;

export class ImageValidationError extends Error {
  constructor(message: string) {
    super(message);
    this.name = "ImageValidationError";
  }
}

export interface ImageCompressionOptions {
  maxBytes?: number;
  maxDimension?: number;
}

export interface ImageCompressionResult {
  file: File;
  compressed: boolean;
  originalBytes: number;
  finalBytes: number;
  width: number;
  height: number;
}

function isAllowedImageMimeType(mime: string): mime is AllowedImageMimeType {
  return (ALLOWED_IMAGE_MIME_TYPES as readonly string[]).includes(mime);
}

export function formatFileSize(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) {
    return "0 B";
  }
  if (bytes < 1024) {
    return `${bytes} B`;
  }
  const kb = bytes / 1024;
  if (kb < 1024) {
    return `${Math.round(kb)} KB`;
  }
  const mb = kb / 1024;
  return `${mb.toFixed(mb >= 10 ? 1 : 2)} MB`;
}

/**
 * Kiểm tra định dạng ảnh cho phép (JPEG/PNG/WebP) và trần DoS 20MB trước khi đọc lên bộ nhớ trình duyệt.
 */
export function validateImageFile(file: File): void {
  const normalizedMime = file.type.trim().toLowerCase();
  if (!isAllowedImageMimeType(normalizedMime)) {
    throw new ImageValidationError(
      "Định dạng ảnh chưa được hỗ trợ. ViKids chỉ nhận ảnh JPG, PNG hoặc WebP nhé."
    );
  }
  if (file.size <= 0) {
    throw new ImageValidationError("Tệp ảnh bị trống. Bạn hãy chọn một ảnh khác nhé.");
  }
  if (file.size > MAX_RAW_IMAGE_BYTES) {
    throw new ImageValidationError(
      `Ảnh "${file.name}" có dung lượng ${formatFileSize(file.size)}, vượt quá giới hạn tối đa 20MB. Bạn hãy chọn ảnh nhẹ hơn nhé.`
    );
  }
}

function loadImageElement(file: File): Promise<HTMLImageElement> {
  return new Promise((resolve, reject) => {
    const objectUrl = URL.createObjectURL(file);
    const img = new Image();
    img.decoding = "async";

    img.onload = () => {
      URL.revokeObjectURL(objectUrl);
      resolve(img);
    };
    img.onerror = () => {
      URL.revokeObjectURL(objectUrl);
      reject(
        new ImageValidationError(
          "Không thể đọc tệp ảnh này. Tệp có thể bị hỏng hoặc không phải ảnh hợp lệ."
        )
      );
    };
    img.src = objectUrl;
  });
}

function calculateTargetSize(
  naturalWidth: number,
  naturalHeight: number,
  maxDimension: number
): { width: number; height: number } {
  const longestSide = Math.max(naturalWidth, naturalHeight);
  if (longestSide <= maxDimension) {
    return { width: naturalWidth, height: naturalHeight };
  }
  const ratio = maxDimension / longestSide;
  return {
    width: Math.max(1, Math.round(naturalWidth * ratio)),
    height: Math.max(1, Math.round(naturalHeight * ratio)),
  };
}

function renderToCanvas(
  img: HTMLImageElement,
  width: number,
  height: number,
  fillWhiteBackground: boolean
): HTMLCanvasElement {
  const canvas = document.createElement("canvas");
  canvas.width = width;
  canvas.height = height;

  const ctx = canvas.getContext("2d");
  if (!ctx) {
    throw new ImageValidationError(
      "Trình duyệt không hỗ trợ xử lý ảnh bằng Canvas. Bạn hãy thử chọn ảnh nhỏ hơn 5MB nhé."
    );
  }

  ctx.imageSmoothingEnabled = true;
  ctx.imageSmoothingQuality = "high";

  if (fillWhiteBackground) {
    // Nền trắng giúp ảnh PNG trong suốt khi buộc chuyển sang JPEG không bị nền đen
    ctx.fillStyle = "#ffffff";
    ctx.fillRect(0, 0, width, height);
  }

  ctx.drawImage(img, 0, 0, width, height);
  return canvas;
}

function canvasToBlob(
  canvas: HTMLCanvasElement,
  mimeType: AllowedImageMimeType,
  quality?: number
): Promise<Blob | null> {
  return new Promise((resolve) => {
    canvas.toBlob(
      (blob) => resolve(blob),
      mimeType,
      mimeType === "image/png" ? undefined : quality
    );
  });
}

function buildOutputFileName(
  originalName: string,
  mimeType: AllowedImageMimeType
): string {
  const extMap: Record<AllowedImageMimeType, string> = {
    "image/jpeg": ".jpg",
    "image/png": ".png",
    "image/webp": ".webp",
  };
  const nextExt = extMap[mimeType];
  const baseName = originalName.replace(/\.[^/.]+$/, "").trim() || "image";
  return `${baseName}${nextExt}`;
}

async function encodeWithinLimit(
  img: HTMLImageElement,
  initialWidth: number,
  initialHeight: number,
  sourceMime: AllowedImageMimeType,
  maxBytes: number
): Promise<{
  blob: Blob;
  mimeType: AllowedImageMimeType;
  width: number;
  height: number;
} | null> {
  let width = initialWidth;
  let height = initialHeight;

  for (let round = 0; round <= MAX_RESIZE_ROUNDS; round += 1) {
    // Với PNG: thử giữ PNG sau resize ở vòng đầu; nếu vẫn > maxBytes thì chuyển sang JPEG để nén hiệu quả
    if (sourceMime === "image/png" && round === 0) {
      const pngCanvas = renderToCanvas(img, width, height, false);
      try {
        const pngBlob = await canvasToBlob(pngCanvas, "image/png");
        if (pngBlob && pngBlob.size <= maxBytes) {
          return { blob: pngBlob, mimeType: "image/png", width, height };
        }
      } finally {
        pngCanvas.width = 0;
        pngCanvas.height = 0;
      }
    }

    const targetMime: AllowedImageMimeType =
      sourceMime === "image/webp" ? "image/webp" : "image/jpeg";
    const needsWhiteBg = targetMime === "image/jpeg";
    const canvas = renderToCanvas(img, width, height, needsWhiteBg);

    try {
      for (const quality of QUALITY_STEPS) {
        const candidate = await canvasToBlob(canvas, targetMime, quality);
        if (!candidate) {
          continue;
        }
        const resolvedMime: AllowedImageMimeType = isAllowedImageMimeType(
          candidate.type
        )
          ? candidate.type
          : targetMime;
        if (candidate.size <= maxBytes) {
          return {
            blob: candidate,
            mimeType: resolvedMime,
            width,
            height,
          };
        }
      }

      // Fallback sang JPEG nếu trình duyệt xuất WebP kém hiệu quả
      if (targetMime === "image/webp") {
        const jpegCanvas = renderToCanvas(img, width, height, true);
        try {
          for (const quality of QUALITY_STEPS) {
            const jpegBlob = await canvasToBlob(
              jpegCanvas,
              "image/jpeg",
              quality
            );
            if (jpegBlob && jpegBlob.size <= maxBytes) {
              return {
                blob: jpegBlob,
                mimeType: "image/jpeg",
                width,
                height,
              };
            }
          }
        } finally {
          jpegCanvas.width = 0;
          jpegCanvas.height = 0;
        }
      }
    } finally {
      canvas.width = 0;
      canvas.height = 0;
    }

    const longestSide = Math.max(width, height);
    if (longestSide <= MIN_FALLBACK_DIMENSION) {
      break;
    }
    const nextWidth = Math.max(1, Math.round(width * 0.8));
    const nextHeight = Math.max(1, Math.round(height * 0.8));
    if (nextWidth === width && nextHeight === height) {
      break;
    }
    width = nextWidth;
    height = nextHeight;
  }

  return null;
}

/**
 * Validate và tự động nén/resize ảnh trên trình duyệt khi ảnh > 5MB hoặc cạnh dài > 2048px.
 * Nếu ảnh đã đạt chuẩn (<= 5MB và <= 2048px), giữ nguyên tệp gốc để gửi thẳng lên Backend.
 */
export async function compressImageIfNeeded(
  file: File,
  options: ImageCompressionOptions = {}
): Promise<ImageCompressionResult> {
  validateImageFile(file);

  const maxBytes = options.maxBytes ?? MAX_COMPRESSED_IMAGE_BYTES;
  const maxDimension = options.maxDimension ?? MAX_IMAGE_DIMENSION;
  const sourceMime = file.type.trim().toLowerCase() as AllowedImageMimeType;

  const img = await loadImageElement(file);
  const naturalWidth = img.naturalWidth || img.width;
  const naturalHeight = img.naturalHeight || img.height;

  if (naturalWidth <= 0 || naturalHeight <= 0) {
    throw new ImageValidationError(
      "Không xác định được kích thước ảnh. Bạn hãy chọn ảnh khác nhé."
    );
  }

  const longestSide = Math.max(naturalWidth, naturalHeight);
  if (file.size <= maxBytes && longestSide <= maxDimension) {
    return {
      file,
      compressed: false,
      originalBytes: file.size,
      finalBytes: file.size,
      width: naturalWidth,
      height: naturalHeight,
    };
  }

  const initialSize = calculateTargetSize(
    naturalWidth,
    naturalHeight,
    maxDimension
  );
  const encoded = await encodeWithinLimit(
    img,
    initialSize.width,
    initialSize.height,
    sourceMime,
    maxBytes
  );

  if (!encoded) {
    throw new ImageValidationError(
      "Không thể nén ảnh xuống dưới 5MB. Bạn hãy chọn một ảnh có dung lượng nhẹ hơn nhé."
    );
  }

  const compressedFile = new File(
    [encoded.blob],
    buildOutputFileName(file.name, encoded.mimeType),
    {
      type: encoded.mimeType,
      lastModified: Date.now(),
    }
  );

  return {
    file: compressedFile,
    compressed: true,
    originalBytes: file.size,
    finalBytes: compressedFile.size,
    width: encoded.width,
    height: encoded.height,
  };
}

import type {
  Gender,
  GradeLevel,
  PresetsResponse,
  Role,
} from "@/lib/types/auth";
import type { EdgeCaseTag } from "@/lib/types/moderation";

export const MAX_PROFILE_INTERESTS = 5;

/**
 * Danh mục preset tĩnh đồng bộ với backend ProfilePresets.java (RULE-S05, RULE-S06).
 * Dùng làm fallback tức thì trước khi tải GET /api/v1/presets.
 */
export const FALLBACK_PRESETS: PresetsResponse = {
  avatars: [
    "/presets/avatars/cat-blue.png",
    "/presets/avatars/fox-orange.png",
    "/presets/avatars/panda-mint.png",
    "/presets/avatars/rabbit-pink.png",
    "/presets/avatars/owl-purple.png",
    "/presets/avatars/bear-yellow.png",
  ],
  covers: [
    "/presets/covers/sky-pastel.png",
    "/presets/covers/forest-mint.png",
    "/presets/covers/sunset-peach.png",
    "/presets/covers/space-indigo.png",
  ],
  groupAvatars: [
    "/presets/groups/art-palette.png",
    "/presets/groups/book-club.png",
    "/presets/groups/science-lab.png",
    "/presets/groups/sports-star.png",
    "/presets/groups/music-note.png",
    "/presets/groups/nature-leaf.png",
  ],
  interests: [
    "DRAWING",
    "READING",
    "SCIENCE",
    "SPORTS",
    "MUSIC",
    "CODING",
    "NATURE",
    "COOKING",
  ],
};

export const INTEREST_LABELS: Record<string, string> = {
  DRAWING: "Vẽ tranh",
  READING: "Đọc sách",
  SCIENCE: "Khoa học",
  SPORTS: "Thể thao",
  MUSIC: "Âm nhạc",
  CODING: "Lập trình",
  NATURE: "Thiên nhiên",
  COOKING: "Nấu ăn",
};

export const GRADE_LEVEL_LABELS: Record<GradeLevel, string> = {
  PRIMARY: "Tiểu học",
  SECONDARY: "Trung học cơ sở",
  HIGH_SCHOOL: "Trung học phổ thông",
  UNIVERSITY: "Đại học / Cao đẳng",
};

export const GENDER_LABELS: Record<Gender, string> = {
  UNSPECIFIED: "Không chia sẻ",
  MALE: "Nam",
  FEMALE: "Nữ",
};

export const ROLE_LABELS: Record<Role, string> = {
  USER: "Học sinh",
  MODERATOR: "Kiểm duyệt viên 24/7",
  ADMIN: "Quản trị hệ thống",
};

export const EDGE_CASE_TAG_LABELS: Record<EdgeCaseTag, string> = {
  sarcasm: "Mỉa mai / Nói ngược",
  slang_teencode: "Tiếng lóng / Teencode",
  long_thread_context: "Ngữ cảnh hội thoại dài",
  coordinated_harassment: "Công kích lặp lại / Có tổ chức",
  quote_or_defense: "Trích dẫn / Can ngăn",
  ocr_meme: "Chữ trên ảnh / Meme (OCR)",
  visual_safety_borderline: "Ảnh vùng xám cần người xem",
  false_positive_ai: "AI báo nhầm",
};

export function getInterestLabel(code: string): string {
  return INTEREST_LABELS[code] ?? code;
}

export function getDefaultRouteForRole(role: Role | null | undefined): string {
  switch (role) {
    case "MODERATOR":
      return "/moderation/queue";
    case "ADMIN":
      return "/admin/users";
    default:
      return "/";
  }
}

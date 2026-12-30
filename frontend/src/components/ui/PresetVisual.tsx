"use client";

import type { ComponentType } from "react";
import {
  Bird,
  BookOpen,
  Cat,
  CloudSun,
  Dog,
  FlaskConical,
  Leaf,
  Music,
  Palette,
  PawPrint,
  Rabbit,
  Smile,
  Sparkles,
  Sunset,
  Trees,
  Trophy,
  UsersRound,
} from "lucide-react";

type LucideIconComponent = ComponentType<{
  className?: string;
  "aria-hidden"?: boolean;
}>;

export type PresetCategory = "avatar" | "cover" | "group";

export interface PresetVisualMeta {
  url: string;
  category: PresetCategory;
  label: string;
  gradientClassName: string;
  iconColorClassName: string;
  ringClassName: string;
  accentBlobClassName: string;
  icon: LucideIconComponent;
}

/**
 * Ánh xạ toàn bộ preset tĩnh trong FALLBACK_PRESETS (đồng bộ ProfilePresets.java — RULE-S05)
 * sang huy hiệu / banner vector pastel thân thiện học sinh, tránh lỗi 404 broken <img>.
 */
const PRESET_VISUAL_REGISTRY: Record<string, PresetVisualMeta> = {
  // Avatars
  "/presets/avatars/cat-blue.png": {
    url: "/presets/avatars/cat-blue.png",
    category: "avatar",
    label: "Mèo xanh dương",
    gradientClassName: "from-sky-100 via-blue-100 to-indigo-100",
    iconColorClassName: "text-blue-700",
    ringClassName: "ring-blue-200",
    accentBlobClassName: "bg-blue-300/35",
    icon: Cat,
  },
  "/presets/avatars/fox-orange.png": {
    url: "/presets/avatars/fox-orange.png",
    category: "avatar",
    label: "Cáo cam năng động",
    gradientClassName: "from-amber-100 via-orange-100 to-rose-100",
    iconColorClassName: "text-orange-700",
    ringClassName: "ring-orange-200",
    accentBlobClassName: "bg-orange-300/35",
    icon: Dog,
  },
  "/presets/avatars/panda-mint.png": {
    url: "/presets/avatars/panda-mint.png",
    category: "avatar",
    label: "Gấu trúc bạc hà",
    gradientClassName: "from-emerald-100 via-teal-100 to-cyan-100",
    iconColorClassName: "text-teal-700",
    ringClassName: "ring-teal-200",
    accentBlobClassName: "bg-teal-300/35",
    icon: PawPrint,
  },
  "/presets/avatars/rabbit-pink.png": {
    url: "/presets/avatars/rabbit-pink.png",
    category: "avatar",
    label: "Thỏ hồng đáng yêu",
    gradientClassName: "from-pink-100 via-rose-100 to-fuchsia-100",
    iconColorClassName: "text-pink-700",
    ringClassName: "ring-pink-200",
    accentBlobClassName: "bg-pink-300/35",
    icon: Rabbit,
  },
  "/presets/avatars/owl-purple.png": {
    url: "/presets/avatars/owl-purple.png",
    category: "avatar",
    label: "Cú tím thông thái",
    gradientClassName: "from-violet-100 via-purple-100 to-indigo-100",
    iconColorClassName: "text-violet-700",
    ringClassName: "ring-violet-200",
    accentBlobClassName: "bg-violet-300/35",
    icon: Bird,
  },
  "/presets/avatars/bear-yellow.png": {
    url: "/presets/avatars/bear-yellow.png",
    category: "avatar",
    label: "Gấu vàng thân thiện",
    gradientClassName: "from-yellow-100 via-amber-100 to-orange-100",
    iconColorClassName: "text-amber-700",
    ringClassName: "ring-amber-200",
    accentBlobClassName: "bg-amber-300/35",
    icon: Smile,
  },

  // Covers
  "/presets/covers/sky-pastel.png": {
    url: "/presets/covers/sky-pastel.png",
    category: "cover",
    label: "Bầu trời xanh mát",
    gradientClassName: "from-sky-200 via-blue-100 to-indigo-200",
    iconColorClassName: "text-blue-700",
    ringClassName: "ring-blue-200",
    accentBlobClassName: "bg-white/45",
    icon: CloudSun,
  },
  "/presets/covers/forest-mint.png": {
    url: "/presets/covers/forest-mint.png",
    category: "cover",
    label: "Khu rừng bạc hà",
    gradientClassName: "from-emerald-200 via-teal-100 to-lime-100",
    iconColorClassName: "text-emerald-800",
    ringClassName: "ring-emerald-200",
    accentBlobClassName: "bg-white/45",
    icon: Trees,
  },
  "/presets/covers/sunset-peach.png": {
    url: "/presets/covers/sunset-peach.png",
    category: "cover",
    label: "Hoàng hôn cam đào",
    gradientClassName: "from-amber-200 via-orange-100 to-rose-200",
    iconColorClassName: "text-orange-800",
    ringClassName: "ring-orange-200",
    accentBlobClassName: "bg-white/45",
    icon: Sunset,
  },
  "/presets/covers/space-indigo.png": {
    url: "/presets/covers/space-indigo.png",
    category: "cover",
    label: "Vũ trụ diệu kỳ",
    gradientClassName: "from-indigo-300 via-violet-200 to-sky-200",
    iconColorClassName: "text-indigo-900",
    ringClassName: "ring-indigo-300",
    accentBlobClassName: "bg-white/40",
    icon: Sparkles,
  },

  // Group Avatars
  "/presets/groups/art-palette.png": {
    url: "/presets/groups/art-palette.png",
    category: "group",
    label: "CLB Mỹ thuật",
    gradientClassName: "from-pink-100 via-rose-100 to-amber-100",
    iconColorClassName: "text-rose-700",
    ringClassName: "ring-rose-200",
    accentBlobClassName: "bg-rose-300/35",
    icon: Palette,
  },
  "/presets/groups/book-club.png": {
    url: "/presets/groups/book-club.png",
    category: "group",
    label: "CLB Đọc sách",
    gradientClassName: "from-sky-100 via-blue-100 to-cyan-100",
    iconColorClassName: "text-blue-700",
    ringClassName: "ring-blue-200",
    accentBlobClassName: "bg-blue-300/35",
    icon: BookOpen,
  },
  "/presets/groups/science-lab.png": {
    url: "/presets/groups/science-lab.png",
    category: "group",
    label: "CLB Khoa học",
    gradientClassName: "from-cyan-100 via-teal-100 to-emerald-100",
    iconColorClassName: "text-teal-700",
    ringClassName: "ring-teal-200",
    accentBlobClassName: "bg-teal-300/35",
    icon: FlaskConical,
  },
  "/presets/groups/sports-star.png": {
    url: "/presets/groups/sports-star.png",
    category: "group",
    label: "CLB Thể thao",
    gradientClassName: "from-amber-100 via-orange-100 to-yellow-100",
    iconColorClassName: "text-orange-700",
    ringClassName: "ring-orange-200",
    accentBlobClassName: "bg-orange-300/35",
    icon: Trophy,
  },
  "/presets/groups/music-note.png": {
    url: "/presets/groups/music-note.png",
    category: "group",
    label: "CLB Âm nhạc",
    gradientClassName: "from-violet-100 via-purple-100 to-pink-100",
    iconColorClassName: "text-purple-700",
    ringClassName: "ring-purple-200",
    accentBlobClassName: "bg-purple-300/35",
    icon: Music,
  },
  "/presets/groups/nature-leaf.png": {
    url: "/presets/groups/nature-leaf.png",
    category: "group",
    label: "CLB Thiên nhiên",
    gradientClassName: "from-emerald-100 via-green-100 to-lime-100",
    iconColorClassName: "text-emerald-700",
    ringClassName: "ring-emerald-200",
    accentBlobClassName: "bg-emerald-300/35",
    icon: Leaf,
  },
};

export function getPresetVisualMeta(
  presetUrl: string | null | undefined
): PresetVisualMeta | null {
  if (!presetUrl) {
    return null;
  }
  return PRESET_VISUAL_REGISTRY[presetUrl.trim()] ?? null;
}

export function getPresetLabel(presetUrl: string | null | undefined): string {
  const meta = getPresetVisualMeta(presetUrl);
  if (meta) {
    return meta.label;
  }
  if (!presetUrl) {
    return "Mặc định";
  }
  const fileName = presetUrl.split("/").pop()?.replace(/\.[^.]+$/, "") ?? "";
  return fileName ? fileName.replace(/[-_]+/g, " ") : "Mặc định";
}

function getInitials(displayName?: string | null, fallbackName?: string | null): string {
  const source = (displayName || fallbackName || "V").trim();
  const parts = source.split(/\s+/).filter(Boolean);
  if (parts.length >= 2) {
    return `${parts[0][0]}${parts[parts.length - 1][0]}`.toUpperCase();
  }
  return source.slice(0, 2).toUpperCase();
}

export type PresetAvatarSize = "xs" | "sm" | "md" | "lg" | "xl";

const AVATAR_SIZE_STYLES: Record<
  PresetAvatarSize,
  { box: string; icon: string; text: string }
> = {
  xs: { box: "h-7 w-7", icon: "h-3.5 w-3.5", text: "text-[11px]" },
  sm: { box: "h-8 w-8", icon: "h-4 w-4", text: "text-xs" },
  md: { box: "h-10 w-10", icon: "h-5 w-5", text: "text-sm" },
  lg: { box: "h-12 w-12", icon: "h-6 w-6", text: "text-base" },
  xl: { box: "h-20 w-20 sm:h-24 sm:w-24", icon: "h-9 w-9 sm:h-11 sm:w-11", text: "text-2xl sm:text-3xl" },
};

export interface PresetAvatarProps {
  presetUrl?: string | null;
  displayName?: string | null;
  username?: string | null;
  size?: PresetAvatarSize;
  shape?: "circle" | "rounded";
  /** Hiển thị biểu tượng nhóm mặc định thay vì initials khi là ảnh đại diện nhóm chưa chọn preset. */
  isGroupFallback?: boolean;
  className?: string;
}

/**
 * Hiển thị ảnh đại diện người dùng hoặc nhóm từ danh mục preset an toàn.
 * Tuyệt đối không tạo thẻ <img> trỏ /presets/*.png khi chưa có tệp ảnh tĩnh.
 */
export function PresetAvatar({
  presetUrl,
  displayName,
  username,
  size = "md",
  shape = "circle",
  isGroupFallback = false,
  className = "",
}: PresetAvatarProps) {
  const meta = getPresetVisualMeta(presetUrl);
  const sizeTokens = AVATAR_SIZE_STYLES[size];
  const shapeClass = shape === "rounded" ? "rounded-2xl" : "rounded-full";

  if (meta) {
    const Icon = meta.icon;
    return (
      <span
        role="img"
        aria-label={
          displayName
            ? `Ảnh đại diện ${meta.label} của ${displayName}`
            : `Ảnh đại diện ${meta.label}`
        }
        title={meta.label}
        className={[
          "relative inline-flex shrink-0 items-center justify-center overflow-hidden bg-gradient-to-br ring-1 ring-inset shadow-xs",
          meta.gradientClassName,
          meta.ringClassName,
          sizeTokens.box,
          shapeClass,
          className,
        ]
          .filter(Boolean)
          .join(" ")}
      >
        <span
          aria-hidden="true"
          className={`pointer-events-none absolute -right-1.5 -top-1.5 h-1/2 w-1/2 rounded-full ${meta.accentBlobClassName}`}
        />
        <Icon
          className={`relative z-10 shrink-0 ${sizeTokens.icon} ${meta.iconColorClassName}`}
          aria-hidden={true}
        />
      </span>
    );
  }

  if (isGroupFallback) {
    return (
      <span
        role="img"
        aria-label={displayName ? `Nhóm ${displayName}` : "Ảnh đại diện nhóm"}
        className={[
          "inline-flex shrink-0 items-center justify-center bg-gradient-to-br from-blue-100 via-sky-100 to-indigo-100 text-brand ring-1 ring-inset ring-blue-200 shadow-xs",
          sizeTokens.box,
          shapeClass,
          className,
        ]
          .filter(Boolean)
          .join(" ")}
      >
        <UsersRound className={sizeTokens.icon} aria-hidden={true} />
      </span>
    );
  }

  return (
    <span
      aria-hidden="true"
      className={[
        "inline-flex shrink-0 items-center justify-center bg-brand font-bold text-on-brand shadow-xs",
        sizeTokens.box,
        sizeTokens.text,
        shapeClass,
        className,
      ]
        .filter(Boolean)
        .join(" ")}
    >
      {getInitials(displayName, username)}
    </span>
  );
}

export interface PresetCoverProps {
  presetUrl?: string | null;
  heightClassName?: string;
  showLabelBadge?: boolean;
  className?: string;
}

/**
 * Hiển thị ảnh bìa hồ sơ cá nhân hoặc ảnh thu nhỏ trong bộ chọn Preset ảnh bìa.
 */
export function PresetCover({
  presetUrl,
  heightClassName = "h-36 sm:h-48",
  showLabelBadge = false,
  className = "",
}: PresetCoverProps) {
  const meta = getPresetVisualMeta(presetUrl);
  const gradient =
    meta?.gradientClassName ?? "from-blue-200 via-sky-100 to-indigo-100";
  const Icon = meta?.icon ?? Sparkles;
  const iconColor = meta?.iconColorClassName ?? "text-blue-700";
  const label = meta?.label ?? "Mặc định ViKids";

  return (
    <div
      role="img"
      aria-label={`Ảnh bìa ${label}`}
      className={[
        "relative w-full overflow-hidden bg-gradient-to-r",
        gradient,
        heightClassName,
        className,
      ]
        .filter(Boolean)
        .join(" ")}
    >
      {/* Họa tiết mềm pastel thân thiện học sinh */}
      <span
        aria-hidden="true"
        className="pointer-events-none absolute -left-10 -top-10 h-40 w-40 rounded-full bg-white/40 blur-xs"
      />
      <span
        aria-hidden="true"
        className="pointer-events-none absolute -bottom-12 right-8 h-44 w-44 rounded-full bg-white/35 blur-xs"
      />
      <span
        aria-hidden="true"
        className="pointer-events-none absolute right-6 top-1/2 -translate-y-1/2 opacity-20"
      >
        <Icon className={`h-24 w-24 ${iconColor}`} aria-hidden={true} />
      </span>

      {showLabelBadge && (
        <span className="absolute bottom-2.5 right-3 inline-flex items-center gap-1.5 rounded-full bg-white/85 px-2.5 py-1 text-xs font-semibold text-ink shadow-xs backdrop-blur-xs">
          <Icon className={`h-3.5 w-3.5 ${iconColor}`} aria-hidden={true} />
          <span>{label}</span>
        </span>
      )}
    </div>
  );
}

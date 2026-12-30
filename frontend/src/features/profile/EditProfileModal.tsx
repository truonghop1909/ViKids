"use client";

import { useEffect, useId, useState, type FormEvent } from "react";
import { AlertCircle, Check, Loader2, Sparkles } from "lucide-react";
import { Modal } from "@/components/ui/Modal";
import {
  getPresetLabel,
  PresetAvatar,
  PresetCover,
} from "@/components/ui/PresetVisual";
import { useAuth } from "@/hooks/useAuth";
import { getFriendlyErrorMessage } from "@/lib/api-client";
import { userApi } from "@/lib/endpoints";
import {
  FALLBACK_PRESETS,
  GENDER_LABELS,
  getInterestLabel,
  GRADE_LEVEL_LABELS,
  MAX_PROFILE_INTERESTS,
} from "@/lib/presets";
import type {
  Gender,
  GradeLevel,
  PresetsResponse,
  UpdateProfileRequest,
  UserProfileResponse,
} from "@/lib/types/auth";

export interface EditProfileModalProps {
  open: boolean;
  onClose: () => void;
  profile: UserProfileResponse;
  onSaved: (updatedProfile: UserProfileResponse) => void;
}

const MAX_DISPLAY_NAME_LENGTH = 100;
const MAX_BIO_LENGTH = 500;

const GRADE_OPTIONS: readonly GradeLevel[] = [
  "PRIMARY",
  "SECONDARY",
  "HIGH_SCHOOL",
  "UNIVERSITY",
];

const GENDER_OPTIONS: readonly Gender[] = ["UNSPECIFIED", "MALE", "FEMALE"];

function normalizeNullableText(value: string | null | undefined): string | null {
  if (!value) return null;
  const trimmed = value.trim();
  return trimmed.length > 0 ? trimmed : null;
}

function areStringArraysEqual(a: readonly string[], b: readonly string[]): boolean {
  if (a.length !== b.length) return false;
  return a.every((val, idx) => val === b[idx]);
}

/**
 * Hộp thoại chỉnh sửa hồ sơ học sinh (PATCH /api/v1/users/me — partial update theo docs/04 Mục 3).
 * Chỉ gửi các trường có thay đổi và gửi null khi xóa trường nullable; avatar/cover/interests lấy từ whitelist preset.
 */
export function EditProfileModal({
  open,
  onClose,
  profile,
  onSaved,
}: EditProfileModalProps) {
  const { refreshMe } = useAuth();

  const displayNameId = useId();
  const bioId = useId();
  const gradeId = useId();
  const genderId = useId();
  const formId = useId();

  const [presets, setPresets] = useState<PresetsResponse>(FALLBACK_PRESETS);
  const [displayName, setDisplayName] = useState(profile.displayName ?? "");
  const [bio, setBio] = useState(profile.bio ?? "");
  const [avatarUrl, setAvatarUrl] = useState<string | null>(profile.avatarUrl);
  const [coverUrl, setCoverUrl] = useState<string | null>(profile.coverUrl);
  const [gradeLevel, setGradeLevel] = useState<GradeLevel | null>(
    profile.gradeLevel
  );
  const [gender, setGender] = useState<Gender | null>(profile.gender);
  const [interests, setInterests] = useState<string[]>(profile.interests ?? []);

  const [saving, setSaving] = useState(false);
  const [errorMessage, setErrorMessage] = useState<string | null>(null);

  // Nạp lại dữ liệu form mỗi lần mở modal
  useEffect(() => {
    if (!open) return;
    setDisplayName(profile.displayName ?? "");
    setBio(profile.bio ?? "");
    setAvatarUrl(profile.avatarUrl);
    setCoverUrl(profile.coverUrl);
    setGradeLevel(profile.gradeLevel);
    setGender(profile.gender);
    setInterests(profile.interests ?? []);
    setErrorMessage(null);
  }, [open, profile]);

  // Tải danh mục preset an toàn từ GET /api/v1/presets (fallback tĩnh FALLBACK_PRESETS)
  useEffect(() => {
    if (!open) return;
    let cancelled = false;
    (async () => {
      try {
        const serverPresets = await userApi.getPresets();
        if (!cancelled) {
          setPresets(serverPresets);
        }
      } catch {
        // Giữ nguyên FALLBACK_PRESETS đồng bộ với ProfilePresets.java nếu mạng chập chờn
      }
    })();
    return () => {
      cancelled = true;
    };
  }, [open]);

  function toggleInterest(code: string) {
    setErrorMessage(null);
    setInterests((prev) => {
      if (prev.includes(code)) {
        return prev.filter((item) => item !== code);
      }
      if (prev.length >= MAX_PROFILE_INTERESTS) {
        return prev;
      }
      return [...prev, code];
    });
  }

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (saving) return;

    const nextDisplayName = displayName.trim();
    if (!nextDisplayName) {
      setErrorMessage("Tên hiển thị không được để trống nhé.");
      return;
    }
    if (nextDisplayName.length > MAX_DISPLAY_NAME_LENGTH) {
      setErrorMessage(
        `Tên hiển thị tối đa ${MAX_DISPLAY_NAME_LENGTH} ký tự.`
      );
      return;
    }

    const nextBio = normalizeNullableText(bio);
    if (nextBio && nextBio.length > MAX_BIO_LENGTH) {
      setErrorMessage(
        `Giới thiệu bản thân tối đa ${MAX_BIO_LENGTH} ký tự.`
      );
      return;
    }

    if (interests.length > MAX_PROFILE_INTERESTS) {
      setErrorMessage(
        `Bạn chỉ được chọn tối đa ${MAX_PROFILE_INTERESTS} sở thích thôi nhé.`
      );
      return;
    }

    // Dựng payload partial update: chỉ gửi các trường thực sự thay đổi
    const payload: UpdateProfileRequest = {};
    if (nextDisplayName !== (profile.displayName ?? "").trim()) {
      payload.displayName = nextDisplayName;
    }
    if (nextBio !== normalizeNullableText(profile.bio)) {
      payload.bio = nextBio;
    }
    if (avatarUrl !== profile.avatarUrl) {
      payload.avatarUrl = avatarUrl;
    }
    if (coverUrl !== profile.coverUrl) {
      payload.coverUrl = coverUrl;
    }
    if (gradeLevel !== profile.gradeLevel) {
      payload.gradeLevel = gradeLevel;
    }
    if (gender !== profile.gender) {
      payload.gender = gender;
    }
    if (!areStringArraysEqual(interests, profile.interests ?? [])) {
      payload.interests = interests;
    }

    if (Object.keys(payload).length === 0) {
      onClose();
      return;
    }

    setSaving(true);
    setErrorMessage(null);
    try {
      const updated = await userApi.updateMyProfile(payload);
      await refreshMe();
      onSaved(updated);
      onClose();
    } catch (err) {
      setErrorMessage(
        getFriendlyErrorMessage(
          err,
          "Không thể lưu thay đổi hồ sơ lúc này. Bạn thử lại nhé."
        )
      );
    } finally {
      setSaving(false);
    }
  }

  const bioLength = bio.length;
  const isBioOverLimit = bioLength > MAX_BIO_LENGTH;
  const isNameOverLimit = displayName.trim().length > MAX_DISPLAY_NAME_LENGTH;

  return (
    <Modal
      open={open}
      onClose={() => {
        if (!saving) onClose();
      }}
      title="Chỉnh sửa hồ sơ cá nhân"
      description="Tùy chỉnh thông tin và hình ảnh an toàn từ bộ preset ViKids."
      maxWidthClassName="max-w-2xl"
      footer={
        <>
          <button
            type="button"
            onClick={onClose}
            disabled={saving}
            className="inline-flex min-h-10 items-center justify-center rounded-xl border border-line-strong bg-surface px-4 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted disabled:opacity-50"
          >
            Hủy
          </button>
          <button
            type="submit"
            form={formId}
            disabled={saving || isBioOverLimit || isNameOverLimit}
            className="inline-flex min-h-10 items-center justify-center gap-1.5 rounded-xl bg-brand px-5 py-2 text-sm font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover disabled:opacity-60"
          >
            {saving && (
              <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
            )}
            <span>{saving ? "Đang lưu..." : "Lưu thay đổi"}</span>
          </button>
        </>
      }
    >
      <form id={formId} onSubmit={handleSubmit} className="space-y-5">
        {errorMessage && (
          <div
            role="alert"
            className="flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3.5 py-2.5 text-sm font-medium text-rose-800"
          >
            <AlertCircle
              className="mt-0.5 h-4 w-4 shrink-0"
              aria-hidden="true"
            />
            <span>{errorMessage}</span>
          </div>
        )}

        {/* Tên hiển thị & Giới thiệu */}
        <div className="space-y-4">
          <div>
            <div className="mb-1.5 flex items-center justify-between gap-2">
              <label
                htmlFor={displayNameId}
                className="text-sm font-bold text-ink"
              >
                Tên hiển thị <span className="text-danger">*</span>
              </label>
              <span
                className={`text-xs font-semibold tabular-nums ${
                  isNameOverLimit ? "text-danger" : "text-ink-muted"
                }`}
              >
                {displayName.trim().length}/{MAX_DISPLAY_NAME_LENGTH}
              </span>
            </div>
            <input
              id={displayNameId}
              type="text"
              value={displayName}
              onChange={(e) => {
                setDisplayName(e.target.value);
                setErrorMessage(null);
              }}
              maxLength={120}
              disabled={saving}
              required
              placeholder="Ví dụ: Nguyễn Minh An"
              className="min-h-11 w-full rounded-xl border border-line-strong bg-surface px-3.5 py-2 text-sm text-ink focus:border-brand focus:outline-none focus:ring-2 focus:ring-brand/20"
            />
          </div>

          <div>
            <div className="mb-1.5 flex items-center justify-between gap-2">
              <label htmlFor={bioId} className="text-sm font-bold text-ink">
                Giới thiệu ngắn
              </label>
              <span
                className={`text-xs font-semibold tabular-nums ${
                  isBioOverLimit ? "text-danger" : "text-ink-muted"
                }`}
              >
                {bioLength}/{MAX_BIO_LENGTH}
              </span>
            </div>
            <textarea
              id={bioId}
              rows={3}
              value={bio}
              onChange={(e) => {
                setBio(e.target.value);
                setErrorMessage(null);
              }}
              disabled={saving}
              placeholder="Chia sẻ một chút về sở thích học tập hoặc điều bạn yêu thích (để trống nếu muốn xóa)..."
              className="w-full resize-y rounded-xl border border-line-strong bg-surface px-3.5 py-2.5 text-sm text-ink focus:border-brand focus:outline-none focus:ring-2 focus:ring-brand/20"
            />
          </div>
        </div>

        {/* Bộ chọn Ảnh đại diện preset an toàn */}
        <fieldset className="space-y-2.5">
          <legend className="text-sm font-bold text-ink">
            Ảnh đại diện an toàn (Preset)
          </legend>
          <div className="grid grid-cols-2 gap-2.5 sm:grid-cols-4">
            <button
              type="button"
              onClick={() => setAvatarUrl(null)}
              disabled={saving}
              aria-pressed={avatarUrl === null}
              className={[
                "flex flex-col items-center gap-1.5 rounded-xl border p-2.5 text-center transition-all",
                avatarUrl === null
                  ? "border-brand bg-brand-soft/70 ring-2 ring-brand/30"
                  : "border-line bg-surface hover:border-line-strong hover:bg-surface-muted/50",
              ].join(" ")}
            >
              <PresetAvatar
                presetUrl={null}
                displayName={displayName || profile.username}
                username={profile.username}
                size="md"
              />
              <span className="text-xs font-semibold text-ink">Mặc định</span>
            </button>

            {presets.avatars.map((url) => {
              const selected = avatarUrl === url;
              return (
                <button
                  key={url}
                  type="button"
                  onClick={() => setAvatarUrl(url)}
                  disabled={saving}
                  aria-pressed={selected}
                  className={[
                    "relative flex flex-col items-center gap-1.5 rounded-xl border p-2.5 text-center transition-all",
                    selected
                      ? "border-brand bg-brand-soft/70 ring-2 ring-brand/30"
                      : "border-line bg-surface hover:border-line-strong hover:bg-surface-muted/50",
                  ].join(" ")}
                >
                  {selected && (
                    <span
                      aria-hidden="true"
                      className="absolute right-1.5 top-1.5 flex h-5 w-5 items-center justify-center rounded-full bg-brand text-white"
                    >
                      <Check className="h-3 w-3" />
                    </span>
                  )}
                  <PresetAvatar
                    presetUrl={url}
                    displayName={displayName || profile.username}
                    username={profile.username}
                    size="md"
                  />
                  <span className="line-clamp-1 text-xs font-semibold text-ink">
                    {getPresetLabel(url)}
                  </span>
                </button>
              );
            })}
          </div>
        </fieldset>

        {/* Bộ chọn Ảnh bìa preset an toàn */}
        <fieldset className="space-y-2.5">
          <legend className="text-sm font-bold text-ink">
            Ảnh bìa trang cá nhân (Preset)
          </legend>
          <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
            <button
              type="button"
              onClick={() => setCoverUrl(null)}
              disabled={saving}
              aria-pressed={coverUrl === null}
              className={[
                "overflow-hidden rounded-xl border text-left transition-all",
                coverUrl === null
                  ? "border-brand ring-2 ring-brand/30"
                  : "border-line hover:border-line-strong",
              ].join(" ")}
            >
              <PresetCover
                presetUrl={null}
                heightClassName="h-16"
                showLabelBadge
              />
            </button>

            {presets.covers.map((url) => {
              const selected = coverUrl === url;
              return (
                <button
                  key={url}
                  type="button"
                  onClick={() => setCoverUrl(url)}
                  disabled={saving}
                  aria-pressed={selected}
                  className={[
                    "relative overflow-hidden rounded-xl border text-left transition-all",
                    selected
                      ? "border-brand ring-2 ring-brand/30"
                      : "border-line hover:border-line-strong",
                  ].join(" ")}
                >
                  {selected && (
                    <span
                      aria-hidden="true"
                      className="absolute left-2 top-2 z-10 flex h-5 w-5 items-center justify-center rounded-full bg-brand text-white shadow-xs"
                    >
                      <Check className="h-3 w-3" />
                    </span>
                  )}
                  <PresetCover
                    presetUrl={url}
                    heightClassName="h-16"
                    showLabelBadge
                  />
                </button>
              );
            })}
          </div>
        </fieldset>

        {/* Cấp học & Giới tính */}
        <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
          <div>
            <label
              htmlFor={gradeId}
              className="mb-1.5 block text-sm font-bold text-ink"
            >
              Cấp học
            </label>
            <select
              id={gradeId}
              value={gradeLevel ?? ""}
              onChange={(e) =>
                setGradeLevel(
                  e.target.value ? (e.target.value as GradeLevel) : null
                )
              }
              disabled={saving}
              className="min-h-11 w-full rounded-xl border border-line-strong bg-surface px-3.5 py-2 text-sm text-ink focus:border-brand focus:outline-none focus:ring-2 focus:ring-brand/20"
            >
              <option value="">Không chia sẻ</option>
              {GRADE_OPTIONS.map((opt) => (
                <option key={opt} value={opt}>
                  {GRADE_LEVEL_LABELS[opt]}
                </option>
              ))}
            </select>
          </div>

          <div>
            <label
              htmlFor={genderId}
              className="mb-1.5 block text-sm font-bold text-ink"
            >
              Giới tính
            </label>
            <select
              id={genderId}
              value={gender ?? ""}
              onChange={(e) =>
                setGender(e.target.value ? (e.target.value as Gender) : null)
              }
              disabled={saving}
              className="min-h-11 w-full rounded-xl border border-line-strong bg-surface px-3.5 py-2 text-sm text-ink focus:border-brand focus:outline-none focus:ring-2 focus:ring-brand/20"
            >
              <option value="">Không hiển thị</option>
              {GENDER_OPTIONS.map((opt) => (
                <option key={opt} value={opt}>
                  {GENDER_LABELS[opt]}
                </option>
              ))}
            </select>
          </div>
        </div>

        {/* Sở thích (tối đa 5 thẻ whitelist) */}
        <fieldset className="space-y-2.5">
          <div className="flex items-center justify-between gap-2">
            <legend className="inline-flex items-center gap-1.5 text-sm font-bold text-ink">
              <Sparkles className="h-4 w-4 text-sunny" aria-hidden="true" />
              <span>Sở thích</span>
            </legend>
            <span className="text-xs font-semibold text-ink-muted">
              Đã chọn {interests.length}/{MAX_PROFILE_INTERESTS}
            </span>
          </div>

          <div className="flex flex-wrap gap-2">
            {presets.interests.map((code) => {
              const selected = interests.includes(code);
              const reachedCap =
                !selected && interests.length >= MAX_PROFILE_INTERESTS;
              return (
                <button
                  key={code}
                  type="button"
                  onClick={() => toggleInterest(code)}
                  disabled={saving || reachedCap}
                  aria-pressed={selected}
                  className={[
                    "inline-flex min-h-9 items-center gap-1.5 rounded-full border px-3.5 py-1.5 text-xs font-semibold transition-colors",
                    selected
                      ? "border-brand bg-brand text-on-brand shadow-xs"
                      : "border-line-strong bg-surface text-ink hover:bg-surface-muted disabled:opacity-45",
                  ].join(" ")}
                >
                  {selected && <Check className="h-3.5 w-3.5" aria-hidden="true" />}
                  <span>{getInterestLabel(code)}</span>
                </button>
              );
            })}
          </div>
        </fieldset>
      </form>
    </Modal>
  );
}

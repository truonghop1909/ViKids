"use client";

import { useEffect, useId, useState, type FormEvent } from "react";
import { useRouter } from "next/navigation";
import {
  AlertCircle,
  Check,
  Globe,
  Loader2,
  Lock,
  UsersRound,
} from "lucide-react";
import { Modal } from "@/components/ui/Modal";
import { getPresetLabel, PresetAvatar } from "@/components/ui/PresetVisual";
import { getFriendlyErrorMessage } from "@/lib/api-client";
import { groupApi, userApi } from "@/lib/endpoints";
import { FALLBACK_PRESETS } from "@/lib/presets";
import type { PresetsResponse } from "@/lib/types/auth";
import type { GroupPrivacy, GroupResponse } from "@/lib/types/group";

export const MAX_GROUP_NAME_LENGTH = 120;
export const MAX_GROUP_DESCRIPTION_LENGTH = 2000;

export interface CreateGroupModalProps {
  open: boolean;
  onClose: () => void;
  onCreated?: (group: GroupResponse) => void;
  /** Chuyển thẳng tới /groups/[groupId] sau khi tạo xong nếu caller yêu cầu. */
  redirectToGroup?: boolean;
}

/**
 * Hộp thoại tạo Nhóm cộng đồng mới (POST /api/v1/groups).
 * Chỉ cho chọn ảnh đại diện nhóm từ preset whitelist an toàn (RULE-S05), không cho nhập URL ngoài.
 */
export function CreateGroupModal({
  open,
  onClose,
  onCreated,
  redirectToGroup = false,
}: CreateGroupModalProps) {
  const router = useRouter();
  const formId = useId();
  const nameInputId = useId();
  const descInputId = useId();

  const [presets, setPresets] = useState<PresetsResponse>(FALLBACK_PRESETS);
  const [name, setName] = useState("");
  const [description, setDescription] = useState("");
  const [privacy, setPrivacy] = useState<GroupPrivacy>("PUBLIC");
  const [avatarUrl, setAvatarUrl] = useState<string | null>(null);

  const [submitting, setSubmitting] = useState(false);
  const [errorMessage, setErrorMessage] = useState<string | null>(null);

  useEffect(() => {
    if (!open) return;
    setName("");
    setDescription("");
    setPrivacy("PUBLIC");
    setAvatarUrl(null);
    setErrorMessage(null);

    let cancelled = false;
    (async () => {
      try {
        const res = await userApi.getPresets();
        if (!cancelled) {
          setPresets(res);
        }
      } catch {
        // Fallback an toàn với FALLBACK_PRESETS
      }
    })();

    return () => {
      cancelled = true;
    };
  }, [open]);

  const trimmedName = name.trim();
  const trimmedDesc = description.trim();
  const isOverNameLimit = trimmedName.length > MAX_GROUP_NAME_LENGTH;
  const isOverDescLimit = trimmedDesc.length > MAX_GROUP_DESCRIPTION_LENGTH;

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (submitting) return;

    if (!trimmedName) {
      setErrorMessage("Vui lòng nhập tên nhóm cộng đồng nhé.");
      return;
    }
    if (isOverNameLimit) {
      setErrorMessage(
        `Tên nhóm cộng đồng không được vượt quá ${MAX_GROUP_NAME_LENGTH} ký tự.`
      );
      return;
    }
    if (isOverDescLimit) {
      setErrorMessage(
        `Mô tả nhóm cộng đồng không được vượt quá ${MAX_GROUP_DESCRIPTION_LENGTH.toLocaleString("vi-VN")} ký tự.`
      );
      return;
    }

    setSubmitting(true);
    setErrorMessage(null);
    try {
      const created = await groupApi.createGroup({
        name: trimmedName,
        description: trimmedDesc.length > 0 ? trimmedDesc : null,
        avatarUrl,
        privacy,
      });
      onCreated?.(created);
      onClose();
      if (redirectToGroup) {
        router.push(`/groups/${encodeURIComponent(created.id)}`);
      }
    } catch (err) {
      setErrorMessage(
        getFriendlyErrorMessage(
          err,
          "Không thể tạo nhóm cộng đồng lúc này. Bạn thử lại nhé."
        )
      );
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <Modal
      open={open}
      onClose={() => {
        if (!submitting) onClose();
      }}
      title="Tạo nhóm cộng đồng mới"
      description="Xây dựng câu lạc bộ học tập, sở thích lành mạnh cùng bạn bè trên ViKids."
      maxWidthClassName="max-w-2xl"
      footer={
        <>
          <button
            type="button"
            onClick={onClose}
            disabled={submitting}
            className="inline-flex min-h-10 items-center justify-center rounded-xl border border-line-strong bg-surface px-4 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted disabled:opacity-50"
          >
            Hủy
          </button>
          <button
            type="submit"
            form={formId}
            disabled={
              submitting ||
              trimmedName.length === 0 ||
              isOverNameLimit ||
              isOverDescLimit
            }
            className="inline-flex min-h-10 items-center justify-center gap-1.5 rounded-xl bg-brand px-5 py-2 text-sm font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover disabled:opacity-60"
          >
            {submitting ? (
              <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
            ) : (
              <UsersRound className="h-4 w-4" aria-hidden="true" />
            )}
            <span>{submitting ? "Đang tạo nhóm..." : "Tạo nhóm"}</span>
          </button>
        </>
      }
    >
      <form id={formId} onSubmit={handleSubmit} noValidate className="space-y-5">
        {errorMessage && (
          <div
            role="alert"
            className="flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3.5 py-2.5 text-sm font-medium text-rose-900"
          >
            <AlertCircle
              className="mt-0.5 h-4 w-4 shrink-0 text-rose-700"
              aria-hidden="true"
            />
            <span>{errorMessage}</span>
          </div>
        )}

        {/* Tên nhóm cộng đồng */}
        <div>
          <div className="mb-1.5 flex items-center justify-between gap-2">
            <label htmlFor={nameInputId} className="text-sm font-bold text-ink">
              Tên nhóm cộng đồng <span className="text-danger">*</span>
            </label>
            <span
              className={`text-xs font-semibold tabular-nums ${
                isOverNameLimit ? "text-danger" : "text-ink-muted"
              }`}
            >
              {trimmedName.length}/{MAX_GROUP_NAME_LENGTH}
            </span>
          </div>
          <input
            id={nameInputId}
            type="text"
            value={name}
            onChange={(e) => {
              setName(e.target.value);
              setErrorMessage(null);
            }}
            maxLength={140}
            disabled={submitting}
            required
            aria-invalid={isOverNameLimit}
            placeholder="Ví dụ: CLB Vẽ Tranh Thiếu Nhi, Yêu Khoa Học..."
            className={[
              "min-h-11 w-full rounded-xl border bg-surface px-3.5 py-2 text-sm text-ink transition-colors focus:outline-none focus:ring-2",
              isOverNameLimit
                ? "border-rose-400 focus:border-rose-500 focus:ring-rose-500/20"
                : "border-line-strong focus:border-brand focus:ring-brand/20",
            ].join(" ")}
          />
        </div>

        {/* Mô tả nhóm cộng đồng */}
        <div>
          <div className="mb-1.5 flex items-center justify-between gap-2">
            <label htmlFor={descInputId} className="text-sm font-bold text-ink">
              Mô tả nhóm (tùy chọn)
            </label>
            <span
              className={`text-xs font-semibold tabular-nums ${
                isOverDescLimit ? "text-danger" : "text-ink-muted"
              }`}
            >
              {trimmedDesc.length.toLocaleString("vi-VN")}/
              {MAX_GROUP_DESCRIPTION_LENGTH.toLocaleString("vi-VN")}
            </span>
          </div>
          <textarea
            id={descInputId}
            rows={3}
            value={description}
            onChange={(e) => {
              setDescription(e.target.value);
              setErrorMessage(null);
            }}
            disabled={submitting}
            aria-invalid={isOverDescLimit}
            placeholder="Giới thiệu mục đích, hoạt động và nội quy thân thiện của nhóm..."
            className={[
              "w-full resize-y rounded-xl border bg-surface px-3.5 py-2.5 text-sm text-ink transition-colors focus:outline-none focus:ring-2",
              isOverDescLimit
                ? "border-rose-400 focus:border-rose-500 focus:ring-rose-500/20"
                : "border-line-strong focus:border-brand focus:ring-brand/20",
            ].join(" ")}
          />
        </div>

        {/* Chế độ riêng tư PUBLIC | PRIVATE */}
        <fieldset className="space-y-2.5">
          <legend className="text-sm font-bold text-ink">
            Chế độ riêng tư
          </legend>
          <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
            <button
              type="button"
              onClick={() => setPrivacy("PUBLIC")}
              disabled={submitting}
              aria-pressed={privacy === "PUBLIC"}
              className={[
                "flex items-start gap-3 rounded-xl border p-3.5 text-left transition-all",
                privacy === "PUBLIC"
                  ? "border-brand bg-brand-soft/60 ring-2 ring-brand/25"
                  : "border-line bg-surface hover:border-line-strong hover:bg-surface-muted/50",
              ].join(" ")}
            >
              <span className="mt-0.5 flex h-9 w-9 shrink-0 items-center justify-center rounded-xl bg-sky-100 text-sky-800">
                <Globe className="h-4 w-4" aria-hidden="true" />
              </span>
              <span className="min-w-0 flex-1">
                <span className="flex items-center justify-between gap-2 text-sm font-bold text-ink">
                  <span>Công khai</span>
                  {privacy === "PUBLIC" && (
                    <Check
                      className="h-4 w-4 shrink-0 text-brand"
                      aria-hidden="true"
                    />
                  )}
                </span>
                <span className="mt-1 block text-xs leading-relaxed text-ink-muted">
                  Mọi người có thể xem bài viết và tham gia nhóm ngay mà không
                  cần chờ duyệt.
                </span>
              </span>
            </button>

            <button
              type="button"
              onClick={() => setPrivacy("PRIVATE")}
              disabled={submitting}
              aria-pressed={privacy === "PRIVATE"}
              className={[
                "flex items-start gap-3 rounded-xl border p-3.5 text-left transition-all",
                privacy === "PRIVATE"
                  ? "border-indigo-500 bg-indigo-50/70 ring-2 ring-indigo-500/20"
                  : "border-line bg-surface hover:border-line-strong hover:bg-surface-muted/50",
              ].join(" ")}
            >
              <span className="mt-0.5 flex h-9 w-9 shrink-0 items-center justify-center rounded-xl bg-indigo-100 text-indigo-800">
                <Lock className="h-4 w-4" aria-hidden="true" />
              </span>
              <span className="min-w-0 flex-1">
                <span className="flex items-center justify-between gap-2 text-sm font-bold text-ink">
                  <span>Riêng tư</span>
                  {privacy === "PRIVATE" && (
                    <Check
                      className="h-4 w-4 shrink-0 text-indigo-700"
                      aria-hidden="true"
                    />
                  )}
                </span>
                <span className="mt-1 block text-xs leading-relaxed text-ink-muted">
                  Chủ nhóm duyệt từng thành viên. Bài viết và danh sách thành
                  viên chỉ mở cho thành viên trong nhóm.
                </span>
              </span>
            </button>
          </div>
        </fieldset>

        {/* Bộ chọn biểu tượng nhóm từ Preset whitelist an toàn (RULE-S05) */}
        <fieldset className="space-y-2.5">
          <legend className="text-sm font-bold text-ink">
            Biểu tượng nhóm (Preset an toàn)
          </legend>
          <div className="grid grid-cols-2 gap-2.5 sm:grid-cols-4">
            <button
              type="button"
              onClick={() => setAvatarUrl(null)}
              disabled={submitting}
              aria-pressed={avatarUrl === null}
              className={[
                "relative flex flex-col items-center gap-1.5 rounded-xl border p-2.5 text-center transition-all",
                avatarUrl === null
                  ? "border-brand bg-brand-soft/70 ring-2 ring-brand/30"
                  : "border-line bg-surface hover:border-line-strong hover:bg-surface-muted/50",
              ].join(" ")}
            >
              {avatarUrl === null && (
                <span
                  aria-hidden="true"
                  className="absolute right-1.5 top-1.5 flex h-5 w-5 items-center justify-center rounded-full bg-brand text-white"
                >
                  <Check className="h-3 w-3" />
                </span>
              )}
              <PresetAvatar
                presetUrl={null}
                displayName={name || "Nhóm cộng đồng"}
                size="md"
                shape="rounded"
                isGroupFallback
              />
              <span className="text-xs font-semibold text-ink">Mặc định</span>
            </button>

            {presets.groupAvatars.map((url) => {
              const selected = avatarUrl === url;
              return (
                <button
                  key={url}
                  type="button"
                  onClick={() => setAvatarUrl(url)}
                  disabled={submitting}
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
                    displayName={name || "Nhóm cộng đồng"}
                    size="md"
                    shape="rounded"
                    isGroupFallback
                  />
                  <span className="line-clamp-1 text-xs font-semibold text-ink">
                    {getPresetLabel(url)}
                  </span>
                </button>
              );
            })}
          </div>
        </fieldset>
      </form>
    </Modal>
  );
}

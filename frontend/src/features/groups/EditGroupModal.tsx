"use client";

import { useEffect, useId, useState, type FormEvent } from "react";
import {
  AlertCircle,
  AlertTriangle,
  Check,
  Globe,
  Loader2,
  Lock,
  Save,
} from "lucide-react";
import { Modal } from "@/components/ui/Modal";
import { getPresetLabel, PresetAvatar } from "@/components/ui/PresetVisual";
import { getFriendlyErrorMessage } from "@/lib/api-client";
import { groupApi, userApi } from "@/lib/endpoints";
import { FALLBACK_PRESETS } from "@/lib/presets";
import type { PresetsResponse } from "@/lib/types/auth";
import type {
  GroupPrivacy,
  GroupResponse,
  UpdateGroupRequest,
} from "@/lib/types/group";
import {
  MAX_GROUP_DESCRIPTION_LENGTH,
  MAX_GROUP_NAME_LENGTH,
} from "./CreateGroupModal";

export interface EditGroupModalProps {
  open: boolean;
  group: GroupResponse;
  onClose: () => void;
  onUpdated: (updated: GroupResponse) => void;
}

/**
 * Hộp thoại chỉnh sửa thông tin Nhóm cộng đồng cho Chủ nhóm (PATCH /api/v1/groups/{groupId}).
 * Áp dụng partial update: chỉ gửi các trường thực sự thay đổi; gửi description/avatarUrl = null để xóa.
 */
export function EditGroupModal({
  open,
  group,
  onClose,
  onUpdated,
}: EditGroupModalProps) {
  const formId = useId();
  const nameInputId = useId();
  const descInputId = useId();

  const [presets, setPresets] = useState<PresetsResponse>(FALLBACK_PRESETS);
  const [name, setName] = useState(group.name);
  const [description, setDescription] = useState(group.description ?? "");
  const [privacy, setPrivacy] = useState<GroupPrivacy>(group.privacy);
  const [avatarUrl, setAvatarUrl] = useState<string | null>(group.avatarUrl);

  const [submitting, setSubmitting] = useState(false);
  const [errorMessage, setErrorMessage] = useState<string | null>(null);

  useEffect(() => {
    if (!open) return;
    setName(group.name);
    setDescription(group.description ?? "");
    setPrivacy(group.privacy);
    setAvatarUrl(group.avatarUrl ?? null);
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
  }, [open, group.id, group.name, group.description, group.privacy, group.avatarUrl]);

  const trimmedName = name.trim();
  const trimmedDesc = description.trim();
  const normalizedDesc = trimmedDesc.length > 0 ? trimmedDesc : null;
  const initialDesc = group.description?.trim() ? group.description.trim() : null;
  const initialAvatar = group.avatarUrl ?? null;

  const isOverNameLimit = trimmedName.length > MAX_GROUP_NAME_LENGTH;
  const isOverDescLimit = trimmedDesc.length > MAX_GROUP_DESCRIPTION_LENGTH;

  const nameChanged = trimmedName !== group.name;
  const descChanged = normalizedDesc !== initialDesc;
  const avatarChanged = avatarUrl !== initialAvatar;
  const privacyChanged = privacy !== group.privacy;
  const hasChanges =
    nameChanged || descChanged || avatarChanged || privacyChanged;

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (submitting) return;

    if (!trimmedName) {
      setErrorMessage("Tên nhóm cộng đồng không được để trống.");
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

    if (!hasChanges) {
      onClose();
      return;
    }

    // Chỉ gửi đúng các trường đã thay đổi theo chuẩn partial update của PATCH /api/v1/groups/{groupId}
    const payload: UpdateGroupRequest = {};
    if (nameChanged) {
      payload.name = trimmedName;
    }
    if (descChanged) {
      payload.description = normalizedDesc;
    }
    if (avatarChanged) {
      payload.avatarUrl = avatarUrl;
    }
    if (privacyChanged) {
      payload.privacy = privacy;
    }

    setSubmitting(true);
    setErrorMessage(null);
    try {
      const updated = await groupApi.updateGroup(group.id, payload);
      onUpdated(updated);
      onClose();
    } catch (err) {
      setErrorMessage(
        getFriendlyErrorMessage(
          err,
          "Không thể cập nhật thông tin nhóm lúc này. Bạn thử lại nhé."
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
      title="Chỉnh sửa thông tin nhóm"
      description="Cập nhật tên, mô tả, biểu tượng preset hoặc chế độ riêng tư của nhóm cộng đồng."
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
              !hasChanges ||
              trimmedName.length === 0 ||
              isOverNameLimit ||
              isOverDescLimit
            }
            className="inline-flex min-h-10 items-center justify-center gap-1.5 rounded-xl bg-brand px-5 py-2 text-sm font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover disabled:opacity-60"
          >
            {submitting ? (
              <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
            ) : (
              <Save className="h-4 w-4" aria-hidden="true" />
            )}
            <span>{submitting ? "Đang lưu..." : "Lưu thay đổi"}</span>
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

        {/* Tên nhóm */}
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
            className={[
              "min-h-11 w-full rounded-xl border bg-surface px-3.5 py-2 text-sm text-ink transition-colors focus:outline-none focus:ring-2",
              isOverNameLimit
                ? "border-rose-400 focus:border-rose-500 focus:ring-rose-500/20"
                : "border-line-strong focus:border-brand focus:ring-brand/20",
            ].join(" ")}
          />
        </div>

        {/* Mô tả nhóm (để trống để xóa mô tả -> gửi null) */}
        <div>
          <div className="mb-1.5 flex items-center justify-between gap-2">
            <label htmlFor={descInputId} className="text-sm font-bold text-ink">
              Mô tả nhóm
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
            placeholder="Để trống nếu bạn muốn xóa mô tả hiện tại của nhóm..."
            className={[
              "w-full resize-y rounded-xl border bg-surface px-3.5 py-2.5 text-sm text-ink transition-colors focus:outline-none focus:ring-2",
              isOverDescLimit
                ? "border-rose-400 focus:border-rose-500 focus:ring-rose-500/20"
                : "border-line-strong focus:border-brand focus:ring-brand/20",
            ].join(" ")}
          />
        </div>

        {/* Chế độ riêng tư + cảnh báo khi đổi PUBLIC <-> PRIVATE */}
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
                  Mọi người có thể xem bảng tin và tham gia ngay.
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
                  Chủ nhóm duyệt thành viên mới và ẩn bài viết với người ngoài.
                </span>
              </span>
            </button>
          </div>

          {privacyChanged && (
            <div
              role="status"
              className="flex items-start gap-2.5 rounded-xl border border-amber-200 bg-amber-50 px-3.5 py-2.5 text-xs leading-relaxed font-medium text-amber-950"
            >
              <AlertTriangle
                className="mt-0.5 h-4 w-4 shrink-0 text-amber-700"
                aria-hidden="true"
              />
              <span>
                {group.privacy === "PRIVATE" && privacy === "PUBLIC"
                  ? "Lưu ý: Khi chuyển từ Riêng tư sang Công khai, toàn bộ đơn xin tham gia đang chờ duyệt sẽ tự động được chấp nhận và bài viết trong nhóm sẽ hiển thị công khai."
                  : "Lưu ý: Khi chuyển từ Công khai sang Riêng tư, người ngoài nhóm sẽ không còn xem được bài viết hay danh sách thành viên, và bài viết trong nhóm không thể chia sẻ ra ngoài."}
              </span>
            </div>
          )}
        </fieldset>

        {/* Bộ chọn ảnh đại diện nhóm preset an toàn (hoặc gỡ về Mặc định = null) */}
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
                displayName={name || group.name}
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
                    displayName={name || group.name}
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

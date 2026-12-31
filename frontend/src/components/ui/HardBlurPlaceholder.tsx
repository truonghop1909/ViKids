"use client";

import type { ReactNode } from "react";
import Link from "next/link";
import { EyeOff, Scale, ShieldAlert } from "lucide-react";

export type HardBlurStatus = "HELD_FOR_REVIEW" | "HIDDEN";
export type HardBlurContext = "POST" | "DIRECT_MESSAGE";

export interface HardBlurPlaceholderProps {
  /** Trạng thái bảo vệ cứng từ Policy Engine / Moderator (RULE-A05, RULE-S07). */
  status: HardBlurStatus;
  /** Ngữ cảnh hiển thị: Bài viết (Feed/Nhóm/Chi tiết) hoặc Tin nhắn (DIRECT/GROUP). */
  context: HardBlurContext;
  /** Có ảnh đính kèm hay không (mặc định true cho luồng bảo vệ ảnh HIGH/CRITICAL). */
  hasMedia?: boolean;
  /** Số lượng ảnh đang được bảo vệ (sẵn sàng mở rộng đa ảnh ở P6-05). */
  mediaCount?: number;
  /** Cho phép hiển thị nút/lối vào Gửi kháng nghị cho tác giả/người gửi. */
  canAppeal?: boolean;
  /** Nội dung có thuộc về chính người dùng hiện tại không. */
  isOwner?: boolean;
  /** Callback mở AppealModal trực tiếp khi nối ở Chặng 5/6; mặc định dẫn sang /me/moderation. */
  onAppealClick?: () => void;
  /** Cụm nút hành động bổ sung cho người nhận (VD: Báo cáo / Chặn trong khung chat). */
  recipientActions?: ReactNode;
  /** Chế độ thu gọn phù hợp với bong bóng tin nhắn chat. */
  compact?: boolean;
  className?: string;
}

/**
 * Khung bảo vệ mờ cứng dùng chung cho Bài viết (PostCard) & Tin nhắn (ChatWindow) — sẵn sàng mở rộng ở P6-05.
 *
 * Bất biến an toàn (RULE-A05, RULE-S02, RULE-S07):
 * - Tuyệt đối KHÔNG render thẻ <img> trỏ tới /api/v1/media/{id}.
 * - Khi HELD_FOR_REVIEW: tuyệt đối KHÔNG có nút "Nhấn để xem" dưới bất kỳ hình thức nào.
 * - Khi HIDDEN: hiển thị thông điệp rõ ràng kèm nút/lối vào Gửi kháng nghị cho tác giả/người gửi,
 *   đồng thời giữ nguyên cụm hành động cho người nhận (Báo cáo / Chặn) nếu được truyền vào.
 */
export function HardBlurPlaceholder({
  status,
  context,
  hasMedia = true,
  mediaCount = 1,
  canAppeal = false,
  isOwner = false,
  onAppealClick,
  recipientActions,
  compact = false,
  className = "",
}: HardBlurPlaceholderProps) {
  if (status === "HELD_FOR_REVIEW") {
    const headline = hasMedia
      ? "Ảnh đang được kiểm duyệt viên ưu tiên kiểm tra"
      : context === "DIRECT_MESSAGE"
        ? "Tin nhắn đang được kiểm duyệt viên ưu tiên kiểm tra"
        : "Bài viết đang được kiểm duyệt viên ưu tiên kiểm tra";

    const description = hasMedia
      ? mediaCount > 1
        ? `${mediaCount} ảnh đính kèm đã được khóa tạm bằng khung mờ cứng cho đến khi kiểm duyệt viên người Việt 24/7 xác nhận an toàn.`
        : "Hình ảnh đã được khóa tạm bằng khung mờ cứng cho đến khi kiểm duyệt viên người Việt 24/7 xác nhận an toàn."
      : "Để bảo vệ an toàn cho cộng đồng học sinh ViKids, nội dung này được tạm giữ chờ kiểm duyệt viên người Việt thẩm định.";

    return (
      <div
        role="status"
        aria-live="polite"
        data-hard-blur-status="HELD_FOR_REVIEW"
        className={[
          "relative overflow-hidden rounded-2xl border border-orange-200/90 bg-gradient-to-br from-orange-50/95 via-amber-50/85 to-orange-100/80 text-left text-orange-950 shadow-xs",
          compact ? "px-3.5 py-3" : "p-4 sm:p-5",
          className,
        ]
          .filter(Boolean)
          .join(" ")}
      >
        {/* Lớp nền mờ cứng thuần CSS — tuyệt đối không chứa thẻ <img> hay nút mở ảnh */}
        <div
          aria-hidden="true"
          className="pointer-events-none absolute inset-0 bg-[radial-gradient(circle_at_20%_20%,rgba(251,146,60,0.16),transparent_55%),radial-gradient(circle_at_80%_80%,rgba(245,158,11,0.14),transparent_50%)] backdrop-blur-md"
        />

        <div className="relative flex items-start gap-3">
          <span
            className={[
              "flex shrink-0 items-center justify-center rounded-xl bg-orange-100 text-orange-700 ring-1 ring-inset ring-orange-200/80",
              compact ? "h-8 w-8" : "h-10 w-10",
            ].join(" ")}
          >
            <ShieldAlert
              className={compact ? "h-4 w-4" : "h-5 w-5"}
              aria-hidden="true"
            />
          </span>

          <div className="min-w-0 flex-1 space-y-1">
            <p
              className={
                compact
                  ? "text-xs font-bold leading-snug sm:text-sm"
                  : "text-sm font-bold leading-snug"
              }
            >
              {headline}
            </p>
            <p
              className={
                compact
                  ? "text-[11px] leading-relaxed text-orange-900/90"
                  : "text-xs leading-relaxed text-orange-900/90"
              }
            >
              {description}
            </p>

            {(isOwner || recipientActions) && (
              <div className="flex flex-wrap items-center gap-2 pt-1.5">
                {isOwner && (
                  <Link
                    href="/me/moderation"
                    className="inline-flex min-h-7 items-center gap-1.5 rounded-lg border border-orange-300 bg-white/95 px-2.5 py-1 text-[11px] font-bold text-orange-900 transition-colors hover:bg-orange-100"
                  >
                    Theo dõi tại Kiểm duyệt của tôi
                  </Link>
                )}
                {recipientActions}
              </div>
            )}
          </div>
        </div>
      </div>
    );
  }

  // status === "HIDDEN"
  const hiddenHeadline = hasMedia
    ? "Ảnh đã bị ẩn do vi phạm tiêu chuẩn an toàn"
    : context === "DIRECT_MESSAGE"
      ? "Tin nhắn đã bị ẩn do vi phạm tiêu chuẩn an toàn"
      : "Nội dung đã bị ẩn do vi phạm tiêu chuẩn an toàn";

  const hiddenDescription =
    isOwner || canAppeal
      ? "Nếu bạn cho rằng đây là nhầm lẫn, bạn có thể gửi kháng nghị để kiểm duyệt viên người Việt 24/7 xem xét lại."
      : "Nội dung này không còn hiển thị để đảm bảo môi trường an toàn trên ViKids.";

  return (
    <div
      role="status"
      aria-live="polite"
      data-hard-blur-status="HIDDEN"
      className={[
        "relative overflow-hidden rounded-2xl border border-rose-200/90 bg-gradient-to-br from-rose-50/95 via-rose-50/85 to-rose-100/70 text-left text-rose-950 shadow-xs",
        compact ? "px-3.5 py-3" : "p-4 sm:p-5",
        className,
      ]
        .filter(Boolean)
        .join(" ")}
    >
      <div className="relative flex items-start gap-3">
        <span
          className={[
            "flex shrink-0 items-center justify-center rounded-xl bg-rose-100 text-rose-700 ring-1 ring-inset ring-rose-200/80",
            compact ? "h-8 w-8" : "h-10 w-10",
          ].join(" ")}
        >
          <EyeOff
            className={compact ? "h-4 w-4" : "h-5 w-5"}
            aria-hidden="true"
          />
        </span>

        <div className="min-w-0 flex-1 space-y-1">
          <p
            className={
              compact
                ? "text-xs font-bold leading-snug sm:text-sm"
                : "text-sm font-bold leading-snug"
            }
          >
            {hiddenHeadline}
          </p>
          <p
            className={
              compact
                ? "text-[11px] leading-relaxed text-rose-900/90"
                : "text-xs leading-relaxed text-rose-900/90"
            }
          >
            {hiddenDescription}
          </p>

          {(canAppeal || recipientActions) && (
            <div className="flex flex-wrap items-center gap-2 pt-1.5">
              {canAppeal &&
                (onAppealClick ? (
                  <button
                    type="button"
                    onClick={onAppealClick}
                    className="inline-flex min-h-7 items-center gap-1.5 rounded-lg border border-rose-300 bg-white px-2.5 py-1 text-[11px] font-bold text-rose-900 transition-colors hover:bg-rose-100"
                  >
                    <Scale className="h-3.5 w-3.5" aria-hidden="true" />
                    <span>Gửi kháng nghị</span>
                  </button>
                ) : (
                  <Link
                    href="/me/moderation"
                    className="inline-flex min-h-7 items-center gap-1.5 rounded-lg border border-rose-300 bg-white px-2.5 py-1 text-[11px] font-bold text-rose-900 transition-colors hover:bg-rose-100"
                  >
                    <Scale className="h-3.5 w-3.5" aria-hidden="true" />
                    <span>Gửi kháng nghị</span>
                  </Link>
                ))}
              {recipientActions}
            </div>
          )}
        </div>
      </div>
    </div>
  );
}

@'
## Mục tiêu & Mã Task
- Mã task trong `docs/07-implementation-tasks.md`: `...`
- Mô tả ngắn gọn vấn đề/tính năng:

## Các thay đổi chính
- [ ] Database (Flyway migration mới, không sửa V1)
- [ ] Backend (`backend/`)
- [ ] AI Service (`ai-service/`)
- [ ] Frontend (`frontend/`)
- [ ] Tài liệu (`docs/`)

## Kết quả kiểm thử (DoD)
- [ ] Backend: `.\mvnw.cmd test` xanh (hoặc N/A)
- [ ] AI Service: `pytest` xanh (hoặc N/A)
- [ ] Frontend: `npm run build` xanh (hoặc N/A)

## Checklist an toàn ShieldVI
- [ ] Không commit `.env`, token, mật khẩu hoặc file model/dữ liệu nặng
- [ ] Đã cập nhật `[x]` vào `docs/07-implementation-tasks.md` và ghi log vào `docs/08-progress-log.md` (nếu xong task)
'@ | Set-Content -Path ".github/pull_request_template.md" -Encoding UTF8
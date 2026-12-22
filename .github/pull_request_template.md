## Mục tiêu & Mã Task
- Mã task trong `docs/07-implementation-tasks.md`: `...`
- Mô tả ngắn gọn vấn đề/tính năng:

## Các thay đổi chính
- [ ] Database (Flyway migration mới, không sửa các migration Flyway đã merge (`V1__init_schema.sql`, `V2__...`))
- [ ] Backend (`backend/`)
- [ ] AI Service (`ai-service/`)
- [ ] Web Frontend (`frontend/`)
- [ ] Mobile Android (`mobile/`)
- [ ] Tài liệu (`docs/`)

## Kết quả kiểm thử (DoD)
- [ ] Backend: `.\mvnw.cmd test` xanh (hoặc N/A)
- [ ] AI Service: `pytest` xanh (hoặc N/A)
- [ ] Web Frontend: `npm run build` xanh (hoặc N/A)
- [ ] Mobile Android: `npx tsc --noEmit` *(và `npx expo export --platform android` khi đóng gói)* xanh (hoặc N/A)

## Checklist an toàn ViKids
- [ ] Không commit `.env`, token, mật khẩu, ảnh nhạy cảm/bạo lực thật hoặc file model/dữ liệu nặng
- [ ] Đã cập nhật `[x]` vào `docs/07-implementation-tasks.md` và ghi log vào `docs/08-progress-log.md` (nếu xong task)


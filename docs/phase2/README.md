# TÀI LIỆU PHASE 2 - TỐI ƯU HIỆU NĂNG VÀ BẢO MẬT

Thư mục này lưu toàn bộ tài liệu phân tích hiện trạng Phase 1, phân công nhiệm vụ và kết quả đo đối chứng hiệu năng, bảo mật của dự án `cinema-backend` trong Phase 2.

## Cấu trúc thư mục

- [analysis/architecture-evolution.md](analysis/architecture-evolution.md): Sơ đồ kiến trúc trước (Phase 1) và sau khi hoàn thành (Phase 2) cùng bảng so sánh thay đổi theo từng tầng.
- [analysis/phase1-weaknesses-and-proposals.md](analysis/phase1-weaknesses-and-proposals.md): Tổng hợp các điểm nghẽn truy vấn, khóa đồng thời, lỗ hổng bảo mật, thiếu sót nghiệp vụ/kiểm thử từ Phase 1 và đề xuất hướng xử lý cho Phase 2.
- [task.md](task.md): Phân chia 30 đầu việc chi tiết cho 3 thành viên (`B1.1` - `T1.1`, `R1.1` - `T2.1`, `S1.1` - `T3.1`) cùng nguyên tắc phối hợp nhánh.
- [result.md](result.md): Bảng tổng hợp toàn bộ kết quả đo đối chứng Before (`21eec61ddf`) vs After (`5650dd8193` / `f631f00e5a`) trên 6 kịch bản `K1` - `K6`, tài nguyên 4-vCPU và các phụ lục khảo sát đỉnh trần, A/B tuning.
- `performance/`: Kết quả đo chi tiết và gói dữ liệu bằng chứng theo từng thành viên:
  - [performance/TV1-Booking/result.md](performance/TV1-Booking/result.md)
  - [performance/TV2-SQL & CACHING/result.md](performance/TV2-SQL%20%26%20CACHING/result.md)
  - [performance/TV3-Security/result.md](performance/TV3-Security/result.md) (kèm các gói dữ liệu đo `measure-B1-khanh.zip` đến `measure-final.zip`)

## Kết quả chính đạt được

- **Đặt vé song song (`K2`):** Thông lượng tăng từ `3,88` lên `50,02 đơn/s` (đỉnh vật lý `140,90 đơn/s`), độ trễ `p95` giảm từ `52.687 ms` xuống `18,87 ms`.
- **Đọc danh mục & sơ đồ ghế (`K1`):** Thông lượng tăng từ `835,77` lên `1.119,23 req/s` (đỉnh ép bậc đạt `1.698,10 req/s` giữ chuẩn SLA), số dòng PostgreSQL đọc giảm từ `751,96` xuống `0,03 rows/req`, DB CPU giảm từ `19,70%` xuống `0,02%`.
- **Lịch sử đặt vé & phòng chiếu Admin (`K4`):** Độ trễ lịch sử 2.000 đơn giảm từ `53.564 ms` xuống `3,95 ms`; độ trễ 30 phòng chiếu Admin giảm từ `2.514 ms` xuống `1,84 ms`.
- **Tính đúng đắn & bảo mật (`K3`, `K5`):** 100% phản hồi chuẩn `409 SEAT_ALREADY_BOOKED`, 0 Deadlock, 100% Soft Delete + chặn hủy dưới 30 phút + `Idempotency-Key`; chặn `99,40%` tấn công BCrypt DoS bằng HTTP `429` (độ trễ khách thật giảm từ `11.422 ms` xuống `10,88 ms`), 100% thu hồi JWT khi logout và chuẩn mật khẩu NIST 128 ký tự.
- **Tải hỗn hợp giờ cao điểm (`K6`):** Tổng thông lượng tăng từ `27,93` lên `238,93 req/s` (8,55 lần), tốc độ chốt đơn tăng từ `4,17` lên `35,80 đơn/s` (`40,43 đơn/s` trên mốc `f631f00e5a`).

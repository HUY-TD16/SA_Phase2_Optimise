# KẾT QUẢ ĐO HIỆU NĂNG PHASE 2 - THÀNH VIÊN 1 (BOOKING & LOCK)

## Thông tin chung

- **Phạm vi:** Booking Write Path, Concurrency Engine và Database Correctness (`B1.1` đến `B6.1`, `T1.1`).
- **Mốc Before (Baseline Phase 1):** Commit `21eec61ddf`.
- **Mốc After (Final Phase 2):** Commit `f631f00e5a` (`main`, Lần đo 5 hợp nhất TV1 + TV2 + TV3).
- **Nguồn số liệu:** Thẻ `TV1 - Số liệu đo` và báo cáo tổng hợp đối chứng (31/31 chỉ số đã đo, 31/31 cải thiện hoặc giữ chuẩn 100%, 21/31 đạt mục tiêu).

---

## Kết quả đối chứng theo từng task

### 1. Khóa đồng thời và Transaction (`B1.1`, `B1.2`)

| Mã | Chỉ số đo lường | Baseline (`21eec61ddf`) | Final (`f631f00e5a`) | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| B1.1 | Đơn đặt vé song song thành công (K2 50 POST/s) | 3,88 đơn/s | 50,02 đơn/s | Tăng 12,89 lần (+1.189,2%) | >= 45,00 đơn/s | Đạt |
| B1.1 | Độ trễ đặt vé song song Booking p95 (K2) | 52.687,00 ms | 18,87 ms | Giảm 99,96% (nhanh hơn 2.792 lần) | <= 50,00 ms | Đạt |
| B1.1 | Đỉnh vật lý đơn đặt vé song song (K2 Peak 201/s) | 8,42 đơn/s | 140,90 đơn/s | Tăng 16,73 lần (+1.573,4%) | >= 150,00 đơn/s | Cải thiện mạnh |
| B1.1 | Đỉnh giữ chuẩn SLA đơn đặt vé (K2 Max SLA 201/s) | 0,00 đơn/s | 89,10 đơn/s | Tăng 89,10 đơn/s | >= 100,00 đơn/s | Cải thiện mạnh |
| B1.2 | Mức chiếm dụng CPU PostgreSQL khi đặt vé (K2) | 9,53% | 5,73% | Giảm 39,9% | <= 15,00% | Đạt |
| B1.2 | Mức chiếm dụng CPU tầng API khi đặt vé (K2) | 25,45% | 9,25% | Giảm 63,7% | <= 35,00% | Đạt |
| B1.2 | Số vụ Deadlock PostgreSQL khi đặt chéo đa ghế (K3) | 0 vụ | 0 vụ | Giữ nguyên | = 0 vụ | Đạt |

### 2. Triệt tiêu N+1 và Tinh gọn Snapshot (`B2.1`, `B2.2`)

| Mã | Chỉ số đo lường | Baseline (`21eec61ddf`) | Final (`f631f00e5a`) | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| B2.1 | Số câu SQL kiểm tra ghế trống khi đặt 1 đơn 8 ghế | 8 queries | 1 query | Giảm 87,5% (giảm 8 lần) | <= 1 query | Đạt |
| B2.1 | Hiệu suất phần cứng xử lý đặt vé (K2 req/CPU-s) | 2,77 req/CPU-s | 78,01 req/CPU-s | Tăng 28,16 lần (+2.716,2%) | >= 80,00 req/CPU-s | Cải thiện mạnh |
| B2.2 | Số dòng PostgreSQL đọc trên mỗi đơn (K2 DB Rows/req) | 11.592,04 rows/req | 3.421,35 rows/req | Giảm 70,5% (giảm 3,39 lần) | <= 25,00 rows/req | Cải thiện mạnh |

### 3. Xung đột ghế, Soft Delete và Idempotency (`B3.1`, `B3.2`, `B4.1`, `B4.2`, `B5.1`)

| Mã | Chỉ số đo lường | Baseline (`21eec61ddf`) | Final (`f631f00e5a`) | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| B3.1 | Số phản hồi xung đột đúng chuẩn `409 SEAT_ALREADY_BOOKED` | 0 | 1.950 | Tăng 1.950 | >= 975 | Đạt |
| B3.1 | Số phản hồi rơi vào mã lỗi cũ (HTTP 400 text / 500) | 975 lỗi | 0 lỗi | Giảm 100,0% | = 0 | Đạt |
| B3.2 | Tỷ lệ rollback nguyên tử 15 cặp đặt chéo 4 ghế giao nhau | 100,0% | 100,0% | Giữ nguyên | = 100,0% | Đạt |
| B3.2 | Độ trễ xử lý va chạm tranh ghế (K3 Booking p95) | 174,90 ms | 47,43 ms | Giảm 72,9% (nhanh hơn 3,69 lần) | <= 100,00 ms | Đạt |
| B4.1 | Bảo toàn lịch sử đơn hủy trong DB (1 = Soft Delete, 0 = Xóa cứng) | 0 | 1 | Đạt Soft Delete | = 1 | Đạt |
| B4.1 | Tỷ lệ khách khác đặt lại ghế thành công sau khi hủy | 100,0% | 100,0% | Giữ nguyên | = 100,0% | Đạt |
| B4.2 | Tỷ lệ chặn hủy vé sát giờ chiếu dưới 30 phút (HTTP 422) | 0,0% | 100,0% | Tăng 100,0% | = 100,0% | Đạt |
| B4.2 | Tỷ lệ an toàn khi 2 request cùng gọi hủy 1 vé đồng thời | 0,0% | 100,0% | Tăng 100,0% | = 100,0% | Đạt |
| B5.1 | Tỷ lệ chỉ tạo đúng 1 đơn khi gửi 13 request trùng `Idempotency-Key` | 0,0% | 100,0% | Tăng 100,0% | = 100,0% | Đạt |

### 4. Lịch sử đặt vé và API Admin (`B6.1`)

| Mã | Chỉ số đo lường | Baseline (`21eec61ddf`) | Final (`f631f00e5a`) | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| B6.1 | Thông lượng kịch bản lịch sử và phòng chiếu (K4 RPS) | 10,37 req/s | 80,02 req/s | Tăng 7,72 lần (+671,6%) | >= 80,00 req/s | Đạt |
| B6.1 | Độ trễ xem lịch sử user có 100 đơn (`tier100 p95`) | 6.074,24 ms | 3,98 ms | Giảm 99,93% (nhanh hơn 1.526 lần) | <= 15,00 ms | Đạt |
| B6.1 | Độ trễ xem lịch sử user có 2.000 đơn (`tier2000 p95`) | 53.564,12 ms | 3,95 ms | Giảm 99,99% (nhanh hơn 13.561 lần) | <= 15,00 ms | Đạt |
| B6.1 | Dung lượng JSON trả về khi xem lịch sử 2.000 đơn | 190.001 Bytes | 7.209 Bytes | Giảm 96,2% (nhỏ hơn 26,36 lần) | <= 5.000 Bytes | Cải thiện mạnh |
| B6.1 | Số dòng PostgreSQL đọc trên mỗi request lịch sử (K4) | 14.899,59 rows/req | 17,77 rows/req | Giảm 99,88% (giảm 838 lần) | <= 25,00 rows/req | Đạt |
| B6.1 | Đỉnh vật lý lịch sử và phòng chiếu (K4 Peak RPS) | 27,58 req/s | 874,70 req/s | Tăng 31,72 lần (+3.071,5%) | >= 150,00 req/s | Đạt |

### 5. Tải hỗn hợp giờ cao điểm (`T1.1`)

| Mã | Chỉ số đo lường | Baseline (`21eec61ddf`) | Final (`f631f00e5a`) | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| T1.1 | Tốc độ chốt đơn thành công giờ cao điểm (K6 201/s) | 4,62 đơn/s | 40,43 đơn/s | Tăng 8,75 lần (+775,1%) | >= 35,00 đơn/s | Đạt |
| T1.1 | Tổng thông lượng hệ thống giờ cao điểm (K6 RPS) | 31,25 req/s | 269,63 req/s | Tăng 8,63 lần (+762,8%) | >= 350,00 req/s | Cải thiện mạnh |
| T1.1 | Độ trễ đặt vé trong tải hỗn hợp (K6 Book p95) | 14.216,52 ms | 399,22 ms | Giảm 97,2% (nhanh hơn 35,61 lần) | <= 50,00 ms | Cải thiện mạnh |
| T1.1 | Đỉnh vật lý đơn đặt vé giờ cao điểm (K6 Peak 201/s) | 6,60 đơn/s | 34,00 đơn/s | Tăng 5,15 lần (+415,2%) | >= 50,00 đơn/s | Cải thiện mạnh |
| T1.1 | Đỉnh vật lý tổng thông lượng hỗn hợp (K6 Peak RPS) | 49,58 req/s | 229,00 req/s | Tăng 4,62 lần (+361,9%) | >= 350,00 req/s | Cải thiện mạnh |
| T1.1 | Đỉnh giữ chuẩn SLA tổng thông lượng hỗn hợp (K6 Max SLA) | 0,00 req/s | 0,00 req/s | Giữ nguyên | >= 250,00 req/s | Chưa đạt |

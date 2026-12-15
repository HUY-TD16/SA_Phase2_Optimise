# TỔNG HỢP KẾT QUẢ ĐO HIỆU NĂNG VÀ BẢO MẬT PHASE 2

## Thông tin chung

- **Dự án:** Cinema Backend (`cinema-backend`)
- **Môi trường đo chuẩn:** Kaggle CPU 4-vCPU, PostgreSQL 16.16, bộ đo k6 Open Model (`load_test_v2`, 6 kịch bản `K1` đến `K6` và khảo sát đỉnh trần Step-Plateau).
- **Mốc Before (Baseline Phase 1):** Commit `21eec61ddf`.
- **Mốc After (Final Phase 2):** Bản hợp nhất toàn nhóm trên `main` (`5650dd8193` trong `measure-final.zip` và `f631f00e5a` trên thẻ `TV1 - Số liệu đo`).
- **Tài liệu chi tiết từng thành viên:**
  - Thành viên 1 (Booking & Lock): [TV1-Booking/result.md](performance/TV1-Booking/result.md)
  - Thành viên 2 (Read Path & Caching): [TV2-SQL & CACHING/result.md](performance/TV2-SQL%20%26%20CACHING/result.md)
  - Thành viên 3 (Security, Runtime & QA): [TV3-Security/result.md](performance/TV3-Security/result.md)

---

## 1. Tổng quan toàn hệ thống theo 6 kịch bản (`K1` - `K6`)

Số liệu đối chứng tổng thể từ gói đo hợp nhất `measure-final.zip` (`21eec61ddf` so với `5650dd8193`):

| Kịch bản | Chỉ số | Before (`21eec61ddf`) | After (`5650dd8193`) | Mức thay đổi |
|---|---|---:|---:|---|
| K1 (Read) | Thông lượng trung bình (RPS) | 835,77 req/s | 1.119,23 req/s | Tăng 33,9% |
| K1 (Read) | Đỉnh trần tải chuẩn (Peak / SLA RPS) | 947,23 req/s | 1.497,31 / 1.497,31 req/s | Tăng 1,58 lần (+58,1%) |
| K1 (Read) | Đỉnh trần ép bậc (Step-Plateau Peak / SLA) | 947,23 req/s | 1.698,10 / 1.698,10 req/s | Tăng 1,79 lần (+79,3%) |
| K1 (Read) | Độ trễ đọc Read p95 | 144,96 ms | 64,48 ms | Giảm 55,5% |
| K2 (Parallel) | Thông lượng / Đơn thành công (201/s) | 4,35 đơn/s | 50,02 đơn/s | Tăng 11,50 lần (+1.049,8%) |
| K2 (Parallel) | Đỉnh trần ép bậc (Peak / SLA) | 4,35 đơn/s | 140,20 / 88,10 đơn/s | Tăng 32,23 lần |
| K2 (Parallel) | Độ trễ đặt vé Booking p95 | 50.074,76 ms | 19,94 ms | Giảm 99,96% |
| K3 (Contention) | Thông lượng tổng (RPS) | 306,56 req/s | 492,98 req/s | Tăng 1,61 lần (+60,8%) |
| K3 (Contention) | Đơn thành công (201/s) | 7,66 đơn/s | 12,32 đơn/s | Tăng 1,61 lần (+60,8%) |
| K3 (Contention) | Độ trễ va chạm tranh ghế Booking p95 | 190,17 ms | 47,43 ms | Giảm 75,1% |
| K4 (History & Admin) | Thông lượng tổng (RPS) | 11,00 req/s | 80,02 req/s | Tăng 7,27 lần (+627,4%) |
| K4 (History & Admin) | Độ trễ đọc tổng hợp Read p95 | 46.996,83 ms | 3,87 ms | Giảm 99,99% |
| K4 (History & Admin) | Độ trễ 30 phòng chiếu Admin (p95) | 2.514,07 ms | 1,84 ms | Giảm 99,9% |
| K5 (Security & Idemp.) | Thông lượng tổng (RPS) | 17,17 req/s | 40,00 req/s | Tăng 2,33 lần (+133,0%) |
| K5 (Security & Idemp.) | Đơn thành công (201/s) | 3,43 đơn/s | 8,00 đơn/s | Tăng 2,33 lần (+133,0%) |
| K5 (Security & Idemp.) | Độ trễ đọc Read p95 | 11.085,32 ms | 1,89 ms | Giảm 99,98% |
| K5 (Security & Idemp.) | Độ trễ đặt vé Booking p95 | 14.270,98 ms | 11,76 ms | Giảm 99,9% |
| K6 (Mixed 350 req/s) | Tổng thông lượng hỗn hợp (RPS) | 27,93 req/s | 238,93 req/s | Tăng 8,55 lần (+755,4%) |
| K6 (Mixed 350 req/s) | Tốc độ đặt vé thành công (201/s) | 4,17 đơn/s | 35,80 đơn/s | Tăng 8,59 lần (+759,1%) |
| K6 (Mixed 350 req/s) | Độ trễ đọc hỗn hợp Read p95 | 17.692,83 ms | 1.279,51 ms | Giảm 92,8% |
| K6 (Mixed 350 req/s) | Độ trễ đặt vé hỗn hợp Booking p95 | 14.552,09 ms | 437,22 ms | Giảm 97,0% |

---

## 2. Tài nguyên PostgreSQL, CPU và Hiệu suất phần cứng (4-vCPU)

| Kịch bản | DB Rows Fetched / req (Before -> After) | DB CPU % (Before -> After) | API CPU % (Before -> After) | Hiệu suất req/CPU-s (Before -> After) |
|---|---|---|---|---|
| K1 | 751,96 -> 0,03 | 19,70% -> 0,02% | 24,49% -> 21,06% | 472,51 -> 1.308,13 |
| K2 | 11.818,26 -> 3.421,35 | 10,18% -> 6,02% | 25,86% -> 9,25% | 3,01 -> 78,01 |
| K3 | 289,27 -> 1,05 | 8,17% -> 0,72% | 36,53% -> 21,04% | 171,34 -> 546,29 |
| K4 | 14.987,21 -> 28,17 | 29,46% -> 1,32% | 60,41% -> 4,61% | 3,06 -> 326,87 |
| K5 | 5.657,73 -> 50,93 | 6,15% -> 0,39% | 63,68% -> 6,25% | 6,14 -> 143,88 |
| K6 | 14.371,95 -> 318,18 | 23,63% -> 3,93% | 45,21% -> 18,22% | 10,14 -> 261,19 |

---

## 3. Kết quả chi tiết theo từng thành viên

### 3.1. Thành viên 1 - Booking Write Path, Concurrency & DB Correctness (`B1.1` - `T1.1`)

Mốc đối chứng: Baseline `21eec61ddf` so với Final Lần đo 5 `f631f00e5a`.

| Mã | Chỉ số đo lường | Baseline | Final | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| B1.1 | Đơn đặt vé song song thành công (K2 50 POST/s) | 3,88 đơn/s | 50,02 đơn/s | Tăng 12,89 lần (+1.189,2%) | >= 45,00 đơn/s | Đạt |
| B1.1 | Độ trễ đặt vé song song Booking p95 (K2) | 52.687,00 ms | 18,87 ms | Giảm 99,96% | <= 50,00 ms | Đạt |
| B1.1 | Đỉnh vật lý đơn đặt vé song song (K2 Peak 201/s) | 8,42 đơn/s | 140,90 đơn/s | Tăng 16,73 lần | >= 150,00 đơn/s | Cải thiện mạnh |
| B1.1 | Đỉnh giữ chuẩn SLA đơn đặt vé (K2 Max SLA 201/s) | 0,00 đơn/s | 89,10 đơn/s | Tăng 89,10 đơn/s | >= 100,00 đơn/s | Cải thiện mạnh |
| B1.2 | CPU PostgreSQL khi đặt vé (K2) | 9,53% | 5,73% | Giảm 39,9% | <= 15,00% | Đạt |
| B1.2 | CPU tầng API khi đặt vé (K2) | 25,45% | 9,25% | Giảm 63,7% | <= 35,00% | Đạt |
| B1.2 | Số vụ Deadlock PostgreSQL khi đặt chéo đa ghế (K3) | 0 vụ | 0 vụ | Giữ nguyên | = 0 vụ | Đạt |
| B2.1 | Số câu SQL kiểm tra ghế trống khi đặt 1 đơn 8 ghế | 8 queries | 1 query | Giảm 87,5% (8 lần) | <= 1 query | Đạt |
| B2.1 | Hiệu suất phần cứng xử lý đặt vé (K2 req/CPU-s) | 2,77 req/CPU-s | 78,01 req/CPU-s | Tăng 28,16 lần | >= 80,00 req/CPU-s | Cải thiện mạnh |
| B2.2 | Số dòng PostgreSQL đọc trên mỗi đơn (K2 DB Rows/req) | 11.592,04 rows/req | 3.421,35 rows/req | Giảm 70,5% | <= 25,00 rows/req | Cải thiện mạnh |
| B3.1 | Số phản hồi chuẩn `409 SEAT_ALREADY_BOOKED` (K3) | 0 | 1.950 | Tăng 1.950 | >= 975 | Đạt |
| B3.1 | Số phản hồi rơi vào mã lỗi cũ (HTTP 400 text / 500) | 975 lỗi | 0 lỗi | Giảm 100,0% | = 0 | Đạt |
| B3.2 | Tỷ lệ rollback nguyên tử 15 cặp đặt chéo 4 ghế giao nhau | 100,0% | 100,0% | Giữ nguyên | = 100,0% | Đạt |
| B3.2 | Độ trễ xử lý va chạm tranh ghế (K3 Booking p95) | 174,90 ms | 47,43 ms | Giảm 72,9% | <= 100,00 ms | Đạt |
| B4.1 | Bảo toàn lịch sử đơn hủy trong DB (1 = Soft Delete) | 0 | 1 | Đạt Soft Delete | = 1 | Đạt |
| B4.1 | Tỷ lệ khách khác đặt lại ghế thành công sau khi hủy | 100,0% | 100,0% | Giữ nguyên | = 100,0% | Đạt |
| B4.2 | Tỷ lệ chặn hủy vé sát giờ chiếu dưới 30 phút (HTTP 422) | 0,0% | 100,0% | Tăng 100,0% | = 100,0% | Đạt |
| B4.2 | Tỷ lệ an toàn khi 2 request cùng hủy 1 vé đồng thời | 0,0% | 100,0% | Tăng 100,0% | = 100,0% | Đạt |
| B5.1 | Tỷ lệ chỉ tạo đúng 1 đơn khi gửi 13 request trùng `Idempotency-Key` | 0,0% | 100,0% | Tăng 100,0% | = 100,0% | Đạt |
| B6.1 | Thông lượng kịch bản lịch sử và phòng chiếu (K4 RPS) | 10,37 req/s | 80,02 req/s | Tăng 7,72 lần | >= 80,00 req/s | Đạt |
| B6.1 | Độ trễ xem lịch sử user có 100 đơn (`tier100 p95`) | 6.074,24 ms | 3,98 ms | Giảm 99,93% | <= 15,00 ms | Đạt |
| B6.1 | Độ trễ xem lịch sử user có 2.000 đơn (`tier2000 p95`) | 53.564,12 ms | 3,95 ms | Giảm 99,99% | <= 15,00 ms | Đạt |
| B6.1 | Dung lượng JSON trả về khi xem lịch sử 2.000 đơn | 190.001 Bytes | 7.209 Bytes | Giảm 96,2% | <= 5.000 Bytes | Cải thiện mạnh |
| B6.1 | Số dòng PostgreSQL đọc trên mỗi request lịch sử (K4) | 14.899,59 rows/req | 17,77 rows/req | Giảm 99,88% | <= 25,00 rows/req | Đạt |
| B6.1 | Đỉnh vật lý lịch sử và phòng chiếu (K4 Peak RPS) | 27,58 req/s | 874,70 req/s | Tăng 31,72 lần | >= 150,00 req/s | Đạt |
| T1.1 | Tốc độ chốt đơn thành công giờ cao điểm (K6 201/s) | 4,62 đơn/s | 40,43 đơn/s | Tăng 8,75 lần | >= 35,00 đơn/s | Đạt |
| T1.1 | Tổng thông lượng hệ thống giờ cao điểm (K6 RPS) | 31,25 req/s | 269,63 req/s | Tăng 8,63 lần | >= 350,00 req/s | Cải thiện mạnh |
| T1.1 | Độ trễ đặt vé trong tải hỗn hợp (K6 Book p95) | 14.216,52 ms | 399,22 ms | Giảm 97,2% | <= 50,00 ms | Cải thiện mạnh |
| T1.1 | Đỉnh vật lý đơn đặt vé giờ cao điểm (K6 Peak 201/s) | 6,60 đơn/s | 34,00 đơn/s | Tăng 5,15 lần | >= 50,00 đơn/s | Cải thiện mạnh |
| T1.1 | Đỉnh vật lý tổng thông lượng hỗn hợp (K6 Peak RPS) | 49,58 req/s | 229,00 req/s | Tăng 4,62 lần | >= 350,00 req/s | Cải thiện mạnh |
| T1.1 | Đỉnh giữ chuẩn SLA tổng thông lượng hỗn hợp (K6 Max SLA) | 0,00 req/s | 0,00 req/s | Giữ nguyên | >= 250,00 req/s | Chưa đạt |

### 3.2. Thành viên 2 - Read Path Optimization, Caching & Cluster Scaling (`R1.1` - `T2.1`)

Mốc đối chứng: Baseline `21eec61ddf` so với Final `5650dd8193`.

| Mã | Chỉ số đo lường | Baseline | Final | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| R1.1 | Độ trễ đọc luồng chính K1 (Read p95) | 144,96 ms | 64,48 ms | Giảm 55,5% | <= 15,00 ms | Cải thiện mạnh |
| R1.1 | Độ trễ luồng đọc trong tải hỗn hợp K6 (Read p95) | 17.692,83 ms | 1.279,51 ms | Giảm 92,8% | <= 25,00 ms | Cải thiện mạnh |
| R2.1 | Độ trễ lấy 30 phòng chiếu Admin (K4 Admin p95) | 2.514,07 ms | 1,84 ms | Giảm 99,9% | <= 20,00 ms | Đạt |
| R2.1 | Thông lượng kịch bản Lịch sử và Phòng chiếu (K4 RPS) | 11,00 req/s | 80,02 req/s | Tăng 7,27 lần | >= 80,00 req/s | Đạt |
| R2.2 | Số dòng PostgreSQL đọc trên mỗi request K4 (DB Rows/req) | 14.987,21 rows/req | 28,17 rows/req | Giảm 99,8% | <= 50,00 rows/req | Đạt |
| R3.1 | Thông lượng đọc duy trì tải chuẩn (K1 Sustained RPS) | 835,77 req/s | 1.119,23 req/s | Tăng 33,9% | >= 2.000,00 req/s | Cải thiện |
| R3.1 | Đỉnh trần đọc ép bậc (K1 Step-Plateau Peak / SLA RPS) | 947,23 req/s | 1.698,10 / 1.698,10 req/s | Tăng 1,79 lần | >= 2.000,00 req/s | Cải thiện mạnh |
| R4.1 | Số dòng PostgreSQL thực fetch trên mỗi request K1 (DB Rows/req) | 751,96 rows/req | 0,03 rows/req | Giảm 99,996% | <= 20,00 rows/req | Đạt |
| R4.1 | CPU PostgreSQL dưới tải đọc (K1 DB CPU) | 19,70% | 0,02% | Giảm 99,9% | <= 5,00% | Đạt |
| R4.2 | Số ghế lệch trạng thái giữa Cache và PostgreSQL sau đặt/hủy | 0 ghế | 0 ghế | Giữ nguyên | = 0 ghế | Đạt |
| R5.1 | Độ trễ xử lý tranh chấp 1 ghế nóng (K3 Booking p95) | 190,17 ms | 47,43 ms | Giảm 75,1% | <= 20,00 ms | Cải thiện mạnh |
| R5.1 | Số dòng PostgreSQL đọc mỗi lượt va chạm tranh ghế (K3) | 289,27 rows/req | 1,05 rows/req | Giảm 99,6% | <= 10,00 rows/req | Đạt |
| R6.1 | CPU PostgreSQL giờ cao điểm (K6 DB CPU) | 23,63% | 3,93% | Giảm 83,4% | <= 10,00% | Đạt |
| R7.1 | Tổng thông lượng phục vụ giờ cao điểm (K6 RPS) | 27,93 req/s | 238,93 req/s | Tăng 8,55 lần | >= 350,00 req/s | Cải thiện mạnh |
| R7.1 | Hiệu suất xử lý trên mỗi nhân CPU giờ cao điểm (K6 req/CPU-s) | 10,14 req/CPU-s | 261,19 req/CPU-s | Tăng 25,76 lần | >= 150,00 req/CPU-s | Đạt |
| T2.1 | Hiệu suất phần cứng tầng đọc (K1 req/CPU-s) | 472,51 req/CPU-s | 1.308,13 req/CPU-s | Tăng 2,77 lần | >= 600,00 req/CPU-s | Đạt |

### 3.3. Thành viên 3 - Security, Observability, Runtime & QA (`S1.1` - `T3.1`)

Mốc đối chứng: Baseline `21eec61ddf` so với Final `5650dd8193`.

| Mã | Chỉ số đo lường | Baseline | Final | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| S1.1 | Tỷ lệ chặn request tấn công BCrypt DoS bằng HTTP 429 (K5) | 0,00% | 99,40% | Tăng 99,40% | >= 95,00% | Đạt |
| S1.1 | CPU API khi bị tấn công BCrypt DoS (K5) | 63,68% | 6,25% | Giảm 90,2% | <= 25,00% | Đạt |
| S1.1 | Độ trễ p95 của khách thật khi bị tấn công DoS (K5) | 11.422,47 ms | 10,88 ms | Giảm 99,9% | <= 50,00 ms | Đạt |
| S1.1 | Thông lượng phục vụ khách thật khi bị tấn công (K5 RPS) | 17,17 req/s | 40,00 req/s | Tăng 2,33 lần | >= 40,00 req/s | Đạt |
| S2.1 | Tỷ lệ chặn 401 ngay khi dùng lại JWT vừa gọi `/logout` (K5) | 0,00% | 100,00% | Tăng 100,00% | = 100,00% | Đạt |
| S3.1 | Tỷ lệ đăng ký thành công mật khẩu chuẩn NIST > 16 ký tự (K5) | 0,00% | 100,00% | Tăng 100,00% | = 100,00% | Đạt |
| S3.1 | Tỷ lệ đầy đủ HTTP Security Headers (`nosniff`, `Frame`, `CSP`) | 100,00% | 100,00% | Giữ nguyên | = 100,00% | Đạt |
| S4.1 | Độ trễ đọc giờ cao điểm K6 (Read p95) | 17.692,83 ms | 1.279,51 ms | Giảm 92,8% | <= 30,00 ms | Cải thiện mạnh |
| S4.2 | Hiệu suất phần cứng tầng đọc trên 4-vCPU (K1 req/CPU-s) | 472,51 req/CPU-s | 1.308,13 req/CPU-s | Tăng 2,77 lần | >= 600,00 req/CPU-s | Đạt |
| S5.1 | Trạng thái xuất Prometheus Metrics (`1 = Đã bật`) | 0 | 1 | Đã kích hoạt | = 1 | Đạt |
| S5.1 | Số lỗi cạn kết nối HikariCP trong đo A/B (`hikaricp_timeout`) | 0 | 0 | Giữ nguyên | = 0 | Đạt |
| S6.1 | Số kịch bản k6 Open-Model chạy tự động hoàn chỉnh (`K1`..`K6`) | 6 kịch bản | 6 kịch bản | Giữ nguyên | = 6 kịch bản | Đạt |
| S6.1 | Tỷ lệ vượt qua kiểm tra toàn vẹn DB (`verify-invariants.sql`) | 100,0% | 100,0% | Giữ nguyên | = 100,0% | Đạt |
| S7.1 | Tỷ lệ pass bộ test ArchUnit, Smoke Test và Observability | Chưa bật đủ | 36/36 (100,0%) | Đạt toàn bộ | = 100,0% | Đạt |
| T3.1 | Tỷ lệ lỗi kỹ thuật trong đo A/B 5 cấu hình x 5 mức VU | - | 0,0% | 0 lỗi trên mọi mức tải | = 0,0% | Đạt |

---

## 4. Phụ lục số liệu chi tiết

### 4.1. Khảo sát đỉnh trần luồng đọc K1 theo từng bậc tải (Step-Plateau)

| Bậc tải | Mục tiêu (req/s) | Đạt thực tế (req/s) | Độ trễ p95 (ms) | Trạng thái SLA |
|---|---:|---:|---:|---|
| Bậc 1 | 400 | 591,60 | 55,85 | Đạt SLA |
| Bậc 2 | 900 | 931,38 | 17,90 | Đạt SLA |
| Bậc 3 | 1.600 | 1.448,54 | 71,43 | Đạt SLA |
| Bậc 4 | 2.400 | 1.492,00 | 86,18 | Bão hòa |

### 4.2. Tiến trình đo theo từng mốc (`measure-B1` đến `measure-final`)

| Mốc đo | K1 RPS | K1 Ceiling (req/s) | K5 chặn 429 (%) | K5 khách thật p95 (ms) | K5 Logout (%) | K5 NIST (%) | K6 RPS | K6 Read p95 (ms) | K6 RSS (MiB) | K6 Hikari Timeout |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| measure-B1-khanh | 1.046,23 | 1.571,80 | 0,00% | 7.761,10 | 0,00% | 0,00% | 97,98 | 5.467,50 | 1.577,36 | 97,00 |
| measure-B2-khanh | 1.059,10 | 1.533,60 | 99,40% | 8,92 | 0,00% | 100,00% | 98,20 | 5.480,70 | 1.163,21 | 63,00 |
| measure-B3-khanh | 1.085,60 | 1.606,20 | 99,40% | 11,58 | 100,00% | 100,00% | 102,12 | 5.334,33 | 1.627,46 | 118,50 |
| measure-B4-khanh | 1.071,25 | 1.663,30 | 99,40% | 11,19 | 100,00% | 100,00% | 92,15 | 5.807,92 | 1.665,75 | 134,00 |
| measure-B5-khanh | 1.004,48 | 1.637,20 | 99,40% | 11,89 | 100,00% | 100,00% | 84,81 | 5.765,78 | 1.645,63 | 258,00 |
| measure-B6-khanh | 1.050,37 | 1.585,20 | 99,40% | 9,99 | 100,00% | 100,00% | 94,37 | 5.349,91 | - | - |
| measure-B7-khanh | 1.062,68 | 1.625,00 | 99,40% | 10,72 | 100,00% | 100,00% | 22,32 | 5.754,55 | - | - |
| measure-final | 1.119,23 | 1.698,10 | 99,40% | 10,88 | 100,00% | 100,00% | 238,93 | 1.279,51 | - | - |

### 4.3. Đối chứng cấu hình A/B trên Kaggle CPU (`T3.1`)

Commit kiểm thử: `5650dd8193`. Mỗi mức tải chạy 3 lượt x 15 giây đo (5 giây warmup). Toàn bộ các cấu hình đều đạt 3/3 lượt hợp lệ, 0,0% lỗi, 0 Hikari timeout, 0 lock wait và 0 deadlock.

| Cấu hình (Profile) | VUs | RPS | p95 (ms) | p99 (ms) | CPU API (%) | RSS API (MiB) | CPU DB (%) | GC (ms) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| runtime-baseline | 10 | 2.806,07 | 7,43 | 11,47 | 53,96 | 644,78 | 0,02 | 100,0 |
| runtime-baseline | 25 | 3.580,33 | 14,50 | 20,73 | 44,60 | 666,74 | 0,03 | 163,0 |
| runtime-baseline | 50 | 3.615,67 | 29,41 | 42,04 | 41,99 | 674,10 | 0,05 | 205,0 |
| runtime-baseline | 100 | 3.649,80 | 52,11 | 71,55 | 38,91 | 687,78 | 0,03 | 298,0 |
| runtime-baseline | 150 | 3.523,87 | 73,41 | 105,28 | 35,90 | 707,43 | 0,03 | 417,0 |
| virtual-threads | 10 | 2.632,33 | 8,11 | 12,56 | 54,32 | 639,91 | 0,02 | 180,0 |
| virtual-threads | 25 | 3.499,07 | 16,36 | 23,65 | 44,66 | 657,43 | 0,01 | 180,0 |
| virtual-threads | 50 | 3.502,53 | 37,65 | 55,08 | 42,22 | 666,19 | 0,01 | 229,0 |
| virtual-threads | 100 | 3.467,20 | 81,10 | 118,63 | 39,42 | 675,74 | 0,02 | 316,0 |
| virtual-threads | 150 | 3.484,60 | 114,14 | 173,10 | 36,44 | 683,37 | 0,03 | 411,0 |
| hikari-30 | 10 | 2.619,60 | 8,04 | 12,42 | 55,13 | 629,31 | 0,04 | 175,0 |
| hikari-30 | 25 | 3.537,00 | 16,00 | 22,77 | 44,09 | 648,20 | 0,02 | 169,0 |
| hikari-30 | 50 | 3.556,87 | 37,08 | 54,88 | 41,95 | 654,03 | 0,03 | 216,0 |
| hikari-30 | 100 | 3.540,40 | 78,62 | 111,88 | 39,10 | 659,68 | 0,02 | 301,0 |
| hikari-30 | 150 | 3.465,73 | 120,27 | 171,13 | 36,08 | 668,74 | 0,02 | 372,0 |
| gzip | 10 | 2.142,47 | 9,87 | 15,43 | 56,28 | 657,27 | 0,03 | 171,0 |
| gzip | 25 | 2.935,67 | 19,60 | 28,49 | 44,84 | 679,68 | 0,03 | 171,0 |
| gzip | 50 | 2.958,00 | 43,94 | 65,27 | 42,62 | 685,63 | 0,02 | 210,0 |
| gzip | 100 | 2.961,40 | 92,47 | 134,85 | 39,16 | 690,84 | 0,02 | 257,0 |
| gzip | 150 | 2.885,60 | 135,47 | 203,70 | 36,40 | 699,21 | 0,04 | 338,0 |
| two-nodes | 10 | 1.024,00 | 18,53 | 33,45 | 67,08 | 1.048,22 | 0,02 | 505,0 |
| two-nodes | 25 | 2.567,47 | 18,55 | 25,35 | 44,85 | 1.199,31 | 0,02 | 374,0 |
| two-nodes | 50 | 2.589,13 | 35,73 | 47,91 | 43,14 | 1.205,43 | 0,02 | 451,0 |
| two-nodes | 100 | 2.571,93 | 63,92 | 92,65 | 38,20 | 1.206,57 | 0,02 | 587,0 |
| two-nodes | 150 | 2.549,20 | 93,57 | 138,86 | 35,36 | 1.209,00 | 0,03 | 609,0 |

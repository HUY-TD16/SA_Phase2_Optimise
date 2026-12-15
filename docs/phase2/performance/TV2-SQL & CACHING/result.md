# KẾT QUẢ ĐO HIỆU NĂNG PHASE 2 - THÀNH VIÊN 2 (READ PATH & CACHING)

## Thông tin chung

- **Phạm vi:** Tối ưu truy vấn đọc SQL, loại bỏ N+1 Admin Auditoriums, Partial Index (`V12`), Cache L1 (Caffeine), Cache L2 (Redis), Atomic Seat Hold, Redis Streams và Scale-out đa node sau Nginx (`R1.1` đến `R7.1`, `T2.1`).
- **Mốc Before (Baseline Phase 1):** Commit `21eec61ddf`.
- **Mốc After (Final Phase 2):** Commit `5650dd8193` (bản hợp nhất trên `main`).
- **Nguồn số liệu:** Gói đo đối chứng `measure-final.zip` (chạy trên Kaggle CPU 4-vCPU, PostgreSQL 16.16) và định nghĩa mục tiêu trên thẻ `TV2 - Số liệu đo`.

---

## Kết quả đối chứng theo từng task

### 1. Tối ưu truy vấn đọc và Phòng chiếu Admin (`R1.1`, `R2.1`, `R2.2`)

| Mã | Chỉ số đo lường | Baseline (`21eec61ddf`) | Final (`5650dd8193`) | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| R1.1 | Độ trễ đọc luồng chính K1 (Read p95) | 144,96 ms | 64,48 ms | Giảm 55,5% | <= 15,00 ms | Cải thiện mạnh |
| R1.1 | Độ trễ luồng đọc trong tải hỗn hợp K6 (Read p95) | 17.692,83 ms | 1.279,51 ms | Giảm 92,8% | <= 25,00 ms | Cải thiện mạnh |
| R2.1 | Độ trễ lấy 30 phòng chiếu Admin (K4 Admin p95) | 2.514,07 ms | 1,84 ms | Giảm 99,9% (nhanh hơn 1.366 lần) | <= 20,00 ms | Đạt |
| R2.1 | Thông lượng kịch bản Lịch sử và Phòng chiếu (K4 RPS) | 11,00 req/s | 80,02 req/s | Tăng 7,27 lần (+627,4%) | >= 80,00 req/s | Đạt |
| R2.2 | Số dòng PostgreSQL đọc trên mỗi request K4 (DB Rows/req) | 14.987,21 rows/req | 28,17 rows/req | Giảm 99,8% | <= 50,00 rows/req | Đạt |

### 2. Bộ nhớ đệm L1 Caffeine và L2 Redis (`R3.1`, `R4.1`, `R4.2`)

| Mã | Chỉ số đo lường | Baseline (`21eec61ddf`) | Final (`5650dd8193`) | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| R3.1 | Thông lượng đọc duy trì tải chuẩn (K1 Sustained RPS) | 835,77 req/s | 1.119,23 req/s | Tăng 33,9% | >= 2.000,00 req/s | Cải thiện |
| R3.1 | Đỉnh trần đọc ép bậc (K1 Step-Plateau Peak / SLA RPS) | 947,23 req/s | 1.698,10 / 1.698,10 req/s | Tăng 1,79 lần (+79,3%) | >= 2.000,00 req/s | Cải thiện mạnh |
| R4.1 | Số dòng PostgreSQL thực fetch trên mỗi request K1 (DB Rows/req) | 751,96 rows/req | 0,03 rows/req | Giảm 99,996% | <= 20,00 rows/req | Đạt |
| R4.1 | Mức chiếm dụng CPU PostgreSQL dưới tải đọc (K1 DB CPU) | 19,70% | 0,02% | Giảm 99,9% | <= 5,00% | Đạt |
| R4.2 | Số ghế lệch trạng thái giữa Cache và PostgreSQL sau đặt/hủy | 0 ghế | 0 ghế | Giữ nguyên | = 0 ghế | Đạt |

### 3. Giữ ghế tạm thời, Hàng đợi và Scale-out đa node (`R5.1`, `R6.1`, `R7.1`, `T2.1`)

| Mã | Chỉ số đo lường | Baseline (`21eec61ddf`) | Final (`5650dd8193`) | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| R5.1 | Độ trễ xử lý tranh chấp 1 ghế nóng (K3 Booking p95) | 190,17 ms | 47,43 ms | Giảm 75,1% | <= 20,00 ms | Cải thiện mạnh |
| R5.1 | Số dòng PostgreSQL đọc mỗi lượt va chạm tranh ghế (K3 DB Rows/req) | 289,27 rows/req | 1,05 rows/req | Giảm 99,6% | <= 10,00 rows/req | Đạt |
| R6.1 | Mức chiếm dụng CPU PostgreSQL giờ cao điểm (K6 DB CPU) | 23,63% | 3,93% | Giảm 83,4% | <= 10,00% | Đạt |
| R7.1 | Tổng thông lượng phục vụ giờ cao điểm (K6 RPS) | 27,93 req/s | 238,93 req/s | Tăng 8,55 lần (+755,4%) | >= 350,00 req/s | Cải thiện mạnh |
| R7.1 | Hiệu suất xử lý trên mỗi nhân CPU giờ cao điểm (K6 req/CPU-s) | 10,14 req/CPU-s | 261,19 req/CPU-s | Tăng 25,76 lần | >= 150,00 req/CPU-s | Đạt |
| T2.1 | Hiệu suất phần cứng tầng đọc (K1 req/CPU-s) | 472,51 req/CPU-s | 1.308,13 req/CPU-s | Tăng 2,77 lần | >= 600,00 req/CPU-s | Đạt |

---

## Phụ lục số liệu chi tiết

### A. Khảo sát đỉnh trần luồng đọc theo từng bậc tải (K1 Step-Plateau)

| Bậc tải | Mục tiêu (req/s) | Đạt thực tế (req/s) | Độ trễ p95 (ms) | Trạng thái SLA |
|---|---:|---:|---:|---|
| Bậc 1 | 400 | 591,60 | 55,85 | Đạt SLA |
| Bậc 2 | 900 | 931,38 | 17,90 | Đạt SLA |
| Bậc 3 | 1.600 | 1.448,54 | 71,43 | Đạt SLA |
| Bậc 4 | 2.400 | 1.492,00 | 86,18 | Bão hòa |

### B. Đối chứng 1 Node so với cụm 2 Nodes sau Nginx (`R7.1`)

Chạy trên cùng máy chủ 4-vCPU Kaggle (3 lượt x 15s mỗi mức tải; 2 node chia tổng pool 30 và tổng heap 768 MiB):

| Mức tải (VUs) | 1 Node RPS | 2 Nodes RPS | 1 Node p95 (ms) | 2 Nodes p95 (ms) | 2 Nodes RSS (MiB) | Tỷ lệ lỗi |
|---:|---:|---:|---:|---:|---:|---:|
| 10 | 2.806,07 | 1.024,00 | 7,43 | 18,53 | 1.048,22 | 0,0% |
| 25 | 3.580,33 | 2.567,47 | 14,50 | 18,55 | 1.199,31 | 0,0% |
| 50 | 3.615,67 | 2.589,13 | 29,41 | 35,73 | 1.205,43 | 0,0% |
| 100 | 3.649,80 | 2.571,93 | 52,11 | 63,92 | 1.206,57 | 0,0% |
| 150 | 3.523,87 | 2.549,20 | 73,41 | 93,57 | 1.209,00 | 0,0% |

# KẾT QUẢ ĐO HIỆU NĂNG VÀ BẢO MẬT PHASE 2 - THÀNH VIÊN 3 (SECURITY, RUNTIME & QA)

## Thông tin chung

- **Phạm vi:** Rate Limiting (`S1.1`), JWT Logout Blacklist (`S2.1`), NIST/Secret/CORS/Headers (`S3.1`), Virtual Threads/Hikari/Batching/GZIP (`S4.1`), Dockerfile/JVM Container (`S4.2`), Observability (`S5.1`), k6 Open Model (`S6.1`), ArchUnit và Smoke Test (`S7.1`), Đo đối chứng A/B (`T3.1`).
- **Mốc Before (Baseline Phase 1):** Commit `21eec61ddf`.
- **Mốc After (Final Phase 2):** Commit `5650dd8193` (bản hợp nhất trên `main`).
- **Nguồn số liệu:** `bao-cao-tong-hop.md`, các gói đo `measure-B1-khanh.zip` đến `measure-B7-khanh.zip`, `measure-final.zip` và định nghĩa mục tiêu trên thẻ `TV3 - Số liệu đo`.

---

## Kết quả đối chứng theo từng task

### 1. Bảo mật xác thực và phòng chống DoS (`S1.1`, `S2.1`, `S3.1`)

| Mã | Chỉ số đo lường | Baseline (`21eec61ddf`) | Final (`5650dd8193`) | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| S1.1 | Tỷ lệ chặn request tấn công BCrypt DoS bằng HTTP 429 (K5) | 0,00% | 99,40% | Tăng 99,40% | >= 95,00% | Đạt |
| S1.1 | Mức chiếm dụng CPU API khi bị tấn công BCrypt DoS (K5) | 63,68% | 6,25% | Giảm 90,2% | <= 25,00% | Đạt |
| S1.1 | Độ trễ p95 của khách thật khi bị tấn công DoS (K5) | 11.422,47 ms | 10,88 ms | Giảm 99,9% (nhanh hơn 1.050 lần) | <= 50,00 ms | Đạt |
| S1.1 | Thông lượng phục vụ khách thật khi bị tấn công (K5 RPS) | 17,17 req/s | 40,00 req/s | Tăng 2,33 lần | >= 40,00 req/s | Đạt |
| S2.1 | Tỷ lệ chặn 401 ngay khi dùng lại JWT vừa gọi `/logout` (K5) | 0,00% | 100,00% | Tăng 100,00% | = 100,00% | Đạt |
| S3.1 | Tỷ lệ đăng ký thành công mật khẩu chuẩn NIST > 16 ký tự (K5) | 0,00% | 100,00% | Tăng 100,00% | = 100,00% | Đạt |
| S3.1 | Tỷ lệ đầy đủ HTTP Security Headers (`nosniff`, `Frame`, `CSP`) | 100,00% | 100,00% | Giữ nguyên | = 100,00% | Đạt |

### 2. Tối ưu Runtime, Container và Giám sát (`S4.1`, `S4.2`, `S5.1`)

| Mã | Chỉ số đo lường | Baseline (`21eec61ddf`) | Final (`5650dd8193`) | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| S4.1 | Độ trễ đọc giờ cao điểm K6 (Read p95) | 17.692,83 ms | 1.279,51 ms | Giảm 92,8% | <= 30,00 ms | Cải thiện mạnh |
| S4.2 | Hiệu suất phần cứng tầng đọc trên 4-vCPU (K1 req/CPU-s) | 472,51 req/CPU-s | 1.308,13 req/CPU-s | Tăng 2,77 lần | >= 600,00 req/CPU-s | Đạt |
| S5.1 | Trạng thái xuất Prometheus Metrics (`1 = Đã bật`, `0 = Chưa bật`) | 0 | 1 | Đã kích hoạt | = 1 | Đạt |
| S5.1 | Số lỗi cạn kết nối HikariCP trong đo A/B (`hikaricp_timeout`) | 0 | 0 | Giữ nguyên | = 0 | Đạt |

### 3. Kịch bản đo k6, Kiểm thử tự động và Nghiệm thu (`S6.1`, `S7.1`, `T3.1`)

| Mã | Chỉ số đo lường | Baseline (`21eec61ddf`) | Final (`5650dd8193`) | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| S6.1 | Số kịch bản k6 Open-Model chạy tự động hoàn chỉnh (`K1`..`K6`) | 6 kịch bản | 6 kịch bản | Giữ nguyên | = 6 kịch bản | Đạt |
| S6.1 | Tỷ lệ vượt qua kiểm tra toàn vẹn DB (`verify-invariants.sql`) | 100,0% | 100,0% | Giữ nguyên | = 100,0% | Đạt |
| S7.1 | Tỷ lệ pass bộ test ArchUnit, Smoke Test và Observability | Chưa bật đủ | 36/36 (100,0%) | Đạt toàn bộ | = 100,0% | Đạt |
| T3.1 | Tỷ lệ lỗi kỹ thuật trong đo A/B 5 cấu hình x 5 mức VU | - | 0,0% | 0 lỗi trên mọi mức tải | = 0,0% | Đạt |

---

## Phụ lục số liệu chi tiết

### A. Tiến trình đo theo từng mốc (`measure-B1` đến `measure-final`)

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

### B. Đối chứng cấu hình A/B trên Kaggle CPU (`T3.1`)

Commit kiểm thử: `5650dd8193`. Mỗi mức tải chạy 3 lượt x 15 giây đo (5 giây warmup). Toàn bộ các mức đều đạt 3/3 lượt hợp lệ, 0,0% lỗi, 0 Hikari timeout, 0 lock wait và 0 deadlock.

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

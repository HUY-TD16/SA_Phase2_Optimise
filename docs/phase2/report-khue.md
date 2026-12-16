# BÁO CÁO CẢI TIẾN PHASE 2 — THÀNH VIÊN 2 (READ PATH & CACHING)
*(Phiên bản trình bày theo 3 nhóm hướng cải tiến A → C — Số liệu đối chứng Baseline `21eec61ddf` vs Final `5650dd8193`)*

---

## A. Tối ưu truy vấn cơ sở dữ liệu và luồng đọc

### 1. Vấn đề
#### a. Truy xuất dữ liệu dư thừa và lọc trên RAM
Trong hệ thống đặt vé xem phim, 85–95% lưu lượng là thao tác đọc (xem phim, lịch chiếu, sơ đồ ghế, danh sách phòng chiếu). Ở bản gốc, khi tìm suất chiếu đang mở bán của một bộ phim, ứng dụng truy vấn **toàn bộ danh sách suất chiếu** từ PostgreSQL rồi mới dùng Java Stream lọc `status == SCHEDULED` trên RAM. Tương tự, API xem sơ đồ ghế khởi tạo hàng trăm đối tượng trung gian trên Java Heap cho mỗi request, gây lãng phí băng thông, bộ nhớ và tăng áp lực Garbage Collector.

#### b. Truy vấn N+1 và tải toàn bộ dữ liệu phòng chiếu Admin
API quản trị `GET /api/v1/admin/auditoriums` tải toàn bộ danh sách phòng chiếu không phân trang, sau đó lặp qua từng phòng để truy vấn danh sách ghế (30 phòng phát sinh **31 câu SQL**), dù màn hình danh sách chỉ cần tên phòng, trạng thái và tổng số ghế. Khi có phòng chứa nhiều ghế (tới 24.000 ghế trong bộ test), dung lượng JSON phình tới **888.648 Bytes** và độ trễ **p95 lên tới 2.514,07 – 4.251,30 ms**.

#### c. Thiếu chỉ mục chuyên biệt trong Database
Bảng `movies` và `showtimes` thiếu Partial Index khớp với điều kiện lọc và sắp xếp thường dùng (`deleted_at IS NULL`, `status = 'SCHEDULED'`), buộc PostgreSQL phải quét nhiều bản ghi đã xóa mềm hoặc không còn mở bán.

### 2. Giải pháp
#### a. Đẩy điều kiện lọc xuống SQL và tinh gọn cấu trúc sơ đồ ghế
- Đưa trực tiếp điều kiện `WHERE status = 'SCHEDULED'` xuống câu lệnh SQL tại tầng repository thay vì nạp toàn bộ lên Java Stream rồi lọc.
- Áp dụng transaction `readOnly` và dùng cấu trúc gọn nhẹ `SeatAvailabilitySummary` để giảm số lượng object tạm cấp phát trên Heap khi dựng sơ đồ ghế.
- **Lý do:** Cắt bỏ dữ liệu dư thừa ngay từ nguồn PostgreSQL, giảm băng thông mạng và áp lực GC.

#### b. Batch Query `IN` / `COUNT + GROUP BY`, tách DTO và Phân trang
- Thay vòng lặp truy vấn từng phòng chiếu bằng truy vấn tập hợp (`IN (:auditoriumIds)` và `COUNT + GROUP BY`), đưa số câu truy vấn đếm ghế cho 30 phòng từ **30 queries xuống 1 query**.
- Tách riêng `Summary DTO` (mã phòng, tên, trạng thái, tổng số ghế) cho danh sách và `Detail DTO` khi mở chi tiết phòng, kết hợp phân trang `Pageable` chuẩn envelope `{ data, pagination }`.
- **Lý do:** Triệt tiêu hoàn toàn N+1 và giữ kích thước JSON nhỏ ổn định khi số lượng phòng/ghế tăng.

#### c. Bổ sung Partial Index (Migration `V12`)
- Tạo Partial Index trên `movies (WHERE deleted_at IS NULL)` và `showtimes (WHERE status = 'SCHEDULED')`, kiểm chứng bằng `EXPLAIN (ANALYZE, BUFFERS)`.
- **Lý do:** Giảm kích thước chỉ mục và giúp PostgreSQL dùng Index Scan trực tiếp thay vì quét cả bản ghi đã xóa/đã hủy.

### 3. Kết quả đạt được

![Biểu đồ hiệu quả tối ưu truy vấn SQL và phòng chiếu Admin — Nhóm A](images/khue_fig1_sql_admin.png)

| Chỉ số đo lường (`R1.1`, `R2.1`, `R2.2`) | Baseline (`21eec61ddf`) | Final (`5650dd8193`) | Cải thiện | Đánh giá |
|---|---:|---:|---|---|
| Độ trễ lấy 30 phòng chiếu Admin (K4 Admin p95) | 2.514,07 ms | 1,84 ms | -99,9% (nhanh 1.366,34x) | Đạt Target (≤ 20,00 ms) |
| Dung lượng JSON danh sách 30 phòng chiếu Admin | 888.648 Bytes | 5.902 Bytes | -99,3% (nhỏ hơn 150,57x) | Đạt Target (≤ 15.000 B) |
| Thông lượng kịch bản Lịch sử & Phòng chiếu (K4 RPS) | 11,00 req/s | 80,02 req/s | +627,4% (7,27x) | Đạt Target (≥ 80,00) |
| Số dòng PostgreSQL đọc / request K4 (DB Rows / req) | 14.987,21 rows/req | 28,17 rows/req | -99,8% (giảm 532,03x) | Đạt Target (≤ 50,00) |
| Thời gian truy vấn đo bằng `EXPLAIN ANALYZE` (`V12`) | 24,844 ms | 0,108 ms | -99,6% (nhanh 230,04x) | Đạt Target |
| Độ trễ đọc luồng chính K1 (Read p95) | 144,96 ms | 64,48 ms | -55,5% (nhanh 2,25x) | Đang cải thiện *(Target ≤ 15,00 ms)* |
| Độ trễ luồng đọc trong tải hỗn hợp K6 (Read p95) | 17.692,83 ms | 1.279,51 ms | -92,8% (nhanh 13,83x) | Đang cải thiện *(Target ≤ 25,00 ms)* |

---

## B. Xây dựng bộ nhớ đệm nhiều tầng, giữ ghế tạm thời và tối ưu CPU đọc

### 1. Vấn đề
#### a. Thiếu hoàn toàn tầng Cache
Ở bản gốc, 100% request đọc phim, lịch chiếu và sơ đồ ghế đều truy vấn trực tiếp PostgreSQL (tỷ lệ Cache Hit = **0%**), khiến DB CPU ở kịch bản K1 lên tới **19,70%** và đọc trung bình **751,96 dòng/request**.

#### b. Nguy cơ Cache Stampede và sai lệch dữ liệu giữa nhiều API server
- Khi một key phổ biến hết hạn TTL, hàng trăm request cùng bị Cache Miss và đồng loạt đổ xuống PostgreSQL (**Cache Stampede**).
- Khi chạy nhiều API node, mỗi server giữ L1 Cache riêng trong RAM; nếu không có cơ chế vô hiệu hóa đồng bộ, một ghế đã được đặt ở Node 1 vẫn có thể hiển thị trống ở Node 2/Node 3.

#### c. Lặp lại tuần tự hóa JSON / nén GZIP và Virtual Thread Pinning
- Ngay cả khi dữ liệu ghế nằm trong Redis, việc dựng lại hàng trăm DTO, chuyển sang JSON và nén GZIP lặp lại cho hàng nghìn request giống nhau gây lãng phí CPU.
- Trên Java 21, thực hiện thao tác I/O Redis bên trong khối `synchronized` gây **Virtual Thread Pinning** (ghim chặt vào Carrier Thread trong lúc chờ mạng), làm mất lợi ích của Virtual Threads.

### 2. Giải pháp
#### a. Bộ nhớ đệm 2 tầng L1 Caffeine + L2 Redis kèm Circuit Breaker
- **L1 Cache (Caffeine — in-process):** Lưu danh mục phim, chi tiết phim và sơ đồ ghế vật lý trong RAM từng node (truy cập dưới 1 ms, `@CacheEvict` khi Admin thay đổi dữ liệu).
- **L2 Cache (Redis 7 — phân tán):** Lưu lịch chiếu theo ngày và trạng thái ghế đã đặt dùng chung giữa mọi node; tích hợp **Circuit Breaker** tự động fallback về PostgreSQL nếu Redis gặp sự cố.
- **Lý do:** Tận dụng tốc độ RAM cục bộ ở L1, chia sẻ trạng thái nhất quán ở L2 và vẫn duy trì khả năng phục vụ đọc khi Redis gián đoạn.

![Kiến trúc bộ nhớ đệm 2 tầng L1 Caffeine + L2 Redis và đồng bộ đa node](images/khue_fig2_cache_arch.png)

#### b. Chống Cache Stampede, tránh Thread Pinning và đồng bộ đa node
- Kết hợp **TTL Jitter** (phân tán thời điểm hết hạn) và **Distributed Lock (`SET NX`)** trên Redis để chỉ 1 request nạp lại cache khi miss; loại bỏ `synchronized` quanh thao tác I/O Redis để tránh Virtual Thread Pinning.
- Dùng **Redis Pub/Sub** phát tín hiệu vô hiệu hóa L1 Cache đồng thời trên tất cả API node, đồng thời lắng nghe `BookingCreatedEvent` / `BookingCancelledEvent` từ module Booking để cập nhật trạng thái ghế tức thì mà không gọi chéo module.

#### c. Lưu sẵn payload JSON nén GZIP theo Version (`SeatMapPayloadCache`)
- Gắn số phiên bản (`Version`) cho trạng thái sơ đồ ghế của từng suất chiếu và lưu sẵn mảng byte JSON đã nén GZIP trong cache.
- Khi trạng thái ghế không đổi, mọi request đều tái sử dụng đúng mảng byte nén sẵn; khi có đặt/hủy ghế, Version tăng lên để tạo lại bản nén mới.

#### d. Giữ ghế tạm thời (`Atomic Seat Hold`) và Hàng đợi bất đồng bộ (`Redis Streams`)
- Cài đặt giữ ghế tạm thời **5 phút** bằng lệnh nguyên tử `SETNX` / Lua script trên Redis (`showtime:{id}:seat:{seatId}`), tự nhả khi hết TTL và đồng bộ với vòng đời đặt/hủy vé.
- Thiết lập **Redis Streams** (producer, consumer, DLQ) và luồng `AsyncBookingController` nhằm hấp thụ tải đột biến và bảo vệ PostgreSQL khỏi quá tải I/O.

### 3. Kết quả đạt được

![Biểu đồ tác động của Cache L1/L2 và mở rộng cụm API — Nhóm B & C](images/khue_fig3_cache_scale.png)

| Chỉ số đo lường (`R3.1`, `R4.1`, `R4.2`, `R5.1`, `R6.1`) | Baseline (`21eec61ddf`) | Final (`5650dd8193`) | Cải thiện | Đánh giá |
|---|---:|---:|---|---|
| Tỷ lệ Cache Hit tầng L1 Caffeine (`l1CacheHitRatio`) | 0,00% | 99,81% | +99,81% | Đạt Target (≥ 85,00%) |
| Tỷ lệ Cache Hit tầng L2 Redis (`redisHitRatio`) | 0,00% | 99,32% | +99,32% | Đạt Target (≥ 80,00%) |
| Số dòng PostgreSQL thực fetch / request K1 (DB Rows / req) | 751,96 rows/req | 0,03 rows/req | -99,996% (giảm 25.065x) | Đạt Target (≤ 20,00) |
| Mức chiếm dụng CPU PostgreSQL dưới tải đọc K1 (DB CPU %) | 19,70% | 0,02% | -99,9% (nhẹ hơn 985x) | Đạt Target (≤ 5,00%) |
| Số ghế lệch trạng thái giữa Cache và PostgreSQL sau đặt/hủy | 0 ghế | 0 ghế | Giữ nguyên | Đạt Target (= 0 ghế) |
| Thông lượng đọc duy trì tải chuẩn (K1 Sustained RPS) | 835,77 req/s | 1.119,23 req/s | +33,9% (1,34x) | Đang cải thiện *(Target ≥ 2.000,00)* |
| Đỉnh trần đọc ép bậc giữ chuẩn SLA (K1 Step-Plateau Peak / SLA) | 947,23 req/s | 1.698,10 req/s | +79,3% (1,79x) | Đang cải thiện *(Target ≥ 2.000,00)* |
| Độ trễ xử lý tranh chấp 1 ghế nóng (K3 Booking p95) | 190,17 ms | 47,43 ms | -75,1% (nhanh 4,01x) | Đang cải thiện *(Target ≤ 20,00 ms)* |
| Số dòng DB đọc mỗi lượt va chạm tranh ghế (K3 DB Rows / req) | 289,27 rows/req | 1,05 rows/req | -99,6% (giảm 275,50x) | Đạt Target (≤ 10,00) |
| Mức chiếm dụng CPU PostgreSQL giờ cao điểm (K6 DB CPU %) | 23,63% | 3,93% | -83,4% (nhẹ hơn 6,01x) | Đạt Target (≤ 10,00%) |

---

## C. Mở rộng hệ thống đa node sau Nginx Load Balancer

### 1. Vấn đề
#### a. Kiến trúc đơn node giới hạn năng lực CPU và tạo SPOF
Kiến trúc Phase 1 chỉ chạy 1 container API kết nối vào PostgreSQL. Khi tải tăng, toàn bộ request cạnh tranh tài nguyên trên một node duy nhất; đồng thời đây là **Single Point of Failure (SPOF)** — nếu node API gặp sự cố thì toàn bộ dịch vụ gián đoạn.

#### b. Bài toán chia sẻ trạng thái khi mở rộng nhiều server
Nếu chỉ nhân bản nhiều container API mà trạng thái giữ ghế, cache, rate limit hay blacklist vẫn nằm cục bộ trên từng server, người dùng chuyển sang node khác sẽ gặp sai lệch dữ liệu.

### 2. Giải pháp
#### a. Kiến trúc hoàn toàn Stateless
- Chuyển toàn bộ trạng thái dùng chung (L2 Cache, Seat Hold, Rate Limiting, JWT Blacklist, Redis Streams và Pub/Sub đồng bộ L1) sang **Redis** và dữ liệu nghiệp vụ chính thức sang **PostgreSQL**.
- Mọi API node hoàn toàn tương đương nhau, có thể bật/tắt hoặc mở rộng từ 1 lên 2–3 node độc lập.

#### b. Cân bằng tải và Failover bằng Nginx Load Balancer
- Đặt **Nginx Reverse Proxy & Load Balancer** phía trước cụm API trong `compose.yaml`, sử dụng thuật toán **`least_conn`** (ưu tiên chuyển request tới node có ít kết nối đang mở nhất) kết hợp nén GZIP.
- Khi một node API ngừng hoạt động, Nginx tự động loại node lỗi khỏi vòng phân phối và chuyển lưu lượng sang các node còn lại (**Failover**), loại bỏ điểm lỗi đơn lẻ.
- Bổ sung bộ kiểm thử tự động `CacheIT` (hit/miss, TTL, eviction, stampede, fallback khi tắt Redis) và kịch bản đo tải `load-test/read-path.js`.

### 3. Kết quả đạt được

| Chỉ số đo lường (`R7.1`, `T2.1`) | Baseline (`21eec61ddf`) | Final (`5650dd8193`) | Cải thiện | Đánh giá |
|---|---:|---:|---|---|
| Tổng thông lượng phục vụ giờ cao điểm (K6 RPS) | 27,93 req/s | 238,93 req/s | +755,4% (8,55x) | Đang cải thiện *(Target ≥ 350,00)* |
| Hiệu suất xử lý trên mỗi nhân CPU giờ cao điểm (K6 req / CPU-sec) | 10,14 req/CPU-s | 261,19 req/CPU-s | +2.475,8% (25,76x) | Đạt Target (≥ 150,00) |
| Hiệu suất phần cứng tầng đọc (K1 req / CPU-sec) | 472,51 req/CPU-s | 1.308,13 req/CPU-s | +176,8% (2,77x) | Đạt Target (≥ 600,00) |
| Tỷ lệ lỗi khi chạy cụm 2 API nodes sau Nginx (A/B 10–150 VUs) | — | 0,0% | Ổn định stateless ở mọi mức tải | Đạt Target (= 0,0%) |

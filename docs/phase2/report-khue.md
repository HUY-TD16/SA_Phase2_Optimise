# BÁO CÁO CẢI TIẾN PHASE 2 — THÀNH VIÊN 2 (READ PATH & CACHING)
*(Phiên bản trình bày theo 3 nhóm hướng cải tiến A → C — Số liệu đối chứng Baseline `21eec61ddf` vs Final `5650dd8193`)*

---

## A. Tối ưu truy vấn cơ sở dữ liệu và luồng đọc

### 1. Vấn đề
#### a. Truy xuất dữ liệu dư thừa và lọc trên RAM
Trong hệ thống đặt vé xem phim, 85–95% lưu lượng là các thao tác đọc (xem danh sách phim, tìm suất chiếu, xem sơ đồ ghế). Tuy nhiên, khi tìm suất chiếu đang mở bán của một phim, mã nguồn cũ truy vấn toàn bộ suất chiếu từ PostgreSQL rồi mới dùng Java Stream lọc `status == SCHEDULED` trên RAM (ví dụ có 100 suất nhưng chỉ 20 suất đang mở bán thì vẫn phải truyền và cấp phát bộ nhớ cho 80 suất đã hủy/kết thúc). Tương tự, endpoint sơ đồ ghế (`GET /api/v1/showtimes/{id}/seats`) tạo nhiều lớp đối tượng trung gian trên Heap, làm tăng áp lực Garbage Collector.

#### b. Truy vấn N+1 và tải toàn bộ ghế trong API quản trị phòng chiếu
Tại API `GET /api/v1/admin/auditoriums`, hệ thống ban đầu tải danh sách tất cả phòng chiếu (không phân trang) rồi lặp qua từng phòng để truy vấn danh sách ghế chi tiết — dù màn hình quản trị chỉ cần tên phòng, trạng thái và tổng số ghế. Với 30 phòng chiếu, mỗi request bắn **31 câu SQL** (N+1) và trong kịch bản có phòng lớn (24.000 ghế), payload phình tới **888.648 Bytes** và độ trễ **p95 lên tới 2.514 – 4.251 ms**.

#### c. Thiếu chỉ mục chuyên biệt trong PostgreSQL
Các bảng `movies` và `showtimes` thiếu Partial Index khớp với điều kiện lọc thường xuyên (`deleted_at IS NULL` và `status = 'SCHEDULED'`). Khi dữ liệu lịch sử tăng lên, PostgreSQL phải quét nhiều bản ghi đã xóa mềm hoặc đã kết thúc, làm tốn CPU và Disk I/O.

### 2. Giải pháp
#### a. Đẩy điều kiện lọc xuống SQL và tinh gọn dữ liệu sơ đồ ghế
- Chuyển điều kiện lọc `status = 'SCHEDULED'` xuống thẳng mệnh đề `WHERE` trong SQL kết hợp `readOnly` transaction, chỉ trả về đúng các suất chiếu hợp lệ ngay từ tầng Database.
- Sử dụng cấu trúc gọn nhẹ `SeatAvailabilitySummary` để giảm số lượng đối tượng tạm cấp phát trên Java Heap.
- **Lý do:** Cắt bỏ dữ liệu dư thừa ngay từ nguồn, giảm băng thông DB -> API và giảm áp lực GC.

#### b. Batch Query (`IN` / `COUNT + GROUP BY`), Summary DTO và Phân trang
- Thay vòng lặp truy vấn từng phòng bằng 1 truy vấn tập hợp (`IN (:auditoriumIds)` và `COUNT` kết hợp `GROUP BY`) để tính tổng số ghế của cả 30 phòng trong đúng 1 lượt gọi DB.
- Tách riêng `Summary DTO` (mã phòng, tên, trạng thái, tổng số ghế) cho màn hình danh sách và `Detail DTO` cho màn hình chi tiết, kết hợp phân trang `Pageable`.
- **Lý do:** Đưa số câu truy vấn từ `O(N)` về `O(1)` và giữ dung lượng phản hồi nhỏ gọn bất kể số lượng phòng và ghế tăng lên.

#### c. Bổ sung Partial Index (Migration `V12`)
- Tạo Partial Index trên `movies` (`WHERE deleted_at IS NULL`) và `showtimes` (`WHERE status = 'SCHEDULED'`), đối chiếu hiệu quả bằng `EXPLAIN (ANALYZE, BUFFERS)`.
- **Lý do:** Chỉ lập chỉ mục trên tập bản ghi đang hoạt động, giúp kích thước index nhỏ gọn và tăng tốc truy vấn tìm kiếm/lọc từ **24,844 ms xuống 0,108 ms** (trên bài kiểm chứng `EXPLAIN ANALYZE`).

### 3. Kết quả đạt được

| Chỉ số đo lường (`R1.1`, `R2.1`, `R2.2`) | Baseline (`21eec61ddf`) | Final (`5650dd8193`) | Cải thiện | Đánh giá |
|---|---:|---:|---|---|
| Độ trễ lấy 30 phòng chiếu Admin (K4 Admin p95) | 2.514,07 ms | 1,84 ms | -99,9% (nhanh 1.366,34x) | Đạt Target (≤ 20,00 ms) |
| Thông lượng kịch bản Lịch sử & Phòng chiếu (K4 RPS) | 11,00 req/s | 80,02 req/s | +627,4% (7,27x) | Đạt Target (≥ 80,00 req/s) |
| Số dòng PostgreSQL đọc trên mỗi request K4 (DB Rows / req) | 14.987,21 rows/req | 28,17 rows/req | -99,8% (giảm 532,03x) | Đạt Target (≤ 50,00) |
| Độ trễ đọc luồng chính K1 (Read p95) | 144,96 ms | 64,48 ms | -55,5% (nhanh 2,25x) | Đang cải thiện *(Target ≤ 15,00 ms)* |
| Độ trễ luồng đọc trong tải hỗn hợp K6 (Read p95) | 17.692,83 ms | 1.279,51 ms | -92,8% (nhanh 13,83x) | Đang cải thiện *(Target ≤ 25,00 ms)* |
| Dung lượng JSON danh sách 30 phòng Admin | 888.648 Bytes | 5.902 Bytes | -99,3% (nhỏ hơn 150,57x) | Đạt Target (≤ 15.000 B) |

---

## B. Xây dựng bộ nhớ đệm nhiều tầng, giữ ghế tạm thời và tối ưu CPU đọc

### 1. Vấn đề
#### a. Thiếu hoàn toàn tầng Cache
Ở Phase 1, 100% request đọc danh mục phim, lịch chiếu và sơ đồ ghế đều đi thẳng xuống PostgreSQL dù dữ liệu ít thay đổi. Ở kịch bản K1, DB phải đọc trung bình **751,96 rows/req** và tiêu tốn **19,70% DB CPU**.

#### b. Cache Stampede và sai lệch dữ liệu giữa nhiều API server
- Khi một key phổ biến hết hạn TTL và hàng trăm request cùng bị Cache Miss đồng thời, toàn bộ sẽ đổ xuống PostgreSQL cùng lúc (**Cache Stampede**).
- Khi triển khai nhiều API server có bộ nhớ đệm cục bộ trong RAM, nếu một khách đặt ghế qua Server 1 mà Server 2 và 3 không được thông báo vô hiệu hóa cache, người dùng sẽ nhìn thấy dữ liệu ghế cũ.

#### c. Lặp lại tuần tự hóa JSON / nén GZIP và Virtual Thread Pinning
- Ngay cả khi đã lấy trạng thái ghế từ Redis, mỗi request xem sơ đồ ghế vẫn phải dựng lại hàng nghìn DTO, tuần tự hóa JSON và nén GZIP lặp đi lặp lại cho cùng một dữ liệu giống nhau.
- Trên Java 21, nếu thao tác chờ I/O Redis nằm bên trong khối `synchronized`, Virtual Thread sẽ bị ghim vào Carrier Thread (**Virtual Thread Pinning**), làm giảm khả năng phục vụ đồng thời.

### 2. Giải pháp
#### a. Bộ nhớ đệm hai tầng L1 Caffeine và L2 Redis (kèm Circuit Breaker Fallback)
- **L1 Cache (Caffeine in-process):** Lưu dữ liệu tĩnh ít thay đổi (danh sách phim, chi tiết phim, layout ghế vật lý phòng chiếu) ngay trong RAM ứng dụng, phản hồi dưới 1 ms và gắn `@CacheEvict` khi Admin sửa/xóa.
- **L2 Cache (Redis phân tán):** Lưu lịch chiếu theo ngày và trạng thái ghế đã đặt dùng chung cho mọi API node.
- **Circuit Breaker Fallback:** Khi Redis gặp sự cố, hệ thống tự động ngắt gọi Redis và chuyển luồng đọc về PostgreSQL để duy trì dịch vụ không bị gián đoạn.
- **Lý do:** Kết hợp tốc độ RAM cục bộ của L1 với khả năng chia sẻ trạng thái đa node của L2, loại bỏ gần như toàn bộ truy vấn đọc lặp xuống PostgreSQL.

#### b. Chống Cache Stampede và tránh Virtual Thread Pinning
- Kết hợp **TTL Jitter** (thêm độ lệch ngẫu nhiên để phân tán thời điểm hết hạn) và **Distributed Lock (`SET NX`)** trên Redis để tại một thời điểm chỉ có 1 request nạp lại dữ liệu cho key bị miss.
- Tránh bao bọc lời gọi I/O Redis bằng `synchronized` để Virtual Thread luôn được tháo khỏi Carrier Thread khi chờ mạng.

#### c. Đồng bộ Cache đa node (Redis Pub/Sub & Spring Domain Events) và Pre-Gzip Payload
- Lắng nghe `BookingCreatedEvent` và `BookingCancelledEvent` từ Thành viên 1 để cập nhật trạng thái ghế trên Redis tức thì, đồng thời phát sự kiện qua **Redis Pub/Sub** để mọi API node vô hiệu hóa bản L1 Cache cũ.
- Lưu sẵn payload sơ đồ ghế đã tuần tự hóa JSON và nén GZIP theo **Version** (`SeatMapPayloadCache`): khi trạng thái ghế chưa đổi, mọi request đều dùng lại trực tiếp mảng byte đã nén sẵn; chỉ tạo lại khi Version tăng.

#### d. Giữ ghế tạm thời (Atomic Seat Hold) và Hàng đợi bất đồng bộ (Redis Streams)
- Triển khai giữ ghế tạm thời 5 phút trên Redis bằng lệnh nguyên tử (`SETNX` / Lua script) khi khách chọn ghế, tự động nhả khi hết TTL.
- Thiết lập **Redis Streams** (producer, consumer, DLQ) tiếp nhận tác vụ nền và luồng đặt vé bất đồng bộ (`AsyncBookingController`) giúp hấp thụ tải đột biến.

### 3. Kết quả đạt được

| Chỉ số đo lường (`R3.1`, `R4.1`, `R4.2`, `R5.1`, `R6.1`) | Baseline (`21eec61ddf`) | Final (`5650dd8193`) | Cải thiện | Đánh giá |
|---|---:|---:|---|---|
| Tỷ lệ Cache Hit tầng L1 Caffeine / tầng L2 Redis | 0,0% / 0,0% | 99,81% / 99,32% | Đạt ngưỡng tối ưu | Đạt Target (≥ 85% / ≥ 80%) |
| Số dòng PostgreSQL thực fetch mỗi request K1 (DB Rows / req) | 751,96 rows/req | 0,03 rows/req | -99,996% | Đạt Target (≤ 20,00) |
| Mức chiếm dụng CPU PostgreSQL dưới tải đọc (K1 DB CPU %) | 19,70% | 0,02% | -99,9% | Đạt Target (≤ 5,00%) |
| Số ghế lệch trạng thái giữa Cache và PostgreSQL sau đặt/hủy | 0 ghế | 0 ghế | Giữ nguyên | Đạt Target (= 0 ghế) |
| Thông lượng đọc duy trì tải chuẩn (K1 Sustained RPS) | 835,77 req/s | 1.119,23 req/s | +33,9% | Đang cải thiện *(Target ≥ 2.000)* |
| Đỉnh trần đọc ép bậc (K1 Step-Plateau Peak / Max SLA RPS) | 947,23 req/s | 1.698,10 / 1.698,10 req/s | +79,3% (1,79x) | Đang cải thiện *(Target ≥ 2.000)* |
| Độ trễ xử lý tranh chấp 1 ghế nóng (K3 Booking p95) | 190,17 ms | 47,43 ms | -75,1% (nhanh 4,01x) | Đang cải thiện *(Target ≤ 20,00 ms)* |
| Số dòng DB đọc mỗi lượt va chạm tranh ghế (K3 DB Rows / req) | 289,27 rows/req | 1,05 rows/req | -99,6% (giảm 275,50x) | Đạt Target (≤ 10,00) |
| Mức chiếm dụng CPU PostgreSQL giờ cao điểm (K6 DB CPU %) | 23,63% | 3,93% | -83,4% (nhẹ hơn 6,01x) | Đạt Target (≤ 10,00%) |

---

## C. Mở rộng hệ thống đa node sau Nginx Load Balancer

### 1. Vấn đề
#### a. Giới hạn tài nguyên đơn node và điểm lỗi đơn lẻ (SPOF)
Kiến trúc Phase 1 chỉ chạy 1 container API kết nối vào PostgreSQL. Toàn bộ lưu lượng đều dồn vào giới hạn CPU/RAM của một node duy nhất, và nếu node này gặp sự cố thì toàn bộ dịch vụ gián đoạn.

#### b. Yêu cầu nhất quán trạng thái khi nhân bản nhiều API server
Nếu chỉ nhân bản thêm container API mà vẫn lưu trạng thái phiên hoặc cache rời rạc trong RAM từng node, khách hàng gửi 2 request liên tiếp vào 2 node khác nhau sẽ gặp lỗi không khớp trạng thái giữ ghế hoặc dữ liệu cũ.

### 2. Giải pháp
#### a. Chuyển toàn bộ tầng API sang kiến trúc Stateless
- Đưa toàn bộ trạng thái dùng chung (L2 Cache, Atomic Seat Hold, Bucket4j Rate Limit, JWT Blacklist, Redis Streams) ra Redis và lưu dữ liệu giao dịch chính thức tại PostgreSQL.
- Đồng bộ vô hiệu hóa L1 Cache giữa các node qua Redis Pub/Sub (`cluster/**`).
- **Lý do:** Mọi API node đều tương đương nhau, cho phép thêm/bớt node linh hoạt mà không làm lệch trạng thái người dùng.

#### b. Cân bằng tải và Failover bằng Nginx Load Balancer
- Cấu hình **Nginx** làm Reverse Proxy & Load Balancer phía trước cụm 2–3 container API trong `compose.yaml`, dùng thuật toán **`least_conn`** (ưu tiên đẩy request vào node đang có ít kết nối mở nhất).
- Khi một API node ngừng phản hồi, Nginx tự động loại node đó khỏi vòng điều phối và chuyển lưu lượng sang các node khỏe mạnh còn lại (**Failover**).
- Bổ sung bộ kiểm thử tự động `CacheIT` (kiểm chứng hit/miss, TTL, eviction, stampede, fallback khi ngắt Redis) và kịch bản đo tải `load-test/read-path.js`.

### 3. Kết quả đạt được

| Chỉ số đo lường (`R7.1`, `T2.1`) | Baseline (`21eec61ddf`) | Final (`5650dd8193`) | Cải thiện | Đánh giá |
|---|---:|---:|---|---|
| Tổng thông lượng phục vụ giờ cao điểm (K6 RPS) | 27,93 req/s | 238,93 req/s | +755,4% (8,55x) | Đang cải thiện *(Target ≥ 350,00)* |
| Hiệu suất xử lý trên mỗi nhân CPU giờ cao điểm (K6 req / CPU-s) | 10,14 req/CPU-s | 261,19 req/CPU-s | +2.475,8% (25,76x) | Đạt Target (≥ 150,00) |
| Hiệu suất phần cứng tầng đọc (K1 req / CPU-s) | 472,51 req/CPU-s | 1.308,13 req/CPU-s | +176,8% (2,77x) | Đạt Target (≥ 600,00) |
| Độ ổn định cụm 2 node sau Nginx (A/B 10–150 VUs, 3 lượt/mức) | Chưa có cụm đa node | 2.549 – 2.589 req/s, 0,0% lỗi | Xác nhận stateless & failover | Đạt Target (= 0,0% lỗi) |

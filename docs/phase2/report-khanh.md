# BÁO CÁO CẢI TIẾN PHASE 2 — THÀNH VIÊN 3 (SECURITY, RUNTIME & QA)
*(Phiên bản trình bày theo 4 nhóm hướng cải tiến A → D — Số liệu đối chứng Baseline `21eec61ddf` vs Final `5650dd8193`)*

---

## A. Chống tấn công DoS Auth và gia cố bảo mật xác thực

### 1. Vấn đề
#### a. Lỗ hổng tấn công BCrypt DoS do thiếu Rate Limiting
Trong hệ thống ban đầu, hai endpoint công khai `/api/v1/auth/login` và `/api/v1/auth/register` không có cơ chế giới hạn tần suất truy cập. Mỗi request đăng nhập đều phải truy vấn PostgreSQL và thực thi BCrypt (thuật toán cố tình tốn CPU để chống dò mật khẩu). Kẻ tấn công có thể liên tục gửi request đăng nhập sai ở tốc độ cao để đẩy CPU tầng API lên bão hòa (**60,63% – 63,68%**), khiến độ trễ của khách hàng thật vọt lên hơn **10 giây** và thông lượng phục vụ giảm mạnh.

#### b. JWT Stateless không thể thu hồi tức thì
JWT truyền thống hoạt động theo mô hình stateless: server chỉ kiểm tra chữ ký và thời hạn sống (`expiresAt`) mà không lưu trạng thái token. Khi người dùng đăng xuất hoặc token bị đánh cắp, hệ thống không có cách nào vô hiệu hóa token trước khi nó tự hết hạn (tối đa 1 giờ).

#### c. Hạn chế về chính sách mật khẩu, JWT Secret và Security Headers
- Hệ thống cũ chỉ cho phép mật khẩu dài **8–16 ký tự**, không đạt chuẩn NIST SP 800-63B (hỗ trợ passphrase dài). Đồng thời, BCrypt thuần cắt cụt đầu vào ở 72 bytes nên không thể chỉ nâng giới hạn độ dài mà giữ nguyên BCrypt.
- File cấu hình cục bộ (`application-local.yml`) còn chứa sẵn chuỗi JWT Secret mặc định, tiềm ẩn rủi ro giả mạo token nếu triển khai nhầm cấu hình.
- Cấu hình bảo mật chưa thiết lập CORS tập trung và chưa đầy đủ HTTP Security Headers.

### 2. Giải pháp
#### a. Rate Limiting bằng Bucket4j kết hợp Redis (Token Bucket & Fail-closed)
- Đặt bộ lọc giới hạn tần suất ngay tại tầng Spring Security Filter — **trước** khi request chạm vào Controller, PostgreSQL và `PasswordEncoder`.
- Áp dụng thuật toán **Token Bucket** với hạn mức **10 token / 60 giây theo từng địa chỉ IP** riêng cho `/login` và `/register`; request vượt hạn mức nhận ngay **HTTP 429 Too Many Requests** kèm header `Retry-After`.
- Lưu trạng thái quota tập trung trên **Redis** để các API node sau Nginx dùng chung một bộ đếm, tránh bị vượt giới hạn bằng cách gửi luân phiên qua nhiều node.
- Áp dụng cơ chế **Fail-closed**: khi Redis gặp sự cố, trả **HTTP 503 Service Unavailable** cho luồng xác thực thay vì mở toang lớp bảo vệ.
- **Lý do:** Loại bỏ lưu lượng tấn công ở chi phí cực thấp trước khi phát sinh phép tính băm mật khẩu hay truy vấn DB.

![Lớp bảo vệ biên Rate Limiting Bucket4j + Redis và JWT Blacklist](images/khanh_fig1_security_flow.png)

#### b. Thu hồi JWT tức thì bằng Redis Blacklist (`jti`)
- Gắn mã định danh duy nhất `jti` (JWT ID) vào mỗi token phát hành và bổ sung endpoint `POST /api/v1/auth/logout`.
- Khi người dùng đăng xuất, hệ thống trích xuất `jti` và lưu vào **Redis Blacklist** với TTL bằng đúng thời gian sống còn lại của token; khi token hết hạn tự nhiên, Redis tự động giải phóng bộ nhớ.
- Bổ sung Filter kiểm tra Blacklist trên mọi request cần xác thực (trả **HTTP 401 Unauthorized** nếu token đã bị thu hồi; áp dụng Fail-closed khi Redis lỗi).
- **Lý do:** Giữ được tốc độ truy xuất nhanh và đồng bộ đa node của Redis mà chỉ cần lưu danh sách token đã thu hồi thay vì toàn bộ phiên đăng nhập.

#### c. Nâng cấp mật khẩu chuẩn NIST (PBKDF2), bảo vệ JWT Secret và Security Headers
- Mở rộng độ dài mật khẩu lên **8–128 ký tự Unicode** (chuẩn NIST SP 800-63B), chuyển thuật toán mặc định cho mật khẩu mới sang **PBKDF2** (không bị giới hạn 72 bytes) và dùng `DelegatingPasswordEncoder` để tương thích ngược với tài khoản cũ dùng BCrypt.
- Xóa hoàn toàn JWT Secret hardcode khỏi mã nguồn, nạp từ biến môi trường và áp dụng cơ chế **Fail-fast**: kiểm tra độ dài tối thiểu **32 bytes (256 bits)** lúc khởi động, thiếu hoặc yếu thì dừng ứng dụng ngay.
- Cấu hình CORS tập trung và kích hoạt đầy đủ HTTP Security Headers (`CSP`, `HSTS`, `X-Frame-Options`, `X-Content-Type-Options: nosniff`).

### 3. Kết quả đạt được

![Biểu đồ hiệu quả chống tấn công BCrypt DoS trên kịch bản K5 — Nhóm A](images/khanh_fig2_dos_protection.png)

| Chỉ số đo lường (K5 — Security Audit & DoS) | Baseline (`21eec61ddf`) | Final (`5650dd8193`) | Cải thiện | Đánh giá |
|---|---:|---:|---|---|
| Tỷ lệ chặn tấn công BCrypt DoS bằng HTTP 429 (`S1.1`) | 0,00% | 99,40% | +99,40% | Đạt Target (≥ 95,00%) |
| Mức chiếm dụng CPU API khi bị tấn công BCrypt DoS (`S1.1`) | 60,63% | 6,25% | -89,7% (nhẹ hơn 9,70x) | Đạt Target (≤ 25,00%) |
| Độ trễ p95 của khách hàng thật khi bị tấn công DoS (`S1.1`) | 10.181,83 ms | 10,88 ms | -99,9% (nhanh 935,83x) | Đạt Target (≤ 50,00 ms) |
| Thông lượng phục vụ khách hàng thật khi bị tấn công (`S1.1`) | 19,10 req/s | 40,00 req/s | +109,4% (2,09x) | Đạt Target (≥ 40,00 req/s) |
| Tỷ lệ chặn 401 ngay khi dùng lại JWT vừa gọi `/logout` (`S2.1`) | 0,00% | 100,00% | +100,00% | Đạt Target (= 100,00%) |
| Tỷ lệ đăng ký thành công mật khẩu chuẩn NIST > 16 ký tự (`S3.1`) | 0,00% | 100,00% | +100,00% | Đạt Target (= 100,00%) |
| Tỷ lệ đầy đủ HTTP Security Headers (`nosniff`, `Frame`, `CSP`) (`S3.1`) | 100,00% | 100,00% | Giữ nguyên | Đạt Target (= 100,00%) |

---

## B. Tối ưu hiệu năng Runtime: Virtual Threads, HikariCP, JDBC Batching và GZIP

### 1. Vấn đề
#### a. Nút thắt Platform Thread khi chờ I/O
Ở cấu hình mặc định, mỗi request HTTP chiếm một Platform Thread gắn trực tiếp với một OS Thread. Khi request chờ kết quả I/O từ PostgreSQL hoặc Redis, thread vẫn bị giữ nguyên và không làm việc khác được, làm tăng bộ nhớ và nhanh chóng tạo hàng đợi khi số kết nối đồng thời tăng cao.

#### b. Nút thắt Connection Pool HikariCP mặc định
HikariCP mặc định chỉ có **10 kết nối** tới PostgreSQL với `connectionTimeout = 30 giây`. Dưới tải cao (như kịch bản hỗn hợp K6), hàng chục request phải xếp hàng chờ 10 kết nối; khi nghẽn kéo dài sẽ phát sinh hàng loạt `ConnectionTimeoutException` (ghi nhận tới **816 lần timeout** ở vòng đo trung gian B6).

#### c. Chi phí giao tiếp SQL và truyền tải JSON lớn
- Khi lưu đơn đặt nhiều ghế (ví dụ 8 ghế), Hibernate mặc định bắn 8 câu lệnh `INSERT` riêng rẽ thay vì gom batch.
- Các API trả danh sách phim, lịch chiếu, sơ đồ ghế và lịch sử đặt vé truyền JSON nguyên bản không nén, làm tăng dung lượng băng thông mạng trên mỗi phản hồi (K1 trung bình **7.659 Bytes**, K6 trung bình **530.237 Bytes**).

### 2. Giải pháp
#### a. Kích hoạt Java 21 Virtual Threads
- Bật `spring.threads.virtual.enabled=true` để Tomcat và tầng xử lý sử dụng Virtual Thread nhẹ do JVM quản lý.
- **Lý do:** Khi Virtual Thread chờ thao tác I/O DB/Redis, JVM tự tách khỏi Carrier Thread để phục vụ request khác, nâng khả năng xử lý đồng thời mà không tốn nhiều OS Thread.

#### b. Tinh chỉnh HikariCP Connection Pool
- Mở rộng `maximumPoolSize` từ **10 lên 50**, đặt `minimumIdle = 15` và hạ `connectionTimeout` từ **30 giây xuống 3 giây**.
- **Lý do:** Giải phóng nút thắt kết nối giữa API và PostgreSQL, đồng thời phát hiện lỗi sớm thay vì treo request hàng chục giây khi pool quá tải.

#### c. Bật Hibernate JDBC Batching và nén Tomcat GZIP
- Cấu hình `hibernate.jdbc.batch_size = 25` kèm `order_inserts` để gom các câu lệnh `INSERT` tương thích (như lưu nhiều ghế trong 1 đơn) thành 1 batch duy nhất.
- Bật nén **GZIP** tại Tomcat cho các phản hồi JSON có kích thước từ **512 bytes** trở lên.
- **Lý do:** Giảm số vòng giao tiếp mạng với DB và cắt giảm khoảng 2/3 dung lượng truyền tải HTTP (đồng thời đo kiểm A/B để kiểm soát đánh đổi CPU khi nén).

### 3. Kết quả đạt được

| Chỉ số đo lường (`S4.1`) | Baseline (`21eec61ddf`) | Final (`5650dd8193`) | Cải thiện | Đánh giá |
|---|---:|---:|---|---|
| Dung lượng phản hồi đọc trung bình K1 (GZIP) | 7.659 Bytes | 2.578 Bytes | -66,3% (nhỏ hơn 2,97x) | Đang cải thiện *(Target ≤ 2.000 B)* |
| Dung lượng phản hồi hỗn hợp trung bình K6 (GZIP) | 530.237 Bytes | 177.080 Bytes | -66,6% (nhỏ hơn 2,99x) | Cải thiện mạnh |
| Độ trễ đọc giờ cao điểm K6 Read p95 | 17.692,83 ms | 1.279,51 ms | -92,8% (nhanh 13,83x) | Đang cải thiện *(Target ≤ 30,00 ms)* |
| Số lần cạn kết nối HikariCP Timeout (so với đỉnh nghẽn B6) | 816 lần (B6) | 0 lần | -100,0% | Đạt Target (= 0) |

---

## C. Tối ưu tài nguyên JVM và Docker Container

### 1. Vấn đề
#### a. JVM không nhận diện giới hạn cgroups của Container
Khi chạy trong Docker Container (giới hạn 1.024 MiB RAM, 2 vCPU) mà không cấu hình cờ container, JVM có thể ước lượng Heap dựa trên RAM máy chủ vật lý. Trong thực nghiệm tải nặng, tổng bộ nhớ vật lý (RSS) của tiến trình Java đạt **1.100,9 MiB** ở Baseline và từng vọt lên **1.665,8 MiB** ở vòng B4, dẫn đến nguy cơ bị hệ điều hành chấm dứt đột ngột (`OOMKilled`).

#### b. Giữ bộ nhớ sau cao điểm và phình Native Memory
- Thu gom rác (GC) không tự động trả ngay RAM đã cấp phát về hệ điều hành nếu không có cơ chế thu gọn định kỳ.
- Trong môi trường Linux, glibc có thể tạo nhiều Memory Arena khi nhiều thread cấp phát đồng thời, làm tăng Native Memory và đẩy RSS lên cao dù Java Heap chưa đầy.
- `Dockerfile` cũ chưa tối ưu phân tầng cache cho Maven dependencies nên tốn thời gian build lại từ đầu.

### 2. Giải pháp
#### a. Giới hạn tài nguyên Docker và ngân sách Heap JVM
- Áp dụng `-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError` để JVM đọc đúng hạn mức cgroups (với container 1.024 MiB, Heap tối đa khoảng 768 MiB, phần còn lại dành cho Non-heap/Native Memory) và thoát rõ ràng nếu gặp OOM.
- Tối ưu `Dockerfile` theo mô hình multi-stage/phân tầng để tái sử dụng cache dependencies của Maven.

#### b. Tối ưu G1GC kết hợp Periodic GC và kiểm soát Native Memory
- Sử dụng **G1GC** (`-XX:+UseG1GC`) kết hợp **Periodic GC (15 giây)** để chủ động thu gọn vùng nhớ dư và trả RAM về hệ điều hành khi tải giảm.
- Siết chặt vùng nhớ ngoài Heap bằng `MALLOC_ARENA_MAX=2`, `-XX:MaxMetaspaceSize=160m` và `-XX:MaxDirectMemorySize=128m`.
- **Lý do:** Kiểm soát đồng thời cả Heap lẫn Native Memory, giữ RSS ổn định dưới ngưỡng an toàn của container.

### 3. Kết quả đạt được

![Biểu đồ hiệu quả tối ưu Runtime, GZIP và tài nguyên JVM Container — Nhóm B & C](images/khanh_fig3_jvm_gzip.png)

| Chỉ số đo lường (`S4.2`) | Baseline (`21eec61ddf`) | Final (`5650dd8193`) | Cải thiện | Đánh giá |
|---|---:|---:|---|---|
| Bộ nhớ RAM RSS đỉnh của Java API dưới tải nặng (K6) | 1.100,9 MiB | 747,5 MiB | -32,1% (giảm 353,4 MiB) | Đạt Target (≤ 950,0 MiB) |
| Hiệu suất phần cứng tầng đọc trên 4-vCPU (K1 req / CPU-sec) | 472,51 req/CPU-s | 1.308,13 req/CPU-s | +176,8% (2,77x) | Đạt Target (≥ 600,00) |

---

## D. Giám sát Observability, k6 Open Model, Kiểm thử kiến trúc và Đối chứng A/B

### 1. Vấn đề
#### a. Thiếu khả năng quan sát hệ thống khi nghẽn tải
Hệ thống ban đầu chỉ có endpoint health check cơ bản. Khi độ trễ `p95`/`p99` tăng vọt, không có số liệu nội tại (HTTP, HikariCP pool, JDBC, GC pause, Cache Hit/Miss) để xác định nguyên nhân gốc rễ.

#### b. Kịch bản k6 Closed Model gây sai lệch điểm bão hòa
Bộ kiểm thử cũ dùng Closed Model (VU chờ phản hồi xong mới gửi tiếp), gây hiện tượng **Coordinated Omission**: khi server chậm đi, bộ sinh tải tự động gửi ít request hơn, che giấu điểm bão hòa và độ trễ đuôi thực tế. Ngoài ra, script dọn dữ liệu xóa cứng cũ không còn tương thích sau khi Booking chuyển sang Soft Delete.

#### c. Khoảng trống kiểm thử kiến trúc và thiếu quy trình đối chứng chuẩn
- `ApplicationSmokeTest` tắt module Booking và `ArchitectureTest` chưa chặn hoàn toàn việc module khác phụ thuộc vào class implementation nội bộ.
- Các lượt đo trước đây chưa cố định commit, phiên bản PostgreSQL và số lượt chạy lặp lại để đối chứng khách quan.

### 2. Giải pháp
#### a. Xây dựng hệ thống Observability (Micrometer, Prometheus, Grafana & MDC)
- Kích hoạt `/actuator/prometheus` thu thập đầy đủ HTTP metrics, HikariCP active/pending/timeout, JVM GC pause và Cache hit/miss, kết hợp dashboard Grafana.
- Triển khai `RequestIdFilter` (gắn `requestId` vào MDC log xuyên suốt vòng đời request) và `SlowRequestLoggingFilter`.
- **Lý do:** Mọi điều chỉnh qua 8 vòng thực nghiệm (`B1` → `B8`) đều dựa trên bằng chứng đo đạc (ví dụ phát hiện 816 HikariCP timeout ở B6 để xử lý dứt điểm về 0).

#### b. Nâng cấp bộ đo `load_test_v2` sang Open Model & Step-Plateau
- Chuyển toàn bộ 6 kịch bản `K1`–`K6` sang **Open Model** (`constant-arrival-rate` và `ramping-arrival-rate`), bổ sung bài đo tranh chấp nhiều vòng, hỗn hợp 80/15/5, tải đột biến và cập nhật `verify-invariants.sql` / cleanup tương thích Soft Delete.
- Thiết kế khảo sát **Step-Plateau** tăng tải theo từng bậc để tách rõ **Peak RPS** (đỉnh thông lượng vật lý) và **Max SLA RPS** (đỉnh thông lượng vẫn giữ chuẩn độ trễ và tỷ lệ lỗi).

#### c. Chuẩn hóa quy trình đo A/B và siết chặt ArchUnit / Smoke Test
- Cố định môi trường Kaggle 4-vCPU, PostgreSQL 16.16, cùng bộ dữ liệu, chạy lặp **3 lượt/mức tải** và lấy **Median**; xây dựng ma trận A/B (`run-t31-kaggle.py`) đánh giá độc lập 5 cấu hình (`runtime-baseline`, `virtual-threads`, `hikari-30`, `gzip`, `two-nodes`) trên 5 mức VU (10 đến 150 VUs).
- Bật lại module Booking trong `ApplicationSmokeTest` và bổ sung luật `ArchitectureTest` cấm truy cập vào implementation nội bộ giữa các module.

### 3. Kết quả đạt được

![Biểu đồ kết quả đo đối chứng độ trễ đuôi p99 và đỉnh trần — Nhóm D](images/khanh_fig4_tail_latency.png)

| Chỉ số đo lường (`S5.1`, `S6.1`, `S7.1`, `T3.1`) | Baseline (`21eec61ddf`) | Final (`5650dd8193`) | Cải thiện | Đánh giá |
|---|---:|---:|---|---|
| Trạng thái xuất Prometheus Metrics (`1 = Đã bật`) (`S5.1`) | 0 | 1 | Đã kích hoạt | Đạt Target (= 1) |
| Số kịch bản k6 Open-Model chạy hoàn chỉnh (`K1`–`K6`) (`S6.1`) | 6 kịch bản | 6 kịch bản | Nâng cấp Open Model | Đạt Target (= 6) |
| Tỷ lệ vượt qua kiểm tra toàn vẹn DB (`verify-invariants.sql`) (`S6.1`) | 100,0% | 100,0% | Giữ nguyên | Đạt Target (= 100,0%) |
| Bộ test `ArchitectureTest` + `ApplicationSmokeTest` + Observability (`S7.1`) | Chưa bật đủ | 36/36 (100,0%) | Đạt toàn bộ | Đạt Target (= 100,0%) |
| Tỷ lệ lỗi kỹ thuật HTTP 5xx / Timeout (K6 & ma trận A/B) (`T3.1`) | 0,0% | 0,0% | 0 lỗi trên mọi mức tải | Đạt Target (= 0,0%) |
| Độ trễ đuôi đọc giờ cao điểm K6 Read p99 (`T3.1`) | 20.721,07 ms | 1.646,79 ms | -92,1% (nhanh 12,58x) | Cải thiện mạnh |
| Độ trễ đuôi đặt vé giờ cao điểm K6 Book p99 (`T3.1`) | 17.197,56 ms | 594,58 ms | -96,5% (nhanh 28,92x) | Cải thiện mạnh |
| Đỉnh thông lượng hỗn hợp K6 Peak RPS (`T3.1`) | 49,58 req/s | 207,08 req/s | +317,7% (4,18x) | Cải thiện mạnh |
| Đỉnh đọc giữ chuẩn SLA K1 Max SLA RPS (`T3.1`) | 903,67 req/s | 1.698,10 req/s | +87,9% (1,88x) | Cải thiện mạnh |

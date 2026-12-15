# Đánh giá các điểm yếu của Phase 1 và đề xuất cải thiện cho Phase 2

**Dự án:** Cinema Backend (`cinema-backend`)

---

## Phần I. Các điểm yếu và lỗ hổng ở Phase 1

### 1. Cơ sở dữ liệu và hiệu năng truy vấn

- **N+1 query ở lịch sử đặt vé ([BookingRepositoryAdapter.java](../../../src/main/java/com/example/cinema/modules/booking/data/BookingRepositoryAdapter.java)):**  
  `findAllByUserId()` chạy 1 query lấy toàn bộ booking của user, sau đó lặp gọi `bookingSeatJpaRepository.findAllByBookingId()` cho từng đơn, dù [BookingSummaryResponse.java](../../../src/main/java/com/example/cinema/modules/booking/api/BookingSummaryResponse.java) không hiển thị danh sách ghế. User có 100 đơn sẽ phát sinh 101 câu SQL/request.
- **N+1 query khi kiểm tra ghế trống ([BookingService.java](../../../src/main/java/com/example/cinema/modules/booking/business/BookingService.java)):**  
  `validateSeatAvailable()` dùng vòng `for` gọi `existsByShowtimeIdAndSeatId()` từng ghế một. Đặt 8 ghế tạo ra 8 round-trip SQL nối tiếp nhau ngay trong lúc đang giữ transaction.
- **N+1 query ở danh sách phòng chiếu Admin ([AdminTheaterController.java](../../../src/main/java/com/example/cinema/modules/theater/api/AdminTheaterController.java)):**  
  `listAuditoriums()` gọi `auditoriumService.findSeats()` riêng cho từng phòng, tạo ra $1 + N$ truy vấn.
- **Nạp thừa và nạp lặp danh sách ghế ([ShowtimeService.java](../../../src/main/java/com/example/cinema/modules/theater/business/ShowtimeService.java), [BookingService.java](../../../src/main/java/com/example/cinema/modules/booking/business/BookingService.java)):**  
  `ShowtimeService.toSnapshot()` luôn gọi `seatRepository.findByAuditoriumId()` nạp toàn bộ 150–300 ghế của phòng lên RAM, trong khi khách chỉ đặt 1–8 ghế. Ngay sau đó `createBooking()` lại gọi `getSeatSnapshots()` truy vấn bảng `seats` lần thứ hai cho các ghế đó, làm tốn bộ nhớ Heap và tăng GC pause.
- **Tạo nhiều đối tượng trung gian ở API xem sơ đồ ghế ([ShowtimeSeatController.java](../../../src/main/java/com/example/cinema/modules/booking/api/ShowtimeSeatController.java), [BookingService.java](../../../src/main/java/com/example/cinema/modules/booking/business/BookingService.java)):**  
  Endpoint `GET /api/v1/showtimes/{id}/seats` chạy 3 query SQL và cấp phát hàng trăm object tạm (`SeatSnapshot`, `SeatAvailability`, `SeatResponse`) trên mỗi request, làm tăng độ trễ `p95`/`p99` khi tải đọc cao.
- **Thiếu Partial Index và lọc trạng thái trên RAM ([V4__create_movies.sql](../../../src/main/resources/db/migration/V4__create_movies.sql), [ShowtimeService.java](../../../src/main/java/com/example/cinema/modules/theater/business/ShowtimeService.java)):**  
  Bảng `movies` thiếu partial index cho `WHERE deleted_at IS NULL` và index hiện tại chưa khớp thứ tự sắp xếp `created_at DESC, id DESC`. Bảng `showtimes` tải toàn bộ bản ghi về rồi dùng Java Stream lọc `status == SCHEDULED` thay vì lọc bằng `WHERE` trong SQL.
- **Không có tầng Cache ([application.yml](../../../src/main/resources/application.yml), [MovieService.java](../../../src/main/java/com/example/cinema/modules/movie/business/MovieService.java), [ShowtimeService.java](../../../src/main/java/com/example/cinema/modules/theater/business/ShowtimeService.java)):**  
  Hệ thống chưa dùng Caffeine hay Redis. Toàn bộ request đọc phim, lịch chiếu và sơ đồ ghế đều truy vấn trực tiếp xuống PostgreSQL.
- **Thiếu phân trang ([BookingController.java](../../../src/main/java/com/example/cinema/modules/booking/api/BookingController.java), [AdminTheaterController.java](../../../src/main/java/com/example/cinema/modules/theater/api/AdminTheaterController.java)):**  
  `GET /api/v1/bookings` và `GET /api/v1/admin/auditoriums` trả toàn bộ danh sách không giới hạn `page`/`size`, khiến payload phình lớn và dễ gây tràn bộ nhớ khi dữ liệu tăng.

---

### 2. Xử lý đồng thời và tranh chấp khóa

- **Khóa độc quyền trên cả dòng suất chiếu ([ShowtimeService.java](../../../src/main/java/com/example/cinema/modules/theater/business/ShowtimeService.java), [ShowtimeJpaRepository.java](../../../src/main/java/com/example/cinema/modules/theater/data/ShowtimeJpaRepository.java)):**  
  `lockShowtimeForBooking()` dùng `SELECT * FROM showtimes WHERE id = :id FOR UPDATE`. Mọi request đặt các ghế khác nhau trong cùng một suất chiếu vẫn bị ép xếp hàng tuần tự từng giao dịch một.
- **Transaction kéo dài ([BookingService.java](../../../src/main/java/com/example/cinema/modules/booking/business/BookingService.java)):**  
  Toàn bộ `createBooking()` nằm trong một `@Transactional`, giữ kết nối DB từ lúc validate input, nạp toàn bộ ghế phòng, tính tiền cho đến khi insert xong 2 bảng, khiến HikariCP nhanh chóng cạn kết nối.
- **Cấu hình Pool, Batching và GZIP để mặc định ([application.yml](../../../src/main/resources/application.yml)):**  
  HikariCP mặc định 10 kết nối dễ gặp `ConnectionTimeoutException`; Hibernate chưa cấu hình `hibernate.jdbc.batch_size` nên chèn 8 ghế thành 8 câu `INSERT` rời; Tomcat chưa bật nén GZIP cho JSON lớn.
- **Sai mã lỗi khi tranh chấp cùng một ghế ([BookingRepositoryAdapter.java](../../../src/main/java/com/example/cinema/modules/booking/data/BookingRepositoryAdapter.java), [BookingExceptionHandler.java](../../../src/main/java/com/example/cinema/modules/booking/api/BookingExceptionHandler.java), [GlobalExceptionHandler.java](../../../src/main/java/com/example/cinema/shared/api/GlobalExceptionHandler.java)):**  
  Xung đột `uq_booking_seat_per_showtime` không được bắt trong `BookingRepositoryAdapter.save()` nên rơi vào `GlobalExceptionHandler` trả HTTP `500`, còn lỗi kiểm tra ghế trả HTTP `400` dạng plain text thay vì JSON `409 SEAT_ALREADY_BOOKED`.

---

### 3. Logic nghiệp vụ, chuẩn API và kiểm thử

- **Hủy vé xóa cứng ([BookingService.java](../../../src/main/java/com/example/cinema/modules/booking/business/BookingService.java), [BookingRepositoryAdapter.java](../../../src/main/java/com/example/cinema/modules/booking/data/BookingRepositoryAdapter.java)):**  
  `cancelBooking()` gọi `deleteById()` xóa vĩnh viễn dữ liệu trong `booking_seats` và `bookings`, làm mất lịch sử giao dịch.
- **Thiếu cột trạng thái hủy và quy tắc 30 phút ([V6__create_booking_tables.sql](../../../src/main/resources/db/migration/V6__create_booking_tables.sql), [BookingService.java](../../../src/main/java/com/example/cinema/modules/booking/business/BookingService.java)):**  
  Bảng `bookings` và `booking_seats` thiếu các cột `status`, `cancelled_at`, `released_at` (script [verify-contention.sql](../../../load-test/verify-contention.sql) không chạy được). Luồng hủy không kiểm tra mốc tối thiểu 30 phút trước giờ chiếu và không khóa dòng booking khi hủy để chặn 2 request `DELETE` chạy đồng thời.
- **Thiếu `Idempotency-Key` ([BookingController.java](../../../src/main/java/com/example/cinema/modules/booking/api/BookingController.java), [BookingService.java](../../../src/main/java/com/example/cinema/modules/booking/business/BookingService.java)):**  
  `POST /api/v1/bookings` chưa nhận header `Idempotency-Key`. Khi mạng rớt sau lúc server đã commit, client retry sẽ bị lỗi trùng ghế hoặc phát sinh đơn lặp.
- **Thiếu API quản trị và mã đặt vé ([BookingController.java](../../../src/main/java/com/example/cinema/modules/booking/api/BookingController.java), [BookingEntity.java](../../../src/main/java/com/example/cinema/modules/booking/data/BookingEntity.java)):**  
  Chưa có endpoint cho Admin xem/lọc toàn bộ booking theo trạng thái, user hoặc suất chiếu; bảng `bookings` chưa có trường `booking_code`.
- **Lệch chuẩn phản hồi JSON ([BookingController.java](../../../src/main/java/com/example/cinema/modules/booking/api/BookingController.java), [BookingExceptionHandler.java](../../../src/main/java/com/example/cinema/modules/booking/api/BookingExceptionHandler.java)):**  
  API Booking trả thẳng object/list trần thay vì bọc trong `{ data: ... }` giống module Movie; lỗi nghiệp vụ trả chuỗi plain text thay vì `ErrorResponse`.
- **Khoảng trống kiểm thử và tài liệu ([ApplicationSmokeTest.java](../../../src/test/java/com/example/cinema/e2e/ApplicationSmokeTest.java), [ArchitectureTest.java](../../../src/test/java/com/example/cinema/architecture/ArchitectureTest.java), [booking_requirements.md](../../phase1/booking_requirements.md)):**  
  - `booking_requirements.md` mục 9 vẫn ghi controller nhận `userId` từ client trong khi code lấy từ principal.
  - `ApplicationSmokeTest.java` đang tắt module Booking.
  - `ArchitectureTest.java` chưa giới hạn chỉ cho phép phụ thuộc vào public business interface giữa các module.
  - Chưa có integration test thật cho tranh chấp cùng ghế, rollback đa ghế khi có 1 ghế trùng và hủy vé đồng thời.

---

### 4. Lỗ hổng bảo mật

| Mức độ | Lỗ hổng | Vị trí file | Chi tiết kỹ thuật & Rủi ro |
| :---: | :--- | :--- | :--- |
| **Cao** | **Thiếu Rate Limiting trên Auth (BCrypt DoS)** | [SecurityConfig.java](../../../src/main/java/com/example/cinema/config/SecurityConfig.java), [AuthController.java](../../../src/main/java/com/example/cinema/modules/identity/api/AuthController.java) | `/api/v1/auth/login` và `/api/v1/auth/register` không giới hạn tần suất. Mỗi lần băm BCrypt (`cost=10`) tốn 70–100 ms CPU; 50–100 request đăng nhập sai/giây đủ chiếm 100% CPU trên 4 vCPU mà không cần tài khoản hợp lệ. |
| **Cao** | **Hardcode JWT Secret ở profile `local`** | [application-local.yml](../../../src/main/resources/application-local.yml) | Lưu sẵn chuỗi `local-only-change-me-...` trong repo. Nếu deploy nhầm profile `local`, kẻ tấn công có thể tự ký JWT giả với quyền `ADMIN`. |
| **Trung bình** | **Không có cơ chế thu hồi JWT (`/logout`)** | [SecurityConfig.java](../../../src/main/java/com/example/cinema/config/SecurityConfig.java), [JwtTokenService.java](../../../src/main/java/com/example/cinema/config/JwtTokenService.java) | Xác thực stateless hoàn toàn, chưa có API `/api/v1/auth/logout` và chưa có Redis Blacklist. Token bị lộ vẫn hợp lệ cho tới hết `expiresAt` (mặc định 1 giờ). |
| **Trung bình** | **Thiếu CORS và HTTP Security Headers** | [SecurityConfig.java](../../../src/main/java/com/example/cinema/config/SecurityConfig.java) | Chưa cấu hình CORS tập trung và thiếu các header `Content-Security-Policy`, `X-Frame-Options`, `HSTS`, `X-Content-Type-Options` (nguy cơ Clickjacking, MIME sniffing). |
| **Thấp** | **Giới hạn mật khẩu tối đa 16 ký tự** | [AccountPolicy.java](../../../src/main/java/com/example/cinema/modules/identity/business/AccountPolicy.java) | Chặn mật khẩu dài quá 16 ký tự, không đạt khuyến nghị NIST SP 800-63B (tối thiểu 64 ký tự), cản trở dùng passphrase hoặc trình quản lý mật khẩu. |

---

### 5. Hạ tầng triển khai, giám sát và đo tải

- **Kiến trúc đơn node ([compose.yaml](../../../compose.yaml)):** Chỉ chạy 1 container API, không có Load Balancer → trần chịu tải bị bó ở 1 tiến trình (~450–500 req/s) và tồn tại điểm lỗi đơn lẻ (SPOF).
- **Ghi đơn hoàn toàn đồng bộ ([BookingController.java](../../../src/main/java/com/example/cinema/modules/booking/api/BookingController.java), [BookingService.java](../../../src/main/java/com/example/cinema/modules/booking/business/BookingService.java)):** Mọi `POST /bookings` đều ghi trực tiếp xuống PostgreSQL, không có hàng đợi đệm (Queue) hấp thụ khi tải tăng đột biến (Spike Load).
- **Thiếu cờ JVM container và chưa tận dụng Docker layer cache ([Dockerfile](../../../Dockerfile)):** Lệnh `java -jar` chưa có `-XX:+UseContainerSupport`, `-XX:MaxRAMPercentage=75.0`, `-XX:+UseG1GC`, `-XX:+ExitOnOutOfMemoryError` nên dễ bị OOMKilled đột ngột; copy toàn bộ mã nguồn trước khi tải Maven dependencies làm chậm build CI/CD.
- **Thiếu Observability ([application.yml](../../../src/main/resources/application.yml), [GlobalExceptionHandler.java](../../../src/main/java/com/example/cinema/shared/api/GlobalExceptionHandler.java)):** Chưa xuất metrics Prometheus chi tiết (HikariCP pool, DB lock wait, GC pause), chưa gắn `requestId` vào MDC log và log lỗi bất ngờ chưa ghi đầy đủ ngữ cảnh.
- **Kịch bản đo tải k6 Phase 1 chưa sát thực tế ([booking.js](../../../load-test/booking.js), [contention.js](../../../load-test/contention.js), [run-baseline.py](../../../load-test/run-baseline.py)):**
  - `booking.js` gồm 90% GET, mỗi user gán sẵn 1 ghế riêng và mỗi POST chỉ đặt 1 ghế nên không bộc lộ tranh chấp ghế hay N+1 khi đặt 4–8 ghế.
  - `contention.js` chỉ chạy 1 lần (`iterations: 1`).
  - Dùng mô hình tải đóng (Closed Model) với `sleep 100ms`: server chậm thì k6 tự giảm tốc độ bắn request, che mất điểm bão hòa thật.
  - Liên tục xóa booking cũ nên không tạo lịch sử lớn để lộ lỗi N+1.
  - Evidence Phase 1 lưu commit `36c8922` khác HEAD, phiên bản PostgreSQL lệch giữa README (16) và compose/test (17), và số liệu CPU/RSS chưa gộp chung với latency/throughput.

---

## Phần II. Đề xuất cải thiện cho Phase 2

### 1. Cơ sở dữ liệu và bộ nhớ đệm
- Thay vòng lặp `validateSeatAvailable` bằng 1 query `WHERE seat_id IN (:seatIds)` ([BookingSeatJpaRepository.java](../../../src/main/java/com/example/cinema/modules/booking/data/BookingSeatJpaRepository.java)).
- Tách record gọn `ShowtimeMetadata` không chứa danh sách ghế cho luồng đặt/hủy vé ([ShowtimeModuleApi.java](../../../src/main/java/com/example/cinema/modules/theater/business/ShowtimeModuleApi.java), [ShowtimeService.java](../../../src/main/java/com/example/cinema/modules/theater/business/ShowtimeService.java)); giảm tạo object tạm ở `GET /seats`.
- Dùng DTO Projection + `Pageable` (`page`, `size`) cho lịch sử đặt vé và gom query ghế theo phòng ở màn hình Admin ([BookingJpaRepository.java](../../../src/main/java/com/example/cinema/modules/booking/data/BookingJpaRepository.java), [AdminTheaterController.java](../../../src/main/java/com/example/cinema/modules/theater/api/AdminTheaterController.java)).
- Tạo Partial Index trên `movies` (`WHERE deleted_at IS NULL`) và các index cho bảng `bookings`; đẩy điều kiện `status = 'SCHEDULED'` xuống SQL.
- Phân tầng Cache: **L1 Caffeine** (phim, rạp, layout ghế vật lý, tự evict khi Admin cập nhật) và **L2 Redis** (lịch chiếu theo ngày, tập ghế đã đặt).

### 2. Xử lý đồng thời và đường ghi Booking
- Đổi khóa suất chiếu ở luồng đặt vé từ `FOR UPDATE` sang Shared Lock `PESSIMISTIC_READ` (`FOR SHARE`), giữ `FOR UPDATE` cho thao tác hủy suất chiếu của Admin ([ShowtimeJpaRepository.java](../../../src/main/java/com/example/cinema/modules/theater/data/ShowtimeJpaRepository.java), [ShowtimeService.java](../../../src/main/java/com/example/cinema/modules/theater/business/ShowtimeService.java)).
- Tách validate và đọc dữ liệu tĩnh ra ngoài transaction bằng `TransactionOperations`; sắp xếp `seatIds` tăng dần để triệt tiêu Deadlock ([BookingService.java](../../../src/main/java/com/example/cinema/modules/booking/business/BookingService.java)).
- Bật Java 21 Virtual Threads (`spring.threads.virtual.enabled=true`), tăng HikariCP pool lên 30–50, bật `hibernate.jdbc.batch_size=25` và nén Tomcat GZIP ([application.yml](../../../src/main/resources/application.yml)).
- Tích hợp giữ ghế tạm thời 5 phút trên Redis bằng lệnh nguyên tử (`SETNX ... EX 300`) để giảm xung đột ghi xuống DB.

### 3. Nghiệp vụ, hợp đồng API và kiểm thử
- Migration bổ sung `booking_code`, `status`, `cancelled_at`, `released_at` và thay constraint tĩnh bằng Partial Unique Index (`WHERE released_at IS NULL`); khóa booking bằng `FOR UPDATE` khi hủy và chặn hủy < 30 phút.
- Bắt `DataIntegrityViolationException` trong [BookingRepositoryAdapter.java](../../../src/main/java/com/example/cinema/modules/booking/data/BookingRepositoryAdapter.java) để trả chuẩn JSON `409 SEAT_ALREADY_BOOKED`; bọc toàn bộ API Booking theo envelope `{ data, pagination }` và bổ sung API lọc booking cho Admin.
- Hỗ trợ header `Idempotency-Key` trên `POST /api/v1/bookings` kèm mã băm payload (TTL 24 giờ).
- Bật lại Booking trong [ApplicationSmokeTest.java](../../../src/test/java/com/example/cinema/e2e/ApplicationSmokeTest.java), siết chặt [ArchitectureTest.java](../../../src/test/java/com/example/cinema/architecture/ArchitectureTest.java) và bổ sung integration test cho tranh chấp ghế, rollback đa ghế, hủy đồng thời và query-count.

### 4. Bảo mật
- Tích hợp Rate Limiting (Bucket4j + Redis) giới hạn 5–10 request/phút theo IP trên `/api/v1/auth/login` và `/api/v1/auth/register`, trả HTTP `429`.
- Bổ sung `POST /api/v1/auth/logout` kết hợp Redis Blacklist theo TTL còn lại của JWT.
- Nâng giới hạn độ dài mật khẩu theo chuẩn NIST SP 800-63B (≥ 64 ký tự), bỏ phụ thuộc secret hardcode, cấu hình CORS và đầy đủ HTTP Security Headers trong [SecurityConfig.java](../../../src/main/java/com/example/cinema/config/SecurityConfig.java).

### 5. Hạ tầng, giám sát và bộ đo tải
- Cấu hình Nginx Load Balancer phía trước cụm 2–3 node API stateless trong [compose.yaml](../../../compose.yaml); dùng Redis Streams cho tác vụ nền và đệm tải đột biến.
- Tối ưu [Dockerfile](../../../Dockerfile) theo multi-layer cache (tải dependencies trước khi copy source) và thêm cờ JVM container (`UseContainerSupport`, `MaxRAMPercentage=75.0`, `UseG1GC`, `ExitOnOutOfMemoryError`).
- Tích hợp Micrometer/Prometheus + Grafana theo dõi HikariCP, Hibernate, JVM GC, lock wait và gắn `requestId` vào MDC log.
- Xây dựng bộ đo tải Open Model mới ([load_test_v2](../../../load_test_v2)) với `arrival-rate`, contention nhiều wave, user lịch sử 100–2.000 đơn, đồng nhất dataset/tài nguyên giữa Before và After và gom đầy đủ latency, throughput, CPU, RAM cùng chỉ số PostgreSQL.

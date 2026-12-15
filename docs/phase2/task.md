# PHÂN CHIA NHIỆM VỤ PHASE 2 — TEAM 3 THÀNH VIÊN

**Dự án:** Cinema Backend (`cinema-backend`)  
**Mục tiêu:** Tăng throughput, giảm độ trễ `p95`/`p99`, giảm tải PostgreSQL, khắc phục lỗ hổng bảo mật và đảm bảo không xảy ra double-booking.

## TỔNG QUAN PHÂN CÔNG

| Thành viên | Phạm vi phụ trách | Số lượng đầu việc |
|---|---|---|
| Thành viên 1 | Booking Write Path, Concurrency Engine & Database Correctness | 11 (`B1.1`–`B6.1`, `T1.1`) |
| Thành viên 2 | Read Path Optimization, Multi-level Caching & Cluster Scaling | 10 (`R1.1`–`R7.1`, `T2.1`) |
| Thành viên 3 | Security Architecture, Observability, DevOps & Performance Testing | 9 (`S1.1`–`S7.1`, `T3.1`) |

---

## THÀNH VIÊN 1 — BOOKING WRITE PATH, CONCURRENCY & DATABASE CORRECTNESS

**Phạm vi sở hữu:** `modules/booking/**`, booking-facing contract của `modules/theater/**`, migration `V9`–`V11`.

### B1 — Tối ưu khóa đồng thời & Rút ngắn ranh giới Transaction
- **B1.1 — Hạ cấp khóa suất chiếu sang Shared Lock:** Dỡ bỏ `SELECT ... FOR UPDATE` trên bảng `showtimes` khi đặt vé, chuyển sang `LockModeType.PESSIMISTIC_READ` (`FOR SHARE`) để các giao dịch đặt ghế khác nhau chạy song song; giữ `PESSIMISTIC_WRITE` (`FOR UPDATE`) cho thao tác hủy suất chiếu.
- **B1.2 — Thu hẹp ranh giới Transaction & Chống Deadlock:** Thay `@Transactional` bao trùm bằng `TransactionOperations`, đẩy phần validate input/auth ra ngoài DB transaction để giảm thời gian giữ kết nối HikariCP; sắp xếp `seatIds` tăng dần trước khi ghi nhằm tránh Deadlock.

### B2 — Loại bỏ N+1 và tinh gọn Showtime Snapshot
- **B2.1 — Gom batch kiểm tra ghế trống:** Thay vòng lặp kiểm tra từng ghế bằng 1 câu truy vấn tập hợp `WHERE seat_id IN (:seatIds)`.
- **B2.2 — Tách `ShowtimeMetadata` gọn nhẹ:** Không tải toàn bộ 150–300 ghế của phòng chiếu trong luồng tạo/hủy booking, tránh tải lặp danh sách ghế trong cùng một transaction.

### B3 — Hoàn thiện xử lý xung đột ghế & Bắt lỗi HTTP 409
- **B3.1 — Bắt ràng buộc Unique Index & trả chuẩn HTTP 409:** Đẩy chốt chặn chống bán trùng xuống ràng buộc `uq_active_booking_seat`; bắt `DataIntegrityViolationException` và trả chuẩn JSON `409 SEAT_ALREADY_BOOKED` (RFC 7807) thay vì lỗi 500 hoặc chuỗi 400.
- **B3.2 — Đảm bảo rollback nguyên tử cho đơn nhiều ghế:** Kiểm chứng giao dịch đặt 2–8 ghế tự động rollback toàn bộ nếu có bất kỳ 1 ghế nào bị trùng, không phát sinh đơn lỗi dở dang.

### B4 — Hoàn thiện logic Hủy vé bằng Soft Delete (Migration `V9`)
- **B4.1 — Migration `V9` & Soft Delete:** Bổ sung cột `booking_code`, `status` (`CONFIRMED`/`CANCELLED`), `cancelled_at`, `released_at` và Partial Unique Index (`WHERE released_at IS NULL`); chuyển `cancelBooking` sang cập nhật trạng thái thay vì xóa cứng để giữ lịch sử giao dịch và cho phép đặt lại ghế đã hủy.
- **B4.2 — Chặn hủy sát giờ & Chống race condition hủy kép:** Chặn hủy vé khi còn `< 30 phút` trước giờ chiếu (trả HTTP `422`); khóa `FOR UPDATE` trên dòng booking khi hủy để 2 request hủy đồng thời không giải phóng 2 lần.

### B5 — Cài đặt Tính lũy thừa (`Idempotency-Key`)
- **B5.1 — Xử lý `Idempotency-Key` (Migration `V10`):** Tạo bảng `booking_idempotency_keys` (TTL 24h); tiếp nhận header `Idempotency-Key` kèm `SHA-256` payload hash; trùng key + payload trả lại đơn cũ, trùng key + khác payload trả `409 IDEMPOTENCY_CONFLICT`.

### B6 — Tối ưu Lịch sử booking, Chuẩn hóa API Admin & Đồng bộ tài liệu
- **B6.1 — DTO Projection, API Admin, Domain Events & Docs (Migration `V11`):** Bổ sung index trong `V11`; dùng DTO Projection + `Pageable` cho lịch sử booking; chuẩn hóa response `{ data, pagination }`; thêm `/api/v1/bookings/me`, `/api/v1/admin/bookings`; phát `BookingCreatedEvent`/`BookingCancelledEvent` và đồng bộ [booking_requirements.md](../phase1/booking_requirements.md).

### T1 — Kiểm thử & Nghiệm thu Write Path
- **T1.1 — Kiểm thử tổng hợp & Đo tải đặt vé giờ cao điểm:** Viết unit, integration, concurrency và query-count tests cho Booking; chạy đo đối chứng Write Path (`K2`, `K3`, `K4`, `K5`, `K6`).

---

## THÀNH VIÊN 2 — READ PATH OPTIMIZATION, MULTI-LEVEL CACHING & CLUSTER SCALING

**Phạm vi sở hữu:** Movie/Theater read API, repository query đọc, `cache/**`, `redis/**`, `cluster/**`, migration từ `V12`.

### R1 — Tối ưu query Movie, Showtime & Sơ đồ ghế trống
- **R1.1 — Đẩy lọc xuống SQL & Giảm cấp phát Heap:** Đẩy điều kiện `status = 'SCHEDULED'` từ Java Stream xuống mệnh đề `WHERE` SQL; dùng projection + `readOnly` transaction và tinh gọn cấp phát object tạm tại `GET /api/v1/showtimes/{id}/seats`.

### R2 — Loại bỏ N+1, Phân trang phòng chiếu & Partial Index
- **R2.1 — Xử lý N+1 & Phân trang Admin Auditoriums:** Gom batch query cho danh sách phòng chiếu và ghế (`IN (:auditoriumIds)`); bổ sung `Pageable` + response envelope gọn cho `GET /api/v1/admin/auditoriums`.
- **R2.2 — Partial Index (Migration `V12`):** Tạo Partial Index cho `movies` (`WHERE deleted_at IS NULL`) và `showtimes` (`WHERE status = 'SCHEDULED'`); đối chiếu bằng `EXPLAIN (ANALYZE, BUFFERS)`.

### R3 — Cài đặt Bộ nhớ đệm L1 (In-Process Caffeine Cache)
- **R3.1 — Tích hợp Caffeine Cache & Invalidation:** Lưu đệm danh mục phim, chi tiết phim, lịch chiếu và layout ghế vật lý kèm TTL, `maximumSize`, chống stampede và `@CacheEvict` khi Admin thay đổi dữ liệu.

### R4 — Cài đặt Bộ nhớ đệm L2 (Distributed Redis Cache)
- **R4.1 — Lưu đệm phân tán trên Redis & Fallback:** Cấu hình Spring Data Redis (`redis:7-alpine`) lưu lịch chiếu theo ngày và trạng thái ghế đã đặt kèm TTL jitter, chống stampede và circuit breaker fallback về DB khi Redis gặp sự cố.
- **R4.2 — Đồng bộ Cache ghế theo Domain Event:** Lắng nghe `BookingCreatedEvent` và `BookingCancelledEvent` (từ Thành viên 1) để cập nhật trạng thái ghế trên Redis tức thì.

### R5 — Tích hợp Giữ ghế tạm thời (Atomic Seat Hold)
- **R5.1 — Cơ chế giữ ghế 5 phút trên Redis:** Cài đặt giữ ghế tạm thời bằng lệnh nguyên tử (`SETNX` / Lua script) kèm TTL 5 phút, tự động giải phóng khi hết hạn và đồng bộ với vòng đời đặt/hủy vé.

### R6 — Tích hợp Hàng đợi Bất đồng bộ (Redis Streams / Queue)
- **R6.1 — Redis Streams Producer/Consumer & Async Booking:** Thiết lập Redis Streams (producer, consumer, DLQ) xử lý tác vụ nền và luồng tiếp nhận đặt vé bất đồng bộ (`AsyncBookingController`) để hấp thụ tải đột biến.

### R7 — Scale-out Cụm Đa Server sau Nginx Load Balancer
- **R7.1 — Đồng bộ đa node, Nginx Load Balancer & Pre-serialized Payload:** Đồng bộ vô hiệu hóa cache giữa các node qua Redis Pub/Sub (`cluster/**`), cấu hình Nginx phía trước cụm 2–3 container API stateless và dùng `SeatMapPayloadCache` nén sẵn payload sơ đồ ghế.

### T2 — Kiểm thử & Nghiệm thu Read Path
- **T2.1 — Kiểm thử tự động `CacheIT` & Đo tải Read Path:** Viết `CacheIT`, integration test cho Redis/Cluster/Streams và kịch bản kiểm thử tải `load-test/read-path.js`.

---

## THÀNH VIÊN 3 — SECURITY ARCHITECTURE, OBSERVABILITY, DEVOPS & PERFORMANCE TESTING

**Phạm vi sở hữu:** `config/**` (Security/Observability/Runtime), `load_test_v2/**`, `Dockerfile`, `compose.yaml`, `infra/**` và báo cáo đối chứng tổng hợp.

### S1 — Rate Limiting chống tấn công DoS Auth
- **S1.1 — Giới hạn tần suất đăng nhập/đăng ký:** Tích hợp Bucket4j + Redis trên `/api/v1/auth/login` và `/api/v1/auth/register` (trả HTTP `429` kèm `Retry-After`) nhằm chặn khai thác BCrypt làm cạn CPU.

### S2 — Cơ chế Thu hồi Token (JWT Logout & Blacklist)
- **S2.1 — Logout & Redis JWT Blacklist:** Bổ sung `POST /api/v1/auth/logout`, lưu `jti` vào Redis Blacklist theo TTL còn lại của token và chặn token đã thu hồi tại filter bảo mật.

### S3 — Chuẩn hóa Mật khẩu NIST, An toàn Secret, CORS & Security Headers
- **S3.1 — Gia cố mật khẩu, secret & HTTP headers:** Nâng giới hạn độ dài mật khẩu theo chuẩn NIST SP 800-63B trong `AccountPolicy.java`; bỏ hardcode JWT secret ở `application-local.yml`; cấu hình CORS tập trung và bổ sung HTTP Security Headers (`CSP`, `X-Frame-Options`, `HSTS`, `nosniff`).

### S4 — Kích hoạt Java 21 Virtual Threads & Tinh chỉnh Pool/JVM
- **S4.1 — Runtime Tuning (Virtual Threads, HikariCP, Batching, GZIP):** Bật Java 21 Virtual Threads (`spring.threads.virtual.enabled=true`), tinh chỉnh HikariCP, Hibernate JDBC batching và nén Tomcat GZIP.
- **S4.2 — Tối ưu Dockerfile & Cờ JVM Container:** Phân tầng `Dockerfile` để cache Maven dependencies và cấu hình cờ JVM tối ưu container (`UseContainerSupport`, `MaxRAMPercentage`, `G1GC`, `ExitOnOutOfMemoryError`).

### S5 — Xây dựng Hệ thống Giám sát Đo lường (Observability)
- **S5.1 — Prometheus Metrics, Grafana & Tracing Log:** Xuất `/actuator/prometheus` (HTTP, HikariCP, Hibernate, JVM GC), thiết lập dashboard Grafana, `RequestIdFilter` (MDC) và `SlowRequestLoggingFilter`.

### S6 — Nâng cấp Kịch bản Đo kiểm tải k6 thành Open Model & Đồng bộ Cleanup
- **S6.1 — Bộ đo `load_test_v2` Open Model & Cleanup tương thích Soft Delete:** Nâng cấp bộ đo theo Open Model (`arrival-rate`), xây dựng kịch bản `K1`–`K6`, khảo sát đỉnh trần 5 bậc, `verify-invariants.sql` và cơ chế reset/dọn dữ liệu tương thích Soft Delete.

### S7 — Bổ sung Smoke Test & Khắc phục khoảng trống ArchUnit
- **S7.1 — Kích hoạt Smoke Test & Siết chặt ArchUnit:** Bật lại module Booking trong `ApplicationSmokeTest`, bổ sung luật kiểm tra ranh giới module trong `ArchitectureTest` và kiểm thử tích hợp tranh chấp/hủy vé trên PostgreSQL thật.

### T3 — Đo đối chứng & Báo cáo Nghiệm thu
- **T3.1 — Đo đối chứng A/B Toàn hệ thống & Tổng hợp Báo cáo:** Chạy A/B tuning (`run-t31-kaggle.py`), đo kiểm tổng hợp toàn hệ thống và lập bảng đối chứng Before/After cho cả 3 thành viên.

---

## QUY TẮC PHỐI HỢP GIỮA CÁC NHÁNH

1. Thành viên 1 sở hữu migration `V9`–`V11`; Thành viên 2 dùng từ `V12` trở đi; Thành viên 3 không tạo migration nghiệp vụ.
2. Thành viên 1 không sửa tầng cache/read controller; Thành viên 2 không sửa transaction ghi booking; Thành viên 3 không can thiệp logic nghiệp vụ lõi.
3. Giao tiếp liên module giữa Booking và Cache thực hiện qua Spring Event (`BookingCreatedEvent`, `BookingCancelledEvent`).
4. Các tối ưu đều có feature flag trong `application.yml` để bật/tắt và benchmark độc lập.
5. `pom.xml`, `application.yml` và `compose.yaml` do Thành viên 3 thống nhất khi merge lên `main`.

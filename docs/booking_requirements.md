# Yêu cầu chi tiết module Booking

## 1. Mục tiêu và phạm vi

Module Booking chịu trách nhiệm biến yêu cầu chọn ghế của khách thành một booking hợp lệ. Booking sở hữu người đặt, suất được đặt, các ghế đã chọn, giá chốt của từng ghế và tổng tiền.

Tài liệu giữ các yêu cầu nghiệp vụ của Booking và cập nhật contract đã tích hợp với Theater. Hiện đã có business logic, unit test với fake Theater, API tạo/xem booking, JPA/PostgreSQL, migration và ràng buộc duy nhất chống trùng ghế. Các yêu cầu còn lại được đối chiếu ở mục 9.

## 2. Ranh giới với Theater

Theater sở hữu phòng chiếu, ghế vật lý, loại ghế, suất chiếu, trạng thái suất, thời điểm bắt đầu và giá cơ bản. Booking không đọc controller, repository, entity JPA hoặc bảng của Theater.

Booking chỉ gọi public business contract của Theater là `ShowtimeModuleApi`.

### 2.1. Contract đã tích hợp

Nguồn chuẩn: [theater_booking_contract.md](theater_booking_contract.md). Các record `ShowtimeSnapshot` và `SeatSnapshot` nằm trong `ShowtimeModuleApi`.

- Showtime metadata nhẹ (`ShowtimeMetadata`) gồm `showtimeId`, `auditoriumId`, `startsAt`, `basePrice`, `status` (không nạp danh sách ghế cả phòng); `ShowtimeSnapshot` bổ sung `seats` chỉ dùng cho luồng đọc sơ đồ ghế.
- Seat snapshot có `seatId`, `auditoriumId`, `rowLabel`, `seatNumber`, `type`.
- Tạo booking gọi `lockShowtimeMetadataForBooking` (`PESSIMISTIC_READ` / `SELECT ... FOR SHARE`) trong transaction để cho phép nhiều khách đặt ghế khác nhau chạy song song nhưng vẫn loại trừ thao tác hủy suất (`PESSIMISTIC_WRITE`). Hai truy vấn chỉ đọc là `getShowtimeMetadata` và `findShowtime`.
- `getSeatSnapshots` trả ghế tồn tại trong tập yêu cầu; Booking từ chối nếu thiếu/thừa/trùng ID hoặc sai phòng.
- Booking triển khai port Theater `ShowtimeCancellationGuard` (chỉ tính các booking `CONFIRMED`) và endpoint công khai `GET /api/v1/showtimes/{id}/seats` (chỉ tính các ghế có `released_at IS NULL`).
- Sau khi tạo hoặc hủy booking thành công trong transaction, Booking phát Spring Domain Events (`BookingCreatedEvent`, `BookingCancelledEvent`) qua `ApplicationEventPublisher` để tầng Cache đồng bộ theo `AFTER_COMMIT` mà không tạo phụ thuộc chéo.

Trình tự tạo booking ở mục 6.1 đã được cập nhật theo implementation hiện tại.

## 3. `Booking`

**Mục đích:** mô tả kết quả nghiệp vụ của một lần đặt ghế.

**Dữ liệu phải giữ:**

- ID booking; có thể sinh ở business hoặc database ở bước sau.
- `userId`: người đặt.
- `showtimeId`: suất được đặt.
- Danh sách `BookingSeat`.
- `totalAmount`: tổng tiền chốt tại lúc tạo booking.
- `bookingCode`: mã đặt vé duy nhất (`BK-...`), `status` (`CONFIRMED`/`CANCELLED`), `paymentStatus`, `createdAt`, `cancelledAt`.

**Quy tắc:**

- Không cho phép sửa trực tiếp danh sách ghế từ bên ngoài sau khi tạo booking.
- Giá trong Booking là snapshot giao dịch; không đổi theo `basePrice` mới của Theater.
- `totalAmount` bằng tổng giá các `BookingSeat`.

## 4. `BookingSeat`

**Mục đích:** biểu diễn một ghế thuộc một booking.

**Dữ liệu phải giữ:**

- `seatId`.
- `price`: giá cuối cùng của ghế lúc đặt.

**Quy tắc:**

- Giá phải dùng `BigDecimal`.
- Giá có scale 2 và làm tròn `HALF_UP`.
- Không lưu loại ghế hoặc giá gốc nếu chúng không cần cho lịch sử giao dịch; giá chốt là bắt buộc.
- Persistence lưu `bookingId`, `showtimeId`, `seatId`, `price` và `releasedAt` (nullable, được gán timestamp khi hủy mềm).

## 5. `BookingRepository`

**Mục đích:** abstraction để BookingService lưu booking mà không biết JPA/PostgreSQL.

### 5.1. `save(booking)`

**Đầu vào:** một Booking đã vượt toàn bộ validation nghiệp vụ.

**Kết quả:** booking đã được lưu. Khi có database, kết quả phải chứa ID do persistence xác nhận nếu ID được sinh ở database.

**Quy tắc:**

- Business service chỉ gọi interface này.
- Unit test dùng fake repository; fake có thể giữ booking trong biến hoặc map trong phạm vi test.
- Tầng `booking/data` triển khai interface bằng JPA/PostgreSQL, gọi `flush()` trong `save()` và dịch vi phạm partial unique index `uq_active_booking_seat` thành `SeatAlreadyBookedException` → HTTP `409 Conflict` (`SEAT_ALREADY_BOOKED` chuẩn `ErrorResponse`).

## 6. `BookingService`

**Mục đích:** điều phối toàn bộ use case tạo booking. Service không chứa HTTP controller, JSON, SQL, JPA entity hoặc truy cập repository của Theater.

**Dependency bắt buộc:**

- `BookingRepository` để lưu booking.
- `ShowtimeModuleApi` để đọc dữ liệu Theater.
- `Clock` để so sánh thời điểm bắt đầu một cách ổn định trong test.

### 6.1. `createBooking(userId, showtimeId, seatIds)`

**Đầu vào:**

- `userId`: lấy từ `@AuthenticationPrincipal UUID userId` trong `SecurityContext` tại `BookingController` (không nhận từ request body). Unit test truyền trực tiếp.
- `showtimeId`: do khách chọn.
- `seatIds`: do khách chọn.

**Trình tự bắt buộc:**

1. Ngoài transaction: gọi `validateBookingRequest`, sắp xếp `seatIds` tăng dần cố định (chống deadlock), gọi `getSeatSnapshots(sortedSeatIds)` và kiểm tra hợp lệ tập ghế.
2. Trong transaction (`TransactionOperations`): gọi `lockShowtimeMetadataForBooking(showtimeId)` (`FOR SHARE`), gọi `validateShowtime`, đối chiếu `auditoriumId` của từng ghế với suất chiếu, kiểm tra ghế trống bằng 1 truy vấn batch `findBookedSeatIds(showtimeId, sortedSeatIds)` ($O(1)$).
3. Tạo `BookingSeat` theo thứ tự `seatId` tăng dần, tính giá từng ghế và `totalAmount`.
4. Tạo đối tượng `Booking` (`CONFIRMED`, sinh `bookingCode`), gọi `BookingRepository.save` đúng một lần và phát `BookingCreatedEvent`.
5. Trả booking đã lưu.

**Không được làm:**

- Không tin giá hoặc loại ghế từ request khách hàng.
- Không tự gọi repository/JPA của Theater.
- Không lưu bằng `List` trong service để dùng khi ứng dụng chạy thật.
- Không gọi save nếu validation thất bại.

### 6.2. `validateBookingRequest(userId, showtimeId, seatIds)`

**Mục đích:** chặn input sai trước khi gọi Theater.

**Phải kiểm tra:**

- `userId` không null.
- `showtimeId` không null.
- `seatIds` không null.
- Số ghế từ 1 đến 8, tính cả hai đầu.
- Không có phần tử null.
- Không có seat ID trùng trong cùng request.

**Kết quả khi sai:** không lưu booking. `IllegalArgumentException` được `BookingExceptionHandler` ánh xạ về HTTP `422 Unprocessable Entity` (`VALIDATION_ERROR` chuẩn JSON `ErrorResponse`).

### 6.3. `validateShowtime(showtimeSnapshot, requestedShowtimeId)`

**Mục đích:** xác nhận suất chiếu vẫn cho phép đặt.

**Phải kiểm tra:**

- Snapshot tồn tại.
- ID suất trong snapshot đúng bằng `requestedShowtimeId`.
- Trạng thái đúng là `SCHEDULED`.
- `startsAt` tồn tại và phải sau thời điểm hiện tại lấy từ `Clock`.
- `auditoriumId` tồn tại.
- `basePrice` tồn tại và lớn hơn 0.

**Kết quả khi sai:** không tiếp tục tạo Booking và không gọi repository save.

### 6.4. `validateSeats(showtime, seatSnapshots, requestedSeatIds)`

**Mục đích:** kiểm tra danh sách ghế Theater trả về khớp request và tất cả ghế thuộc phòng của suất.

**Phải kiểm tra:**

- Danh sách trả về có đủ các ID ghế được yêu cầu, không thừa, không thiếu, không trùng.
- ID phòng của ghế bằng `ShowtimeMetadata.auditoriumId()` (không cần tải toàn bộ sơ đồ ghế của phòng chiếu).
- Loại ghế tồn tại và thuộc một trong hai loại hỗ trợ: `STANDARD` hoặc `VIP`.

**Kết quả:** chỉ sau khi danh sách ghế hợp lệ mới tạo BookingSeat và tính giá cho từng ghế.

### 6.5. `calculateSeatPrice(basePrice, seatType)`

**Mục đích:** tính giá cuối cùng cho đúng một ghế.

**Quy tắc giá:**

- `STANDARD`: giá bằng `basePrice`.
- `VIP`: giá bằng `basePrice` nhân 1.20.
- Kết quả dùng `BigDecimal`, scale 2, làm tròn `HALF_UP`.
- Không dùng `double`, `float` hoặc giá do client gửi.

### 6.6. Tính `totalAmount`

**Mục đích:** tổng kết giá booking.

**Quy tắc:**

- Cộng giá đã chốt của toàn bộ BookingSeat.
- Chuẩn hóa kết quả về scale 2, `HALF_UP`.
- Không tính lại từ Theater sau khi Booking đã được tạo.

## 7. Transaction, cạnh tranh ghế và hủy mềm

- `createBooking` thu hẹp ranh giới transaction bằng `TransactionOperations`: chỉ giữ khóa `FOR SHARE` (`lockShowtimeMetadataForBooking`), kiểm tra suất/ghế batch ($O(1)$), lưu `Booking` + `BookingSeat` và phát `BookingCreatedEvent` bên trong transaction. Danh sách `seatIds` luôn được sắp xếp tăng dần để triệt tiêu deadlock.
- Migration `V9` bổ sung `booking_code`, `status`, `cancelled_at`, `released_at` và thay ràng buộc tĩnh cũ bằng Partial Unique Index `uq_active_booking_seat ON booking_seats (showtime_id, seat_id) WHERE released_at IS NULL`.
- `cancelBooking` khóa dòng booking bằng `PESSIMISTIC_WRITE` (`findByIdAndUserIdForUpdate` / `findByIdForUpdate`), chặn hủy lại booking đã `CANCELLED`, chặn hủy khi còn dưới 30 phút trước `startsAt` (`422 BOOKING_CANNOT_BE_CANCELLED`), chuyển `status = CANCELLED`, cập nhật `released_at` cho các ghế trong cùng transaction và phát `BookingCancelledEvent`. Ghế sau khi giải phóng có thể được đặt lại ngay lập tức.
- Migration `V11` bổ sung các index tối ưu cho guard hủy suất và phân trang/lọc Admin (`idx_bookings_showtime_confirmed`, `idx_bookings_created_at_desc`, `idx_bookings_status_created_at`).

## 8. Unit test bắt buộc

Unit test không khởi động Spring và không dùng PostgreSQL. Tạo fake `ShowtimeModuleApi`, fake `BookingRepository` và Clock cố định.

Phải có các test:

- 0 ghế bị từ chối.
- 9 ghế bị từ chối.
- Seat ID trùng bị từ chối.
- `userId`, `showtimeId` hoặc seat ID null bị từ chối.
- Không tìm thấy suất bị từ chối.
- Suất `CANCELLED` bị từ chối.
- Suất `FINISHED` bị từ chối.
- Suất đã bắt đầu bị từ chối.
- Ghế không có trong snapshot bị từ chối.
- Ghế thuộc phòng khác bị từ chối.
- Ghế STANDARD có giá bằng giá cơ bản.
- Ghế VIP có giá bằng 120% giá cơ bản.
- Nhiều ghế tính đúng `totalAmount`.
- Khi validation thất bại, repository không được gọi save.
- Khi hợp lệ, repository được gọi save đúng một lần.

## 9. Đối chiếu triển khai và phần còn lại

### Đã có

- Business logic đặt 1–8 ghế, sắp xếp `seatIds` tăng dần chống deadlock, đối chiếu phòng bằng `ShowtimeMetadata` nhẹ (không nạp ghế cả phòng) và tính giá bằng `BigDecimal`.
- Lấy `userId` từ `@AuthenticationPrincipal` (SecurityContext), kiểm tra quyền `Owner/Admin` trên `GET`/`DELETE /api/v1/bookings/{id}`.
- Khóa chia sẻ `FOR SHARE` (`PESSIMISTIC_READ`) cho đặt vé, ranh giới transaction tinh gọn (`TransactionOperations`), kiểm tra ghế trống batch `IN` ($O(1)$).
- Hủy mềm (`CONFIRMED`/`CANCELLED`, `bookingCode`, `cancelled_at`, `released_at`, partial unique index `uq_active_booking_seat`), khóa `PESSIMISTIC_WRITE` khi hủy và quy tắc chặn hủy `< 30 phút` trước giờ chiếu.
- Chuẩn hóa toàn bộ lỗi JSON `ErrorResponse` (`409 SEAT_ALREADY_BOOKED`, `409 IDEMPOTENCY_CONFLICT`, `422 BOOKING_CANNOT_BE_CANCELLED`, `404 BOOKING_NOT_FOUND` / `SHOWTIME_NOT_FOUND`, `422 VALIDATION_ERROR`) và Response Envelope `{ data }` / `{ data, pagination, meta }`.
- Tính lũy thừa (`Idempotency-Key` tùy chọn trên `POST /api/v1/bookings` + SHA-256 request fingerprint + TTL 24h + `INSERT ... ON CONFLICT DO UPDATE WHERE`, Migration `V10`, cờ `cinema.booking.idempotency.enabled`, 0% overhead khi không gửi header).
- DTO Projection & phân trang $O(1)$ cho `GET /api/v1/bookings`, `GET /api/v1/bookings/me`, và API Admin `GET /api/v1/admin/bookings` (lọc `status`, `userId`, `showtimeId`) kèm Migration `V11`.
- Phát Spring Domain Events (`BookingCreatedEvent`, `BookingCancelledEvent`) cho đồng bộ Cache `AFTER_COMMIT`.
- Unit tests, controller tests, `ArchitectureTest` và integration tests trên PostgreSQL 17 Testcontainers (đồng thời tranh ghế, đặt chéo, rollback nhóm ghế, bão 12 request `Idempotency-Key`, query-count $O(1)$); kiểm thử tải Phase 2 dùng bộ `load_test_v2/`.

### Trạng thái kế hoạch Phase 2 (Thành viên 1)

- Đã hoàn tất đầy đủ 6/6 hạng mục **B1 → B6** trong phạm vi Booking Write Path, Concurrency Engine & Database Correctness.

# BÁO CÁO CẢI TIẾN PHASE 2 — THÀNH VIÊN 1 (BOOKING & LOCK)
*(Phiên bản trình bày theo 4 nhóm hướng cải tiến A → D — Số liệu đối chứng Baseline `21eec61ddf` vs Final `f631f00e5a` từ thẻ `TV1 - Số liệu đo`)*

---

## A. Tối ưu khóa đồng thời và rút ngắn giao dịch đặt vé

### 1. Vấn đề
#### a. Nút thắt khóa độc quyền trên toàn suất chiếu
Trong hệ thống ban đầu, mỗi khi khách hàng đặt vé, server thực hiện lệnh khóa độc quyền (`SELECT ... FOR UPDATE`) lên dòng dữ liệu của suất chiếu đó trong bảng `showtimes` nhằm tránh xung đột với thao tác hủy suất chiếu của Admin.

Khóa độc quyền có nghĩa là tại một thời điểm, chỉ có đúng một giao dịch được phép giữ khóa suất chiếu; tất cả các giao dịch khác đều phải đứng chờ. Điều này tạo ra một điểm nghẽn nghiêm trọng: khi hàng trăm khách hàng cùng vào đặt các ghế hoàn toàn khác nhau (ví dụ A1, B5, C10) trong cùng một suất chiếu "hot", hệ thống vẫn bị ép chạy tuần tự từng người một.

Ở bài đo tải cố định **K2 (50 POST/s)** trên bản gốc (`21eec61ddf`), hệ thống chỉ chốt được **3,88 đơn/s** và độ trễ **p95 vọt lên 52.687,00 ms (> 52 giây)**.

#### b. Giao dịch kéo dài chiếm dụng kết nối Database
Toàn bộ luồng tạo đơn đặt vé trước đây nằm trọn trong một khối `@Transactional`. Ngay khi vừa nhận request, ứng dụng đã mượn một kết nối từ Connection Pool và giữ chặt kết nối đó trong suốt lúc kiểm tra định dạng dữ liệu đầu vào, kiểm tra trùng ID ghế, nạp danh sách ghế và tính toán giá tiền. Điều này làm lãng phí CPU (API CPU lên tới **25,45%**, DB CPU **9,53%**) và nhanh chóng làm cạn kiệt Connection Pool khi tải tăng.

#### c. Nguy cơ Deadlock khi đặt nhiều ghế song song
Khi dỡ bỏ khóa độc quyền suất chiếu để nhiều khách đặt vé song song, một rủi ro mới xuất hiện: nếu Khách 1 gửi yêu cầu đặt `[Ghế A2, Ghế A1]` và Khách 2 đồng thời gửi `[Ghế A1, Ghế A2]`, hai giao dịch có thể giữ khóa index theo chiều ngược nhau và chờ nhau vô hạn, gây ra **Deadlock** trong PostgreSQL.

### 2. Giải pháp
#### a. Chuyển sang Khóa chia sẻ (Shared Lock) cho luồng đặt vé
Khóa chia sẻ (`PESSIMISTIC_READ` / `SELECT ... FOR SHARE`) cho phép nhiều giao dịch cùng đọc và giữ khóa một dòng dữ liệu cùng lúc mà không chặn lẫn nhau, nhưng vẫn ngăn cản mọi giao dịch muốn sửa đổi độc quyền dòng đó.

Hệ thống tách rõ 2 loại khóa trên bảng `showtimes`:
- **Luồng khách đặt vé:** Sử dụng **Khóa chia sẻ (`FOR SHARE`)**. Hàng trăm khách đặt các ghế khác nhau trong cùng một suất chiếu được chạy song song 100%, không phải xếp hàng chờ nhau.
- **Luồng Admin hủy suất chiếu:** Giữ nguyên **Khóa độc quyền (`FOR UPDATE`)**.
- **Lý do:** Vừa phá vỡ hoàn toàn nút thắt đơn luồng, vừa giữ nguyên tính đúng đắn tuyệt đối — nếu có khách đang đặt vé thì Admin phải chờ đặt xong mới kiểm tra hủy được, và ngược lại nếu Admin đang hủy suất thì khách đặt vé phải chờ suất chuyển sang `CANCELLED` rồi bị từ chối.

![So sánh cơ chế khóa FOR UPDATE và FOR SHARE](images/fig1_lock_before_after.png)

#### b. Thu hẹp ranh giới giao dịch (Lean Transaction Boundary)
Thay vì bọc `@Transactional` cho cả hàm đặt vé, hệ thống sử dụng `TransactionOperations` để chỉ mở giao dịch Database ở phần cốt lõi nhất:
- **Đưa ra ngoài giao dịch:** Kiểm tra hợp lệ đầu vào, chuẩn hóa `Idempotency-Key`, tính mã băm payload, sắp xếp ghế và nạp thông tin ghế vật lý.
- **Giữ bên trong giao dịch:** Khóa chia sẻ suất chiếu → kiểm tra ghế trống → ghi bảng `bookings` và `booking_seats` → phát sự kiện đặt vé.
- **Lý do:** Rút ngắn thời gian mỗi request giữ kết nối Database xuống mức tối thiểu, giúp cùng một Connection Pool phục vụ được nhiều request hơn gấp nhiều lần.

#### c. Sắp xếp danh sách ghế tăng dần để triệt tiêu Deadlock
Trước khi kiểm tra ghế trống và chèn vào Database, hệ thống luôn sắp xếp danh sách `seatIds` theo thứ tự tăng dần cố định.
- **Lý do:** Mọi giao dịch đặt nhiều ghế đan xen nhau đều tiếp cận khóa ghế theo đúng một thứ tự tuyến tính duy nhất (ví dụ luôn là `A1 → A2`), loại bỏ hoàn toàn khả năng xảy ra chu trình chờ Deadlock.

### 3. Kết quả đạt được

![Biểu đồ hiệu quả tối ưu khóa đồng thời và giao dịch — Nhóm A](images/fig2_chart_group_a_concurrency.png)

| Chỉ số đo lường | Baseline (`21eec61ddf`) | Final (`f631f00e5a`) | Cải thiện | Đánh giá |
|---|---:|---:|---|---|
| Đơn đặt vé song song thành công (K2 — 50 POST/s) | 3,88 đơn/s | 50,02 đơn/s | +1.189,2% (12,89x) | Đạt Target (≥ 45,00) |
| Độ trễ đặt vé song song Booking p95 (SLA < 50 ms) | 52.687,00 ms | 18,87 ms | -100,0% (nhanh 2.792,10x) | Đạt Target (≤ 50,00 ms) |
| Mức chiếm dụng CPU PostgreSQL khi đặt vé (K2 DB CPU %) | 9,53% | 5,73% | -39,9% (nhẹ hơn 1,66x) | Đạt Target (≤ 15,00%) |
| Mức chiếm dụng CPU tầng API khi đặt vé (K2 API CPU %) | 25,45% | 9,25% | -63,7% (nhẹ hơn 2,75x) | Đạt Target (≤ 35,00%) |
| Số vụ Deadlock khi đặt chéo đa ghế ngược chiều (K3 Overlap) | 0 vụ | 0 vụ | Giữ nguyên | Đạt Target (= 0 vụ) |
| Đỉnh vật lý Đơn đặt vé song song (Ô 7 — K2 Peak 201/s) | 8,42 đơn/s | 140,90 đơn/s | +1.573,4% (16,73x) | Đang cải thiện *(Target ≥ 150,00)* |
| Đỉnh giữ chuẩn SLA Đơn đặt vé (Ô 7 — K2 Max SLA 201/s) | 0,00 đơn/s | 89,10 đơn/s | +89,1 đv | Đang cải thiện *(Target ≥ 100,00)* |

---

## B. Tối ưu truy vấn Database và bộ nhớ xử lý

### 1. Vấn đề
#### a. Lỗi N+1 truy vấn khi kiểm tra ghế trống
Trong luồng kiểm tra ghế trống trước khi đặt, mã nguồn ban đầu dùng vòng lặp `for` duyệt qua từng ghế và gọi truy vấn `EXISTS` riêng lẻ xuống PostgreSQL. Nếu một khách hàng đặt 8 ghế, hệ thống phải thực hiện **8 lần giao tiếp mạng liên tiếp** với Database ngay trong lúc đang giữ transaction, kéo dài thời gian xử lý và làm hiệu suất CPU chỉ đạt **2,77 req/CPU-s**.

#### b. Nạp thừa và nạp lặp toàn bộ 150–300 ghế của phòng chiếu
Mỗi khi đặt vé, hàm khóa suất chiếu luôn gọi kèm truy vấn tải toàn bộ 150–300 ghế vật lý của cả phòng chiếu lên bộ nhớ RAM (Heap), dù khách hàng chỉ chọn 1–8 ghế. Ngay dòng code sau đó, ứng dụng lại truy vấn bảng `seats` lần thứ hai để lấy thông tin của đúng 1–8 ghế đó. Hậu quả là trung bình mỗi đơn đặt vé khiến PostgreSQL phải đọc tới **11.592,04 dòng dữ liệu**, gây tốn I/O đĩa và tăng áp lực dọn rác (Garbage Collection) cho JVM.

#### c. Lỗi N+1 và thiếu phân trang ở lịch sử đặt vé
Khi người dùng gọi API xem lịch sử đặt vé, hệ thống tải toàn bộ danh sách đơn hàng không giới hạn số lượng, sau đó lặp qua từng đơn để truy vấn thêm danh sách ghế chi tiết — trong khi màn hình lịch sử tóm tắt không hề hiển thị ghế. Với người dùng có **2.000 đơn**, một request phát sinh tới **2.001 câu SQL**, độ trễ **p95 lên tới 53.564,12 ms (> 53 giây)**, dung lượng JSON phình to **190.001 Bytes (~190 KB)** và DB phải đọc **14.899,59 rows/req**.

### 2. Giải pháp
#### a. Gom kiểm tra ghế trống về 1 câu truy vấn tập hợp (Batch Query `IN`)
Thay thế vòng lặp `for` bằng một câu truy vấn JPQL duy nhất sử dụng mệnh đề `IN (:seatIds)` kết hợp điều kiện ghế chưa giải phóng (`releasedAt IS NULL`).
- **Lý do:** Đưa số câu truy vấn kiểm tra ghế từ tuyến tính $O(N)$ về hằng số $O(1)$ — dù khách đặt 1 ghế hay 8 ghế cũng chỉ tốn đúng 1 lần gọi xuống PostgreSQL.

#### b. Tách thông tin suất chiếu gọn nhẹ (`ShowtimeMetadata`)
Tạo một cấu trúc dữ liệu nhẹ chỉ chứa thông tin lõi của suất chiếu (mã suất, mã phòng, giờ chiếu, giá gốc, trạng thái) mà không tải danh sách 150–300 ghế của phòng. Việc kiểm tra ghế có thuộc đúng phòng chiếu hay không được đối chiếu trực tiếp từ mã phòng (`auditoriumId`) có sẵn trên 1–8 ghế khách chọn.
- **Lý do:** Cắt bỏ hoàn toàn truy vấn thừa tải hàng trăm ghế trong luồng đặt vé và hủy vé, giảm mạnh lượng bộ nhớ tạm cấp phát trên Heap.

#### c. Sử dụng DTO Projection, Phân trang (`Pageable`) và bổ sung Index (Migration `V11`)
- **DTO Projection:** Truy vấn trực tiếp các trường tóm tắt (`BookingSummary`) từ bảng `bookings`, tuyệt đối không chạm vào bảng `booking_seats` khi hiển thị danh sách lịch sử.
- **Phân trang chuẩn:** Giới hạn mặc định **20 đơn/trang** (tối đa **100 đơn/trang**), kết hợp `PageableExecutionUtils` để bỏ qua câu lệnh `COUNT` khi không cần thiết.
- **Bổ sung Index (Migration `V11`):** Tạo Partial Index cho các đơn `CONFIRMED` theo suất chiếu và Composite Index `(created_at DESC, id DESC)`, `(status, created_at DESC, id DESC)` để PostgreSQL sử dụng Index Scan thay vì quét toàn bảng.

### 3. Kết quả đạt được

![Biểu đồ hiệu quả tối ưu truy vấn SQL và lịch sử đặt vé — Nhóm B](images/fig3_chart_group_b_query_history.png)

| Chỉ số đo lường | Baseline (`21eec61ddf`) | Final (`f631f00e5a`) | Cải thiện | Đánh giá |
|---|---:|---:|---|---|
| Số câu SQL kiểm tra ghế trống khi đặt 1 đơn 8 ghế (SQL/IT) | 8 queries | 1 query | -87,5% (giảm 8,00x) | Đạt Target (≤ 1 query) |
| Hiệu suất phần cứng xử lý đặt vé (K2 req / CPU-sec) | 2,77 req/CPU-s | 78,01 req/CPU-s | +2.716,2% (28,16x) | Đang cải thiện *(Target ≥ 80,00)* |
| Số dòng DB đọc trên mỗi đơn đặt vé (K2 DB Rows / req) | 11.592,04 rows/req | 3.421,35 rows/req | -70,5% (giảm 3,39x) | Đang cải thiện *(Target ≤ 25,00)* |
| Thông lượng kịch bản Lịch sử & Phòng chiếu (K4 — 80 req/s) | 10,37 req/s | 80,02 req/s | +671,6% (7,72x) | Đạt Target (≥ 80,00) |
| Độ trễ xem lịch sử user có 100 đơn (`tier100 p95`) | 6.074,24 ms | 3,98 ms | -99,9% (nhanh 1.526,19x) | Đạt Target (≤ 15,00 ms) |
| Độ trễ xem lịch sử user có 2.000 đơn (`tier2000 p95`) | 53.564,12 ms | 3,95 ms | -100,0% (nhanh 13.560,54x) | Đạt Target (≤ 15,00 ms) |
| Số dòng PostgreSQL đọc / request lịch sử (K4 DB Rows / req) | 14.899,59 rows/req | 17,77 rows/req | -99,9% (giảm 838,47x) | Đạt Target (≤ 25,00) |
| Dung lượng JSON trả về khi xem lịch sử 2.000 đơn | 190.001 Bytes | 7.209 Bytes | -96,2% (nhỏ hơn 26,36x) | Đang cải thiện *(Target ≤ 5.000 B)* |
| Đỉnh vật lý Lịch sử & Phòng chiếu (Ô 7 — K4 Peak RPS) | 27,58 req/s | 874,70 req/s | +3.071,5% (31,72x) | Đạt Target (≥ 150,00) |

---

## C. Bảo toàn dữ liệu, xử lý tranh chấp ghế và chịu lỗi mạng

### 1. Vấn đề
#### a. Phản hồi sai mã lỗi khi nhiều người tranh cùng 1 ghế
Khi nhiều người dùng bấm đặt cùng một ghế tại cùng một thời điểm (kịch bản **K3 Contention**), hệ thống ban đầu không bắt lỗi vi phạm ràng buộc duy nhất từ PostgreSQL nên làm văng lỗi **HTTP 500 Internal Server Error**, hoặc trả về **HTTP 400 dạng chuỗi văn bản thuần** thay vì JSON chuẩn. Kết quả đo ở Baseline có **0/975** phản hồi đúng chuẩn `409 SEAT_ALREADY_BOOKED` và **975 lỗi** sai hợp đồng.

#### b. Hủy vé xóa cứng làm mất lịch sử và thiếu kiểm soát quy tắc hủy
Thao tác hủy vé cũ xóa vĩnh viễn dữ liệu khỏi Database (`DELETE`), làm mất sạch dấu vết giao dịch để thống kê, đối soát (**0 điểm bảo toàn lịch sử**). Đồng thời, hệ thống không kiểm tra quy tắc **chặn hủy vé sát giờ chiếu (< 30 phút)** và không khóa chống tranh chấp khi có **2 request bấm hủy cùng 1 vé đồng thời** (cả hai chỉ số đều đạt **0,0%** ở Baseline).

#### c. Rủi ro tạo đơn trùng hoặc báo lỗi oan khi mạng chập chờn
Endpoint tạo booking chưa hỗ trợ `Idempotency-Key`. Nếu server đã tạo vé thành công nhưng mạng bị rớt đúng lúc trả kết quả về, việc client tự động gửi lại (Retry) sẽ dẫn tới lỗi xung đột ghế oan uổng hoặc tạo đơn trùng lặp (**0,0%** ở bài đo K5 Storm).

### 2. Giải pháp
#### a. Xử lý tranh chấp tại Database, chuẩn hóa HTTP 409 & Rollback nguyên tử
- Đẩy chốt chặn chống bán trùng cuối cùng xuống Database và thực hiện `flush()` ngay trong tầng lưu trữ để bắt chính xác ngoại lệ vi phạm ràng buộc ghế, dịch thành `SeatAlreadyBookedException`.
- Chuẩn hóa bộ xử lý ngoại lệ trả về JSON `ErrorResponse` thống nhất có kèm `requestId`: trả **HTTP 409 `SEAT_ALREADY_BOOKED`** khi trùng ghế, **HTTP 422 `BOOKING_CANNOT_BE_CANCELLED`** khi vi phạm quy tắc hủy.
- Khi đặt nhóm 2–8 ghế, toàn bộ thao tác lưu đơn và các ghế nằm trong cùng 1 transaction: chỉ cần 1 ghế bị trùng, toàn bộ giao dịch tự động **rollback 100%**, không bao giờ xảy ra đặt thiếu ghế.

#### b. Chuyển hủy vé sang Xóa mềm (Soft Delete — Migration `V9`) & Partial Unique Index
- Bổ sung các cột `booking_code`, `status` (`CONFIRMED`/`CANCELLED`), `cancelled_at` vào bảng `bookings` và `released_at` vào bảng `booking_seats`.
- Thay thế ràng buộc duy nhất tĩnh cũ bằng **Partial Unique Index** trong PostgreSQL:
  ```sql
  CREATE UNIQUE INDEX uq_active_booking_seat
      ON booking_seats (showtime_id, seat_id)
      WHERE released_at IS NULL;
  ```
- **Lý do:** Partial Unique Index chỉ kiểm soát tính duy nhất trên các ghế đang thực sự được giữ (`released_at IS NULL`). Các bản ghi đã hủy vẫn được lưu vĩnh viễn làm lịch sử nhưng không chiếm chỗ trong Unique Index, giúp khách khác có thể đặt lại ghế vừa hủy ngay lập tức.

#### c. Quy tắc chặn hủy < 30 phút & Khóa chống hủy kép đồng thời
- Khi hủy vé, khóa bản ghi đơn vé bằng `PESSIMISTIC_WRITE` (`findByIdForUpdate`) để nếu 2 request cùng gửi lệnh hủy song song, request thứ hai sẽ thấy trạng thái đã là `CANCELLED` và lập tức nhận HTTP 422 thay vì giải phóng ghế 2 lần.
- Kiểm tra thời gian hiện tại so với mốc `startsAt - 30 phút`: nếu còn dưới 30 phút trước giờ chiếu, từ chối hủy với HTTP 422.

![Vòng đời hủy vé Soft Delete và quy tắc chặn hủy trước 30 phút](images/fig4_soft_delete_timeline.png)

#### d. Cơ chế chống trùng lặp `Idempotency-Key` (Migration `V10`) kết hợp `SHA-256`
- Tạo bảng `booking_idempotency_keys` (TTL 24 giờ) ngay trong PostgreSQL để tham gia chung transaction ACID với `bookings` (đặt vé thất bại thì khóa claim cũng tự rollback).
- Dùng `INSERT ... ON CONFLICT` để giành quyền xử lý nguyên tử kèm mã băm `SHA-256` của `(userId, showtimeId, sortedSeatIds)`:
  - **Trùng key + trùng payload:** Trả lại đúng thông tin đơn vé đã tạo trước đó, không tạo thêm đơn mới.
  - **Trùng key + khác payload (hoặc đơn gốc đang xử lý):** Trả về **HTTP 409 `IDEMPOTENCY_CONFLICT`**.

### 3. Kết quả đạt được

![Biểu đồ hiệu quả bảo toàn dữ liệu, tranh chấp ghế và chịu lỗi — Nhóm C](images/fig5_chart_group_c_correctness.png)

| Chỉ số đo lường | Baseline (`21eec61ddf`) | Final (`f631f00e5a`) | Cải thiện | Đánh giá |
|---|---:|---:|---|---|
| Phản hồi xung đột đúng chuẩn `409 SEAT_ALREADY_BOOKED` (K3) | 0 | 1.950 | +1.950 đv | Đạt Target (≥ 975) |
| Phản hồi rơi vào mã lỗi cũ HTTP 400 text / 500 (K3) | 975 lỗi | 0 lỗi | -100,0% | Đạt Target (= 0) |
| Tỷ lệ Rollback nguyên tử 15 cặp đặt chéo 4 ghế (K3 Overlap) | 100,0% | 100,0% | Giữ nguyên | Đạt Target (= 100,0%) |
| Độ trễ xử lý va chạm tranh ghế K3 Booking p95 | 174,90 ms | 47,43 ms | -72,9% (nhanh 3,69x) | Đạt Target (≤ 100,00 ms) |
| Bảo toàn lịch sử đơn hủy trong DB (`1 = Soft Delete`) | 0 | 1 | +1 đv | Đạt Target (= 1) |
| Tỷ lệ khách khác đặt lại ghế thành công ngay sau khi hủy | 100,0% | 100,0% | Giữ nguyên | Đạt Target (= 100,0%) |
| Tỷ lệ chặn hủy vé sát giờ chiếu < 30 phút (HTTP 422) | 0,0% | 100,0% | +100,0 đv | Đạt Target (= 100,0%) |
| Tỷ lệ an toàn khi 2 request đua DELETE cùng 1 vé đồng thời | 0,0% | 100,0% | +100,0 đv | Đạt Target (= 100,0%) |
| Tỷ lệ chỉ tạo đúng 1 đơn khi bắn 13 request trùng `Idempotency-Key` (K5) | 0,0% | 100,0% | +100,0 đv | Đạt Target (= 100,0%) |

---

## D. Chuẩn hóa giao tiếp API và tách phụ thuộc liên module

### 1. Vấn đề
#### a. Lệch chuẩn định dạng phản hồi và thiếu chức năng quản trị theo SPEC
API Booking ban đầu trả trực tiếp Object hoặc List trần, không đồng nhất với chuẩn Envelope `{ data, pagination/meta }` của các module khác trong hệ thống. Ngoài ra, hệ thống chưa có mã đặt vé thân thiện (`bookingCode`), chưa hỗ trợ đường dẫn `/api/v1/bookings/me`, chưa có API quản trị cho Admin xem và lọc toàn bộ đơn đặt vé, và tài liệu đặc tả `docs/booking_requirements.md` bị lệch so với mã nguồn thực tế.

#### b. Thiếu cơ chế đồng bộ trạng thái ghế sang tầng bộ nhớ đệm (Cache)
Khi tầng Read Path áp dụng bộ nhớ đệm Redis cho sơ đồ ghế trống, nếu module Booking đặt hoặc hủy vé mà không thông báo, dữ liệu trên Cache sẽ bị cũ (ghế đã đặt nhưng người khác xem vẫn thấy trống). Tuy nhiên, việc gọi trực tiếp mã nguồn Redis của module khác sẽ phá vỡ ranh giới kiến trúc Modular Monolith.

### 2. Giải pháp
#### a. Chuẩn hóa Envelope phản hồi, mã đặt vé và API Quản trị
- Bọc toàn bộ phản hồi đơn lẻ vào `{ "data": ... }` và phản hồi danh sách vào `{ "data": [...], "pagination": {...}, "meta": {...} }`.
- Sinh mã đặt vé độc nhất dạng `BK-<12 ký tự>` cho mọi đơn vé.
- Mở bổ sung endpoint `GET /api/v1/bookings/me` và `GET /api/v1/admin/bookings` (cho phép Admin lọc linh hoạt theo `status`, `userId`, `showtimeId` kèm phân trang); mở rộng quyền cho Admin xem chi tiết hoặc hủy đơn đặt vé.
- Cập nhật đồng bộ tài liệu `docs/booking_requirements.md` và `docs/theater_booking_contract.md`.

#### b. Phát sự kiện nội bộ (Spring Domain Events) để tách phụ thuộc
- Mỗi khi giao dịch đặt vé hoặc hủy vé thành công, `BookingService` phát ra sự kiện `BookingCreatedEvent` hoặc `BookingCancelledEvent` thông qua `ApplicationEventPublisher`.
- **Lý do:** Tầng Cache (của Thành viên 2) chỉ cần lắng nghe 2 sự kiện này để tự động cập nhật/vô hiệu hóa cache ghế trống theo thời gian thực, giữ cho hai module hoàn toàn độc lập (Loose Coupling) và tuân thủ chặt chẽ quy tắc ArchUnit.

![Kiến trúc tách phụ thuộc bằng Spring Domain Events](images/fig6_domain_events_arch.png)

### 3. Kết quả tổng hợp trên tải hỗn hợp giờ cao điểm (Mixed Workload K6 — 350 req/s)
Khi hợp nhất toàn bộ 4 nhóm cải tiến của Thành viên 1 cùng tầng Cache (TV2) và tầng Hạ tầng/Bảo mật/Cluster (TV3) ở **Lần đo 5 (`f631f00e5a`)**, hệ thống đạt **21/31 chỉ số Target** và ghi nhận bước nhảy vọt trên kịch bản tải hỗn hợp giờ cao điểm **K6**:

| Chỉ số đo lường (K6 — 350 req/s & Ô 7) | Baseline (`21eec61ddf`) | Final (`f631f00e5a`) | Cải thiện | Đánh giá |
|---|---:|---:|---|---|
| Tốc độ chốt đơn thành công giờ cao điểm (K6 201/s) | 4,62 đơn/s | 40,43 đơn/s | +775,1% (8,75x) | Đạt Target (≥ 35,00) |
| Tổng thông lượng hệ thống giờ cao điểm (K6 RPS) | 31,25 req/s | 269,63 req/s | +762,8% (8,63x) | Đang cải thiện *(Target ≥ 350,00)* |
| Độ trễ đặt vé trong tải hỗn hợp giờ cao điểm (K6 Book p95) | 14.216,52 ms | 399,22 ms | -97,2% (nhanh 35,61x) | Đang cải thiện *(Target ≤ 50,00 ms)* |
| Đỉnh vật lý Đơn đặt vé giờ cao điểm (Ô 7 — K6 Peak 201/s) | 6,60 đơn/s | 34,00 đơn/s | +415,2% (5,15x) | Đang cải thiện *(Target ≥ 50,00)* |
| Đỉnh vật lý Tổng thông lượng hỗn hợp (Ô 7 — K6 Peak RPS) | 49,58 req/s | 229,00 req/s | +361,9% (4,62x) | Đang cải thiện *(Target ≥ 350,00)* |
| Đỉnh giữ chuẩn SLA Tổng thông lượng hỗn hợp (Ô 7 — K6 Max SLA RPS) | 0,00 req/s | 0,00 req/s | Giữ nguyên | Chưa đạt *(Target ≥ 250,00)* |

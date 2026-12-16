# Cinema Backend

REST API quản lý rạp chiếu phim (đăng ký/đăng nhập, quản lý phim, phòng chiếu, suất chiếu, sơ đồ ghế và đặt vé) xây dựng bằng Java 21, Spring Boot 3.5, PostgreSQL 17 và Redis 7 theo kiến trúc Modular Monolith.

---

## 1. Giới thiệu tổng quan & Điểm nổi bật Phase 2

Ở **Phase 1**, hệ thống hoàn thiện đủ luồng nghiệp vụ cơ bản cho 4 module (`identity`, `movie`, `theater`, `booking`) trên mô hình đơn node Spring Boot + PostgreSQL. Tuy nhiên, khi chạy kiểm thử tải thật bằng k6 Open Model, bản gốc bộc lộ nhiều điểm nghẽn: khóa độc quyền suất chiếu gây tuần tự hóa đặt vé, lỗi N+1 truy vấn ở cả đặt vé lẫn lịch sử/phòng chiếu, chưa có cache, xóa cứng mất dữ liệu hủy vé và chưa chặn tấn công DoS vào BCrypt.

Ở **Phase 2**, nhóm giữ nguyên lõi Modular Monolith 3 tầng nhưng tối ưu toàn diện hiệu năng, tính đúng đắn dữ liệu, bảo mật và khả năng mở rộng:

- **Tối ưu luồng ghi & đồng thời:** Đổi khóa suất chiếu từ `FOR UPDATE` sang `FOR SHARE`, thu hẹp transaction bằng `TransactionOperations`, sắp xếp `seatIds` chống Deadlock, gom batch `IN`, chuyển hủy vé sang Soft Delete (`V9`) kèm Partial Unique Index, chặn hủy dưới 30 phút và bổ sung `Idempotency-Key` ACID (`V10`).
- **Tối ưu luồng đọc & Cache đa tầng:** Dùng DTO Projection + `Pageable` (`V11`), Partial Index (`V12`), gom N+1 phòng chiếu Admin; bổ sung Caffeine L1, Redis L2 (kèm fallback DB), Atomic Seat Hold 5 phút, Redis Streams cho đặt vé bất đồng bộ và đồng bộ L1 đa node qua Redis Pub/Sub.
- **Bảo mật, Runtime & Quan sát:** Thêm Bucket4j + Redis Rate Limit (`HTTP 429`), `POST /api/v1/auth/logout` với Redis JWT Blacklist, chuẩn mật khẩu NIST 128 ký tự, CORS + Security Headers; bật Java 21 Virtual Threads, tối ưu HikariCP/JDBC batching/Dockerfile; xuất `/actuator/prometheus`, Grafana và MDC `requestId`.
- **Mở rộng ngang:** Cấu hình cụm 3 node API stateless phía sau Nginx Load Balancer (`compose.yaml`).

---

## 2. Công nghệ sử dụng

| Nhóm | Công nghệ / Thư viện | Vai trò trong hệ thống |
|---|---|---|
| Ngôn ngữ & Framework | Java 21 (Virtual Threads), Spring Boot 3.5, Spring Data JPA / Hibernate | Xây dựng REST API Modular Monolith, xử lý đồng thời cao và JDBC Batching |
| Cơ sở dữ liệu & Migration | PostgreSQL 16/17, HikariCP, Flyway (`V1`–`V12`) | Lưu trữ ACID, khóa `FOR SHARE`/`FOR UPDATE`, Partial Unique Index, quản lý schema |
| Bộ nhớ đệm & Hàng đợi | Caffeine (L1), Redis 7 (L2, Pub/Sub, Streams, Lua/SETNX) | Giảm tải đọc DB, giữ ghế tạm 5 phút, đặt vé bất đồng bộ và đồng bộ cache đa node |
| Bảo mật & Xác thực | Spring Security, JWT (`jti` Blacklist), PBKDF2 / BCrypt, Bucket4j | Xác thực stateless có thu hồi tức thì, mật khẩu NIST 128 ký tự, Rate Limiting `429` |
| Hạ tầng & Cân bằng tải | Docker, Docker Compose, Nginx (`least_conn`, GZIP) | Đóng gói container tối ưu JVM/cgroups và cân bằng tải cụm API stateless |
| Giám sát & Tài liệu API | Spring Actuator, Micrometer, Prometheus, Grafana, OpenAPI / Swagger UI | Xuất metrics HTTP/HikariCP/JDBC/GC, log tracing MDC `requestId` và tài liệu API |
| Kiểm thử & Đo tải | JUnit 5, Testcontainers, ArchUnit, k6 Open Model (`load_test_v2`) | Kiểm thử đơn vị/tích hợp trên DB thật, kiểm soát kiến trúc và đo tải đối chứng |

---

## 3. Chức năng chính và phân quyền

| Module | Chức năng chính |
|---|---|
| Identity | Đăng ký tài khoản Customer, đăng nhập JWT, đăng xuất thu hồi token (JWT Blacklist), xem hồ sơ cá nhân |
| Movie | Xem danh sách/chi tiết phim (có phân trang, lọc trạng thái, cache L1); Admin tạo, sửa, xóa mềm phim |
| Theater | Quản lý phòng chiếu (phân trang, batch query), sơ đồ ghế; tạo, xem và hủy suất chiếu |
| Booking | Xem sơ đồ ghế trống (cache L2), giữ ghế tạm 5 phút, đặt vé đồng bộ (`Idempotency-Key`) hoặc bất đồng bộ (Redis Streams), xem lịch sử phân trang, hủy vé Soft Delete (`>= 30 phút`), Admin xem/lọc toàn bộ đơn |

Phân quyền:
- **Guest (Public):** Đăng ký, đăng nhập, xem phim, xem suất chiếu và trạng thái ghế.
- **Customer:** Quyền của Guest + đăng xuất, giữ ghế tạm, tạo/xem/hủy đơn đặt vé của chính mình.
- **Admin:** Quản lý phim, phòng chiếu, suất chiếu; xem, lọc và hủy mọi đơn đặt vé trên hệ thống.

---

## 4. Kiến trúc và cấu trúc thư mục (Phase 2)

Hệ thống giữ kiến trúc Modular Monolith 3 tầng (`api -> business -> data`) cho từng module, siết chặt luật phụ thuộc bằng `ArchitectureTest` (ArchUnit). Giao tiếp giữa `booking` và tầng `cache`/`redis` tách rời thông qua Spring Domain Events (`BookingCreatedEvent`, `BookingCancelledEvent`).

```mermaid
flowchart TB
    Client["Client / k6 Open Model"]
    Nginx["Nginx Reverse Proxy & Load Balancer (Least Connections)"]

    subgraph Cluster["Stateless API Cluster (1-3 Spring Boot Nodes - Java 21 Virtual Threads)"]
        Edge["Bảo vệ biên & Quan sát (config/**): RequestIdFilter, Bucket4j Rate Limit, JWT Blacklist, Headers"]

        subgraph Modules["Modular Monolith 3 tầng (modules/**)"]
            ID["identity (Auth, Logout, NIST 128)"]
            MV["movie (Read + @CacheEvict)"]
            TH["theater (ShowtimeMetadata, FOR SHARE / FOR UPDATE, Batch IN)"]
            BK["booking (Lean Tx, Batch IN, Soft Delete V9, Idempotency V10, Projection V11)"]
        end

        Cache["Cache & Đồng bộ (cache/**, redis/**, cluster/**): Caffeine L1, Redis Pub/Sub, Domain Events"]
    end

    Redis["Redis 7 (L2 Cache, Seat Hold 5p, Rate Limit, JWT Blacklist, Streams, Pub/Sub)"]
    PG["PostgreSQL 17 (FOR SHARE, Partial Unique Index, ACID Idempotency, Index V11-V12)"]
    Mon["Observability (/actuator/prometheus -> Prometheus -> Grafana)"]

    Client --> Nginx --> Edge --> Modules
    MV --> Cache
    TH --> Cache
    BK -->|"BookingCreated / Cancelled Event"| Cache
    Edge --> Redis
    Cache --> Redis
    Modules --> PG
    Cluster --> Mon
```

Cấu trúc mã nguồn chính:

```text
src/main/java/com/example/cinema/
  config/         Security, JWT Blacklist, Rate Limit, Observability, Runtime tuning
  shared/api/     ErrorResponse chuẩn, RequestIdFilter (MDC)
  cache/          Caffeine L1, cổng giao tiếp cache/hold/async, SeatMapPayloadCache
  redis/          Redis L2, Atomic Seat Hold, Redis Streams, Event Listeners
  cluster/        Đồng bộ vô hiệu hóa L1 đa node qua Redis Pub/Sub
  modules/
    identity/{api,business,data}/
    movie/{api,business,data}/
    theater/{api,business,config,data}/
    booking/{api,business,data}/
src/main/resources/
  db/migration/   Flyway migrations (V1 - V12)
infra/            Cấu hình Nginx, Prometheus, Grafana
load_test_v2/     Bộ kịch bản đo tải k6 Open Model (K1 - K6, Ceiling, A/B)
docs/
  phase1/         Tài liệu SPEC, ADR, OpenAPI và báo cáo Phase 1
  phase2/         Phân tích điểm yếu, kiến trúc, phân công và kết quả đo Phase 2
```

---

## 5. Vấn đề ở Phase 1, hướng giải quyết và kết quả đối chứng

### Tóm tắt vấn đề và giải pháp

| Nhóm vấn đề (Phase 1) | Hậu quả thực tế | Giải pháp triển khai (Phase 2) |
|---|---|---|
| Khóa `FOR UPDATE` trên `showtimes` và `@Transactional` bao trùm | Khách đặt ghế khác nhau cùng suất vẫn phải xếp hàng tuần tự (`3,88 đơn/s`, `p95 = 52,6 giây`) | Đổi sang `FOR SHARE` cho đặt vé, giữ `FOR UPDATE` cho hủy suất; thu hẹp transaction bằng `TransactionOperations`; sắp xếp `seatIds` chống Deadlock |
| N+1 truy vấn ở Booking, lịch sử đơn và Admin phòng chiếu; nạp thừa 150-300 ghế | Lịch sử 2.000 đơn tốn 2.001 SQL (`p95 = 53,5 giây`, 190 KB JSON); 30 phòng Admin mất `2,51 giây` | Batch `IN (:seatIds)`, tách `ShowtimeMetadata` nhẹ, DTO Projection + `Pageable` (`V11`), batch + phân trang Admin, Partial Index (`V12`) |
| Không có tầng Cache; lặp tuần tự hóa JSON/GZIP; đơn node API (SPOF) | 100% lưu lượng đọc đánh thẳng xuống PostgreSQL (`DB CPU = 19,70%`), giới hạn CPU 1 node | Caffeine L1 + Redis L2 (fallback DB), `SeatMapPayloadCache` (Pre-Gzip theo Version), Domain Events + Redis Pub/Sub, cụm stateless sau Nginx (`least_conn`) |
| Tranh chấp ghế trả lỗi `400/500`, hủy vé xóa cứng, thiếu `Idempotency-Key` | Mất lịch sử giao dịch, hủy sát giờ vẫn lọt, lỗi mạng dễ tạo đơn trùng hoặc báo lỗi sai | Bắt `uq_active_booking_seat` trả `409 SEAT_ALREADY_BOOKED`; Soft Delete (`V9`), chặn hủy `< 30 phút` (`422`) + khóa hủy kép; `Idempotency-Key` ACID (`V10`) |
| Không Rate Limit, JWT không thu hồi được, mật khẩu tối đa 16 ký tự, hardcode secret | Tấn công BCrypt đẩy API CPU lên `63,68%`, độ trễ khách thật `11,4 giây`; token lộ không hủy được | Bucket4j + Redis Rate Limit (`429`, Fail-closed), `POST /auth/logout` lưu `jti` vào Redis Blacklist (`401`), PBKDF2 chuẩn NIST 128 ký tự, Fail-fast JWT Secret, CORS + Security Headers |
| HikariCP mặc định 10 kết nối, chưa bật Virtual Threads/Batch/GZIP, JVM không theo cgroups | Cạn connection pool (`816` HikariCP timeout ở B6), RSS Java phình `1.100,9 – 1.665,8 MiB` dễ OOMKilled | Java 21 Virtual Threads, HikariCP 50 (timeout 3s), JDBC Batch 25, GZIP, cờ JVM Container (`MaxRAMPercentage=75`, G1GC + Periodic GC 15s, `MALLOC_ARENA_MAX=2`) |
| Thiếu Observability, k6 Closed Model (Coordinated Omission), hở kiểm thử ArchUnit/Smoke | Không truy vết được điểm nghẽn; Closed Model che giấu điểm bão hòa; tắt Booking trong Smoke Test | Micrometer + `/actuator/prometheus` + Grafana + MDC `requestId`; bộ đo `load_test_v2` Open Model + Step-Plateau (`K1`–`K6`); bật lại Smoke Test & siết `ArchitectureTest` |

### Bảng kết quả đo đối chứng Phase 1 (Before) vs Phase 2 (After)

Đo trên Kaggle CPU 4-vCPU, PostgreSQL 16.16 bằng bộ k6 Open Model (`load_test_v2`). Mốc Before: `21eec61ddf`; mốc After: bản hợp nhất `main` (`5650dd8193` / `f631f00e5a`).

| Kịch bản / Hạng mục | Phase 1 (Before) | Phase 2 (After) | Mức cải thiện |
|---|---:|---:|---|
| Đọc phim & sơ đồ ghế (`K1` - RPS / Đỉnh trần SLA) | 835,77 / 947,23 req/s | 1.119,23 / 1.698,10 req/s | Tăng 1,79 lần đỉnh trần |
| Tải DB & Cache Hit khi đọc (`K1` - DB Rows / DB CPU / L1-L2 Hit) | 751,96 rows / 19,70% / 0% | 0,03 rows / 0,02% / 99,81%-99,32% | Giảm 99,9% tải DB |
| Hiệu suất phần cứng tầng đọc (`K1` req/CPU-s) | 472,51 req/CPU-s | 1.308,13 req/CPU-s | Tăng 2,77 lần |
| Đặt vé song song (`K2` - Đơn thành công / Booking p95) | 3,88 đơn/s / 52.687 ms | 50,02 đơn/s / 18,87 ms | Tăng 12,89 lần / nhanh 2.792 lần |
| Đỉnh vật lý đặt vé song song (`K2` Peak) | 8,42 đơn/s | 140,90 đơn/s | Tăng 16,73 lần |
| Tranh chấp ghế (`K3` - Chuẩn `409` / Booking p95) | 0/975 / 174,90 ms | 1.950/1.950 / 47,43 ms | 100% đúng chuẩn / nhanh 3,69 lần |
| Lịch sử 2.000 đơn (`K4` - p95 / JSON / DB Rows) | 53.564 ms / 190 KB / 14.900 | 3,95 ms / 7,2 KB / 17,77 | Nhanh 13.561 lần / giảm 96,2% payload |
| 30 phòng chiếu Admin (`K4` - p95 / Payload) | 2.514,07 ms / 888,6 KB | 1,84 ms / 5,9 KB | Nhanh 1.366 lần / giảm 99,3% payload |
| Hủy vé Soft Delete, chặn `< 30p`, hủy kép, `Idempotency-Key` | 0% | 100% | Đạt tuyệt đối |
| Chống BCrypt DoS (`K5` - Chặn `429` / Độ trễ khách thật p95) | 0% / 11.422 ms | 99,40% / 10,88 ms | Nhanh 1.050 lần, API CPU giảm 90,2% |
| Thu hồi JWT khi Logout & mật khẩu NIST 128 ký tự (`K5`) | 0% / 0% | 100% / 100% | Đạt tuyệt đối |
| Tài nguyên JVM & Pool (`K6` - RSS đỉnh / HikariCP Timeout / GZIP) | 1.100,9 MiB / 816 (B6) / 530 KB | 747,5 MiB / 0 / 177 KB | Giảm 32,1% RAM, 0 timeout, giảm 66,6% payload |
| Tải hỗn hợp giờ cao điểm (`K6` - Tổng RPS / Đơn `201/s`) | 27,93 / 4,17 | 238,93 / 35,80 (40,43*) | Tăng 8,55 lần RPS / 8,59 lần chốt đơn |
| Độ trễ đuôi hỗn hợp (`K6` - Read p99 / Book p99) | 20.721 ms / 17.198 ms | 1.647 ms / 595 ms | Nhanh 12,58 lần / 28,92 lần |
| Kiểm thử tự động ArchUnit, Smoke & Observability (`S7.1`) | Chưa bật đủ | 36/36 pass (100%) | Đạt tuyệt đối, 0% lỗi trên ma trận A/B |

*\* `40,43 đơn/s` ghi nhận ở mốc `f631f00e5a` (xem chi tiết tại [docs/phase2/result.md](docs/phase2/result.md)).*

---

## 6. Hướng dẫn chạy

### Yêu cầu
- JDK 21
- Docker Desktop hoặc Docker Engine kèm Docker Compose

### Chạy cụm đầy đủ bằng Docker Compose (Nginx + 3 API nodes + PostgreSQL + Redis)

```powershell
if (-not (Test-Path .env)) { Copy-Item .env.example .env }
```

Mở `.env` và đặt `JWT_SECRET` bằng chuỗi ngẫu nhiên tối thiểu 32 byte, sau đó khởi chạy:

```powershell
docker compose up --build -d
docker compose ps
```

Các cổng truy cập mặc định:
- API qua Nginx Load Balancer: `http://localhost:8080` (3 node nội bộ mở tại `8081`, `8082`, `8083`)
- Swagger UI (profile `local`/`test`): `http://localhost:8080/swagger-ui.html`
- Health / Prometheus: `http://localhost:8080/actuator/health/readiness`, `http://localhost:8080/actuator/prometheus`
- PostgreSQL: `localhost:5432` | Redis: `localhost:6379`

Dừng hệ thống (giữ dữ liệu DB):

```powershell
docker compose down
```

### Chạy API trực tiếp bằng Maven (profile `local`)

```powershell
docker compose up -d --wait db redis
$env:JWT_SECRET = '<chuỗi ngẫu nhiên ít nhất 32 byte>'
.\mvnw.cmd spring-boot:run '-Dspring-boot.run.profiles=local'
```

### Chạy bộ kiểm thử tự động (Unit, API, ArchUnit, Smoke & Testcontainers)

```powershell
.\mvnw.cmd clean verify
```

---

## 7. Danh sách API chính

| Module | Method | Endpoint | Quyền | Chức năng |
|---|---|---|---|---|
| Identity | `POST` | `/api/v1/auth/register` | Public | Đăng ký tài khoản `CUSTOMER` (Rate Limit, mật khẩu NIST tới 128 ký tự) |
| Identity | `POST` | `/api/v1/auth/login` | Public | Đăng nhập và cấp JWT Bearer Token (có Rate Limit chống BCrypt DoS) |
| Identity | `POST` | `/api/v1/auth/logout` | Đã đăng nhập | Thu hồi JWT hiện tại vào Redis Blacklist |
| Identity | `GET` | `/api/v1/users/me` | Đã đăng nhập | Xem hồ sơ và role người dùng hiện tại |
| Movie | `GET` | `/api/v1/movies` | Public | Danh sách phim (phân trang, lọc trạng thái, cache L1) |
| Movie | `GET` | `/api/v1/movies/{movieId}` | Public | Chi tiết phim (cache L1) |
| Movie | `POST/PATCH/DELETE` | `/api/v1/admin/movies/{movieId}` | Admin | Tạo, cập nhật, xóa mềm phim và tự động xóa cache |
| Theater | `GET` | `/api/v1/showtimes?movieId=&date=` | Public | Xem suất chiếu `SCHEDULED` trong ngày (cache L2 Redis) |
| Theater | `GET` | `/api/v1/showtimes/{id}` | Public | Xem chi tiết suất chiếu |
| Theater | `GET/POST/DELETE` | `/api/v1/admin/auditoriums` | Admin | Danh sách phòng (phân trang, batch), tạo và xóa mềm phòng chiếu |
| Theater | `POST/DELETE` | `/api/v1/admin/showtimes` | Admin | Tạo suất chiếu và hủy suất chiếu (khóa `FOR UPDATE`) |
| Booking | `GET` | `/api/v1/showtimes/{id}/seats` | Public | Xem sơ đồ ghế và trạng thái ghế trống/đã đặt (cache L1 + L2) |
| Booking | `POST/DELETE/GET` | `/api/v1/showtimes/{id}/seats/holds` | Đã đăng nhập | Giữ ghế tạm thời 5 phút trên Redis (`SETNX`/Lua) và giải phóng ghế |
| Booking | `POST` | `/api/v1/bookings` | Đã đăng nhập | Đặt 1-8 ghế (hỗ trợ header `Idempotency-Key`, trả `409` chuẩn JSON khi trùng) |
| Booking | `POST/GET` | `/api/v1/bookings/async` | Đã đăng nhập | Đẩy yêu cầu đặt vé vào Redis Streams và tra cứu trạng thái xử lý |
| Booking | `GET` | `/api/v1/bookings` hoặc `/api/v1/bookings/me` | Đã đăng nhập | Lịch sử đặt vé cá nhân (DTO Projection + phân trang) |
| Booking | `GET/DELETE` | `/api/v1/bookings/{bookingId}` | Chủ đơn / Admin | Xem chi tiết và hủy đơn Soft Delete (chặn hủy dưới 30 phút trước giờ chiếu) |
| Booking | `GET` | `/api/v1/admin/bookings` | Admin | Xem và lọc toàn bộ đơn đặt vé theo `status`, `userId`, `showtimeId` |
| System | `GET` | `/actuator/health/{liveness,readiness}` | Public | Kiểm tra trạng thái sống và sẵn sàng của dịch vụ |
| System | `GET` | `/actuator/prometheus` | Monitoring | Xuất metric HTTP, HikariCP, Hibernate và JVM GC cho Prometheus |

---

## 8. Tài liệu dự án

### Phase 2 (Tối ưu hiệu năng, bảo mật và đối chứng)
- Mục lục Phase 2: [docs/phase2/README.md](docs/phase2/README.md)
- Phân tích điểm yếu Phase 1 & Đề xuất Phase 2: [docs/phase2/analysis/phase1-weaknesses-and-proposals.md](docs/phase2/analysis/phase1-weaknesses-and-proposals.md)
- Sơ đồ kiến trúc Phase 1 vs Phase 2: [docs/phase2/analysis/architecture-evolution.md](docs/phase2/analysis/architecture-evolution.md)
- Bảng phân công 30 đầu việc cho 3 thành viên: [docs/phase2/task.md](docs/phase2/task.md)
- Tổng hợp kết quả đo toàn hệ thống: [docs/phase2/result.md](docs/phase2/result.md)
- Kết quả đo chi tiết từng thành viên:
  - [docs/phase2/performance/TV1-Booking/result.md](docs/phase2/performance/TV1-Booking/result.md)
  - [docs/phase2/performance/TV2-SQL & CACHING/result.md](docs/phase2/performance/TV2-SQL%20%26%20CACHING/result.md)
  - [docs/phase2/performance/TV3-Security/result.md](docs/phase2/performance/TV3-Security/result.md)
- Báo cáo chi tiết từng thành viên:
  - Thành viên 1 (Booking & Lock): [docs/phase2/report-huy.md](docs/phase2/report-huy.md)
  - Thành viên 2 (Read Path & Caching): [docs/phase2/report-khue.md](docs/phase2/report-khue.md)
  - Thành viên 3 (Security, Runtime & QA): [docs/phase2/report-khanh.md](docs/phase2/report-khanh.md)

### Phase 1 (Đặc tả nền tảng)
- Đặc tả hệ thống: [docs/phase1/SPEC.md](docs/phase1/SPEC.md)
- Quyết định kiến trúc Modular Monolith 3 tầng: [docs/phase1/adr/001-modular-monolith-3-tier.md](docs/phase1/adr/001-modular-monolith-3-tier.md)
- Yêu cầu Booking & hợp đồng Theater-Booking: [docs/phase1/booking_requirements.md](docs/phase1/booking_requirements.md), [docs/phase1/theater_booking_contract.md](docs/phase1/theater_booking_contract.md)
- OpenAPI JSON: [docs/phase1/openapi.json](docs/phase1/openapi.json)

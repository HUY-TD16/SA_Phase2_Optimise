# KIẾN TRÚC HỆ THỐNG PHASE 1 (TRƯỚC) VÀ PHASE 2 (SAU)

Tài liệu này mô tả cấu trúc kiến trúc gốc ở Phase 1, các giới hạn gặp phải khi tải tăng và kiến trúc sau khi hoàn thiện Phase 2 trên mã nguồn `cinema-backend`.

---

## 1. Kiến trúc Phase 1 (Trước tối ưu)

Phase 1 triển khai theo mô hình Modular Monolith 3 tầng (`api -> business -> data`) trên 1 container Spring Boot kết nối trực tiếp vào 1 instance PostgreSQL. Toàn bộ request đọc và ghi đều đi thẳng xuống database, không có tầng đệm, không có lớp chặn tần suất trước BCrypt và luồng đặt vé khóa độc quyền từng suất chiếu bằng `SELECT ... FOR UPDATE`.

```mermaid
flowchart TB
    Client["Client / k6 Load Generator"]

    subgraph App["Spring Boot Single Node (Tomcat Thread Pool, HikariCP = 10)"]
        Sec["Security Filter Chain (Stateless JWT, không Rate Limit, không Blacklist)"]

        subgraph Modules["Modular Monolith (api -> business -> data)"]
            ID["identity (Auth, BCrypt cost=10)"]
            MV["movie (Read/Admin)"]
            TH["theater (Auditorium, Showtime, Seat)"]
            BK["booking (Create, Cancel, History)"]
        end
    end

    PG["PostgreSQL 16 (Single Instance)\n- Khóa FOR UPDATE trên showtimes\n- Unique tĩnh trên booking_seats\n- Xóa cứng khi hủy vé\n- N+1 query tại Booking, History, Admin"]

    Client -->|"HTTP trực tiếp"| Sec
    Sec --> ID
    Sec --> MV
    Sec --> TH
    Sec --> BK

    BK -->|"Gọi trực tiếp & nạp đủ 150-300 ghế"| TH
    ID --> PG
    MV -->|"100% query đọc xuống DB"| PG
    TH -->|"100% query đọc xuống DB"| PG
    BK -->|"Long @Transactional + FOR UPDATE"| PG
```

### Giới hạn chính của kiến trúc Phase 1
- **Nút thắt đơn node và DB:** Không có cache L1/L2 nên toàn bộ lưu lượng đọc phim, lịch chiếu và sơ đồ ghế đều đánh thẳng xuống PostgreSQL.
- **Tuần tự hóa đặt vé:** Khóa `FOR UPDATE` trên dòng `showtimes` ép các khách đặt ghế khác nhau trong cùng suất chiếu phải xếp hàng tuần tự, đồng thời giữ kết nối HikariCP (mặc định 10 kết nối) trong suốt thời gian xử lý.
- **Lỗ hổng bảo mật và mất dữ liệu:** Không có giới hạn tần suất trên `/api/v1/auth/login` (dễ bị BCrypt DoS), JWT không thu hồi được sau khi logout và hủy vé xóa cứng làm mất lịch sử giao dịch.
- **Thiếu khả năng quan sát:** Chỉ có health check cơ bản, chưa xuất metric Prometheus hay log tracing `requestId`.

---

## 2. Kiến trúc Phase 2 (Sau tối ưu)

Phase 2 giữ nguyên lõi Modular Monolith 3 tầng và siết chặt ranh giới phụ thuộc bằng `ArchitectureTest`, đồng thời bổ sung tầng cân bằng tải Nginx, lớp bảo mật biên, bộ nhớ đệm đa tầng L1/L2, cơ chế đồng thời mới, hàng đợi bất đồng bộ Redis Streams và hệ thống giám sát Prometheus/Grafana.

```mermaid
flowchart TB
    Client["Client / k6 Open Model"]
    Nginx["Nginx Reverse Proxy & Load Balancer (Least Connections, GZIP)"]

    subgraph Cluster["Stateless API Cluster (1-3 Spring Boot Nodes - Java 21 Virtual Threads, HikariCP 30-50)"]
        subgraph Edge["Lớp bảo vệ & Quan sát (config/**)"]
            Obs["RequestIdFilter (MDC) + SlowRequestLoggingFilter"]
            Rate["Bucket4j Rate Limiter (/auth/login, /register -> HTTP 429)"]
            Jwt["JWT Blacklist Filter + CORS + Security Headers + NIST 128"]
        end

        subgraph Modules["Modular Monolith 3-Tier (modules/**)"]
            ID["identity (Auth + POST /logout)"]
            MV["movie (Read + @CacheEvict)"]
            TH["theater (ShowtimeMetadata nhẹ, FOR SHARE / FOR UPDATE, Batch IN)"]
            BK["booking (Lean TransactionOperations, Batch IN, Soft Delete V9, Idempotency V10, Projection V11)"]
        end

        subgraph CacheLayer["Bộ nhớ đệm & Đồng bộ (cache/**, redis/**, cluster/**)"]
            L1["L1 Caffeine Cache (Movies, Layout ghế tĩnh, SeatMapPayloadCache)"]
            EvBus["Spring Domain Events (BookingCreatedEvent, BookingCancelledEvent)"]
            PubSub["Redis Pub/Sub Cache Sync (Cluster Invalidation)"]
        end
    end

    subgraph DataInfra["Hạ tầng Dữ liệu & Hàng đợi"]
        Redis["Redis 7\n- L2 Cache (Lịch chiếu, ghế đã đặt + Fallback DB)\n- Atomic Seat Hold (SETNX/Lua TTL 5p)\n- Bucket4j Rate Limit & JWT Blacklist\n- Redis Streams (Async Booking & DLQ)\n- Pub/Sub đồng bộ đa node"]
        PG["PostgreSQL 16 (Migrations V9 - V12)\n- FOR SHARE trên showtimes\n- Partial Unique Index uq_active_booking_seat\n- Bảng booking_idempotency_keys (ACID)\n- Partial Index movies & showtimes (V12)"]
    end

    Monitor["Observability Stack\n/actuator/prometheus -> Prometheus -> Grafana"]

    Client --> Nginx
    Nginx --> Obs
    Obs --> Rate
    Rate --> Jwt

    Jwt --> ID
    Jwt --> MV
    Jwt --> TH
    Jwt --> BK

    MV --> L1
    TH --> L1
    L1 -->|"Cache Miss / L2"| Redis
    BK -->|"Phát Event sau commit"| EvBus
    EvBus -->|"Cập nhật cache ghế"| Redis
    PubSub <-->|"Vô hiệu hóa L1 đa node"| Redis

    Rate --> Redis
    Jwt --> Redis
    ID --> Redis
    BK -->|"Seat Hold / Async Streams"| Redis

    ID --> PG
    MV -->|"Fallback / Admin Write"| PG
    TH -->|"Metadata / Partial Index"| PG
    BK -->|"Lean Tx + FOR SHARE + Batch IN"| PG

    Cluster -->|"Metrics HTTP, Hikari, JDBC, GC"| Monitor
```

---

## 3. Bảng so sánh cấu trúc Phase 1 và Phase 2

| Thành phần | Phase 1 (Trước) | Phase 2 (Sau) |
|---|---|---|
| Kiến trúc lõi | Modular Monolith 3 tầng (`api -> business -> data`), chưa chặn truy cập internal class | Giữ Modular Monolith 3 tầng, siết luật phụ thuộc bằng `ArchitectureTest` và bật lại `ApplicationSmokeTest` |
| Triển khai & Runtime | 1 node Spring Boot, Platform Threads, HikariCP 10 kết nối | Hỗ trợ cụm 1-3 node stateless sau Nginx, Java 21 Virtual Threads, HikariCP 30-50, JDBC batching, JVM container flags |
| Đồng thời đặt vé | `FOR UPDATE` trên `showtimes`, `@Transactional` bao trùm, N+1 check ghế | `FOR SHARE` trên `showtimes`, `TransactionOperations` gọn, batch `IN (:seatIds)`, sắp xếp `seatIds` chống Deadlock |
| Dữ liệu & Hủy vé | Xóa cứng `deleteById`, unique constraint tĩnh, không có `Idempotency-Key` | Soft Delete (`V9`) + Partial Unique Index, chặn hủy `< 30 phút` + khóa `FOR UPDATE` chống hủy kép, `Idempotency-Key` ACID (`V10`) |
| Truy vấn đọc & Lịch sử | N+1 ở lịch sử booking và Admin phòng chiếu, không phân trang | DTO Projection + `Pageable` (`V11`), batch `IN` + phân trang Admin, Partial Index (`V12`) |
| Bộ nhớ đệm & Hàng đợi | Không có | Caffeine L1 + Redis L2 (kèm fallback DB), Atomic Seat Hold 5 phút, Redis Streams, Redis Pub/Sub đồng bộ đa node |
| Giao tiếp liên module | Gọi trực tiếp giữa các module | Booking phát `BookingCreatedEvent` / `BookingCancelledEvent` để tầng Cache/Redis lắng nghe độc lập |
| Bảo mật | Không Rate Limit, không thu hồi JWT, mật khẩu tối đa 16 ký tự, hardcode secret local | Bucket4j + Redis Rate Limit (`429`), JWT Logout Blacklist (`401`), NIST 128 ký tự, CORS + Security Headers, bỏ hardcode secret |
| Giám sát & Đo kiểm | Actuator health cơ bản, k6 Closed Model | `/actuator/prometheus`, Grafana, MDC `requestId`, `SlowRequestLoggingFilter`, bộ đo `load_test_v2` Open Model (`K1` - `K6`) |

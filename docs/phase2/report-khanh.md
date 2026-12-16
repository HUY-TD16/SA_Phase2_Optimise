# Báo cáo Phase 2 — Khánh: Security, Runtime & QA

## Chống tấn công DoS và bảo vệ tài nguyên hệ thống

### 1. Vấn đề

Trong hệ thống ban đầu, hai API đăng nhập và đăng ký được mở công khai nhưng không có cơ chế giới hạn tần suất truy cập (Rate Limiting).

Mỗi request đăng nhập đều phải truy vấn PostgreSQL để lấy thông tin người dùng, sau đó sử dụng BCrypt để kiểm tra mật khẩu. BCrypt là thuật toán được thiết kế cố tình tiêu tốn tài nguyên tính toán nhằm chống dò mật khẩu.

Kẻ tấn công có thể lợi dụng đặc điểm này bằng cách liên tục gửi request đăng nhập sai, khiến CPU phải thực hiện hàng loạt phép tính BCrypt không cần thiết. Đây là hình thức tấn công từ chối dịch vụ (DoS) ở tầng ứng dụng.

### 2. Giải pháp

#### a. Rate Limiting Filter

Đặt bộ lọc giới hạn tần suất ngay tại tầng Spring Security, trước khi request đi đến Controller, Database và PasswordEncoder.

Lý do: Nếu chặn request sau khi đã truy vấn Database hoặc thực hiện BCrypt thì tài nguyên hệ thống vẫn bị tiêu hao. Việc chặn ngay tại tầng Filter giúp loại bỏ request vượt giới hạn với chi phí xử lý thấp.

#### b. Thuật toán Token Bucket

Token Bucket là thuật toán giới hạn tần suất dựa trên một thùng chứa token.

Hệ thống cấp cho mỗi địa chỉ IP một thùng chứa 10 token riêng cho từng API đăng nhập và đăng ký:

- Mỗi request tiêu thụ một token.

- Khi hết token, request tiếp theo bị từ chối với HTTP 429 Too Many Requests.

- Sau mỗi chu kỳ 60 giây, thùng được bổ sung token.

#### c. Bucket4j kết hợp Redis

Bucket4j là thư viện Java triển khai thuật toán Token Bucket.

Tuy nhiên, nếu lưu số token trong RAM của từng server, mỗi server sẽ có một bộ đếm riêng. Khi hệ thống mở rộng thành nhiều API node, kẻ tấn công có thể gửi request qua các node khác nhau để vượt giới hạn.

Do đó, sử dụng Redis làm nơi lưu trữ quota tập trung, giúp tất cả API node sử dụng chung một bộ đếm.

Các API node đứng sau Nginx cùng kiểm tra token bucket lưu trong Redis. Vì bộ đếm theo IP được dùng chung, một nguồn tấn công không thể vượt giới hạn bằng cách gửi request luân phiên sang nhiều node.

#### d. Cơ chế Fail-closed

Khi Redis gặp sự cố, hệ thống không thể xác định chính xác số token còn lại.

Thay vì cho phép request đi qua không giới hạn, hệ thống chủ động trả HTTP 503 Service Unavailable.

Lý do: Chấp nhận tạm thời từ chối request xác thực còn hơn để mất hoàn toàn lớp bảo vệ và khiến CPU server bị quá tải.

### 3. Kết quả

| Mã | Chỉ số đo lường | Baseline | Final | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| S1.1 | Tỷ lệ chặn request tấn công BCrypt DoS bằng HTTP 429 (K5) | 0,00% | 99,40% | Tăng 99,40% | >= 95,00% | Đạt |
| S1.1 | Mức chiếm dụng CPU API khi bị tấn công BCrypt DoS (K5) | 60,63% | 6,25% | Giảm 89,7% | <= 25,00% | Đạt |
| S1.1 | Độ trễ p95 của khách thật khi bị tấn công DoS (K5) | 10.181,83 ms | 10,88 ms | Giảm 99,9% (nhanh hơn 935,8 lần) | <= 50,00 ms | Đạt |
| S1.1 | Thông lượng phục vụ khách thật khi bị tấn công (K5 RPS) | 19,10 req/s | 40,00 req/s | Tăng 2,09 lần | >= 40,00 req/s | Đạt |

Ở phép thử tấn công đăng nhập, tỷ lệ request bị chặn bằng HTTP 429 tăng từ 0% lên 99,4%. CPU API giảm từ 60,63% xuống 6,25%; p95 của khách hàng hợp lệ giảm từ 10.181,83 xuống 10,88 ms và thông lượng phục vụ khách hợp lệ tăng từ 19,10 lên 40 req/s.

Biểu đồ đối chứng cho thấy phần lớn request tấn công bị chặn trước bước xử lý mật khẩu: tỷ lệ chặn đạt 99,4%. Trong cùng phép đo, mức CPU khi bị DoS và độ trễ của người dùng hợp lệ đều giảm mạnh, còn thông lượng khách hợp lệ tăng.

## Tăng cường bảo mật xác thực

### 1. Vấn đề

#### a. JWT không thể thu hồi tức thì

JWT là token chứa thông tin xác thực của người dùng, được server ký bằng một khóa bí mật.

JWT truyền thống hoạt động theo mô hình stateless, tức là server không cần lưu trạng thái của từng token. Khi nhận request, server chỉ kiểm tra chữ ký và thời hạn sử dụng của token.

Tuy nhiên, điều này dẫn đến một hạn chế: khi người dùng đăng xuất, server không có thông tin để biết token đó đã bị vô hiệu hóa.

Nếu token bị đánh cắp, kẻ tấn công vẫn có thể sử dụng token cho đến khi hết hạn, với thời gian sống tối đa 1 giờ.

#### b. Hạn chế trong bảo mật mật khẩu

Hệ thống ban đầu chỉ cho phép mật khẩu dài 8–16 ký tự, không hỗ trợ các mật khẩu dạng cụm từ dài (Passphrase).

Ngoài ra, BCrypt truyền thống chỉ xử lý tối đa 72 bytes đầu vào. Nếu đơn thuần tăng giới hạn mật khẩu lên 128 ký tự mà vẫn sử dụng BCrypt cắt cụt đầu vào, hai mật khẩu khác nhau nhưng giống nhau ở 72 bytes đầu có thể được xác thực như nhau.

#### c. JWT Secret bị lưu trong mã nguồn

Hệ thống có sẵn một JWT Secret mặc định trong file cấu hình.

Nếu vô tình triển khai mà không cung cấp Secret mới, server sẽ sử dụng khóa bí mật đã xuất hiện trong Git Repository, tạo nguy cơ giả mạo JWT.

### 2. Giải pháp

#### a. JWT Revocation bằng Redis Blacklist

Blacklist là danh sách chứa các token không còn được phép sử dụng.

Mỗi JWT được bổ sung một mã định danh duy nhất jti (JWT ID), giúp server phân biệt từng token, kể cả khi chúng thuộc cùng một người dùng.

Khi người dùng đăng xuất, hệ thống thực hiện:

- Lấy jti của token hiện tại.

- Lưu jti vào Redis Blacklist.

- Thiết lập TTL bằng thời gian sống còn lại của token.

- Kiểm tra Blacklist trên mỗi request cần xác thực. Nếu token đã bị thu hồi, trả HTTP 401 Unauthorized.

TTL (Time To Live) là thời gian tồn tại của một dữ liệu trong Redis. Khi token hết hạn tự nhiên, Redis cũng tự động xóa thông tin thu hồi vì không còn cần thiết.

Lý do lựa chọn Redis: Redis có tốc độ truy xuất cao, hỗ trợ TTL và chia sẻ trạng thái thu hồi giữa nhiều API node. Hệ thống chỉ cần lưu các token đã bị thu hồi thay vì lưu toàn bộ phiên đăng nhập.

Đồng thời, áp dụng Fail-closed khi Redis gặp sự cố để tránh cho phép token đã thu hồi tiếp tục truy cập.

#### b. Chuyển từ BCrypt sang PBKDF2

PBKDF2 là thuật toán dẫn xuất khóa từ mật khẩu, thực hiện nhiều vòng tính toán nhằm làm tăng chi phí dò mật khẩu. Khác với BCrypt thuần, PBKDF2 không gặp giới hạn cắt cụt 72 bytes.

Hệ thống thực hiện nâng cấp:

- Mở rộng độ dài mật khẩu từ 8–16 lên 8–128 ký tự Unicode.

- Sử dụng PBKDF2 làm thuật toán mặc định cho mật khẩu mới.

- Sử dụng DelegatingPasswordEncoder để duy trì khả năng xác thực mật khẩu cũ bằng BCrypt.

Lý do: Nâng cấp bảo mật mà không làm gián đoạn khả năng đăng nhập của người dùng hiện tại.

#### c. Bảo vệ JWT Secret bằng Fail-fast

Loại bỏ hoàn toàn JWT Secret mặc định khỏi mã nguồn và yêu cầu cung cấp Secret thông qua biến môi trường.

Khi khởi động, hệ thống kiểm tra Secret có độ dài tối thiểu 32 bytes (256 bits). Nếu thiếu hoặc không đạt yêu cầu độ dài, server từ chối khởi động.

Đây là cơ chế Fail-fast, tức là phát hiện lỗi cấu hình và dừng hệ thống ngay từ đầu thay vì tiếp tục hoạt động trong trạng thái không an toàn.

### 3. Kết quả đạt được

| Mã | Chỉ số đo lường | Baseline | Final | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| S2.1 | Tỷ lệ chặn 401 ngay khi dùng lại JWT vừa gọi `/logout` (K5) | 0,00% | 100,00% | Tăng 100,00% | = 100,00% | Đạt |
| S3.1 | Tỷ lệ đăng ký thành công mật khẩu chuẩn NIST > 16 ký tự (K5) | 0,00% | 100,00% | Tăng 100,00% | = 100,00% | Đạt |
| S3.1 | Tỷ lệ đầy đủ HTTP Security Headers (`nosniff`, `Frame`, `CSP`) | 100,00% | 100,00% | Giữ nguyên | = 100,00% | Đạt |

Kiểm tra bảo mật cho thấy token đã logout bị chặn 100%, trong khi baseline chưa thu hồi được token. Đăng ký bằng mật khẩu dài trên 16 ký tự thành công 100%; giới hạn độ dài tăng từ 16 lên 128 ký tự và ứng dụng từ chối khởi động khi JWT secret không đủ 32 byte.

## Tối ưu hiệu năng xử lý hệ thống

### 1. Vấn đề

Hệ thống ban đầu sử dụng các cấu hình mặc định của Spring Boot, Tomcat và Hibernate. Khi số lượng người dùng đồng thời tăng cao, hệ thống xuất hiện nhiều nút thắt.

#### a. Thread Bottleneck – Nút thắt luồng xử lý

Khi người dùng gửi request đến server, Tomcat phân công một Platform Thread để xử lý. Mỗi Platform Thread thường tương ứng với một luồng của hệ điều hành (OS Thread).

Trong mô hình platform thread, mỗi Java thread gắn với một OS thread. Khi request chờ I/O, OS thread tương ứng cũng bị giữ, khiến số request đồng thời bị giới hạn bởi lượng thread hệ điều hành có thể cấp.

Trong quá trình xử lý, nếu request cần truy vấn Database hoặc Redis, thread phải chờ kết quả trả về. Trong thời gian này, thread không thực hiện tính toán nhưng vẫn bị giữ lại cho request hiện tại và tiêu tốn tài nguyên bộ nhớ.

Khi nhiều request đồng thời khiến toàn bộ thread xử lý đều bận hoặc đang chờ I/O, các request mới phải xếp hàng. Điều này làm tăng độ trễ và hạn chế khả năng phục vụ đồng thời của hệ thống.

#### b. Database Bottleneck – Nút thắt kết nối Database

Để thực hiện truy vấn PostgreSQL, mỗi request cần mượn một kết nối từ Connection Pool do HikariCP quản lý. Sau khi hoàn thành công việc, kết nối được trả lại Pool để tái sử dụng.

HikariCP cấp kết nối từ một pool hữu hạn trước khi request truy vấn PostgreSQL. Nếu pool chỉ có 10 kết nối, các request vượt quá số kết nối đang rảnh phải xếp hàng chờ; khi thời gian chờ quá dài sẽ phát sinh timeout.

Tuy nhiên, cấu hình ban đầu chỉ cho phép tối đa 10 kết nối Database.

Ví dụ, nếu có 50 request đồng thời cần truy vấn Database, chỉ 10 request được cấp kết nối, 40 request còn lại phải xếp hàng chờ. Nếu thời gian chờ vượt quá giới hạn cho phép, request sẽ gặp lỗi Connection Timeout.

Điều này khiến tầng Database trở thành nút thắt, ngay cả khi tầng API vẫn còn khả năng tiếp nhận thêm request.

#### c. SQL Overhead – Chi phí giao tiếp với Database

Trong hệ thống đặt vé, một đơn hàng có thể chứa nhiều ghế. Mỗi ghế cần được lưu thành một bản ghi trong Database.

Ví dụ, khi người dùng đặt 8 ghế, Hibernate thực hiện 8 câu lệnh INSERT riêng lẻ thay vì gom chúng thành một nhóm để gửi đi.

Việc gửi từng câu lệnh riêng biệt làm tăng số lần giao tiếp giữa ứng dụng và Database, phát sinh thêm chi phí truyền dữ liệu, xử lý và chờ kết quả.

Khi nhiều người dùng đồng thời đặt vé, các chi phí này tích lũy và làm giảm hiệu năng xử lý của hệ thống.

#### d. Network Overhead – Chi phí truyền tải dữ liệu

Các API như lấy danh sách phim, lịch chiếu và lịch sử đặt vé có thể trả về lượng dữ liệu JSON lớn.

Trong hệ thống ban đầu, dữ liệu JSON được truyền nguyên bản từ server đến client mà không sử dụng cơ chế nén.

Ví dụ, nếu một API trả về 500 KB dữ liệu và có 100 request mỗi giây, server phải truyền khoảng 50 MB dữ liệu mỗi giây.

Điều này gây lãng phí băng thông mạng, làm tăng thời gian truyền tải dữ liệu và ảnh hưởng đến tốc độ phản hồi của hệ thống, đặc biệt khi số lượng người dùng tăng cao.

### 2. Giải pháp

#### a. Java 21 Virtual Threads

Platform Thread truyền thống thường tương ứng với một OS Thread. Khi request thực hiện truy vấn Database hoặc Redis, thread có thể phải chờ kết quả mà không thực hiện công việc tính toán nào.

Nếu có quá nhiều request đồng thời, hệ thống phải duy trì nhiều OS Thread, gây tốn bộ nhớ và chi phí quản lý luồng.

Virtual Thread là luồng nhẹ do JVM quản lý. Khi một Virtual Thread chờ thao tác I/O được hỗ trợ, JVM có thể tạm tách nó khỏi Carrier Thread để Carrier Thread tiếp tục xử lý công việc khác.

Ở mô hình platform thread, bốn request đồng thời cần bốn Java thread và bốn OS thread tương ứng. Thread bị giữ trong lúc chờ I/O nên khó mở rộng số request đang chờ.

Với virtual threads, nhiều luồng ứng dụng V1–V8 có thể được luân phiên chạy trên ít carrier thread hơn. Khi một virtual thread chờ I/O, carrier thread được dùng cho request khác, làm giảm chi phí duy trì nhiều request đồng thời.

#### b. Tối ưu HikariCP Connection Pool

Connection Pool là tập hợp các kết nối Database được tạo sẵn và tái sử dụng.

Thay vì mỗi request phải mở một kết nối PostgreSQL mới, request mượn một kết nối từ Pool, thực hiện truy vấn rồi trả lại.

Hệ thống ban đầu chỉ có 10 kết nối. Khi nhiều request đồng thời truy cập Database, các request còn lại phải chờ kết nối được giải phóng.

Cấu hình HikariCP tăng `maximumPoolSize` từ 10 lên 50, đặt `minimumIdle` là 15 và giảm `connectionTimeout` từ 30 giây xuống 3 giây. Pool rộng hơn giảm hàng đợi thiếu kết nối, còn timeout ngắn hơn giúp lỗi được phát hiện sớm.

Việc giảm timeout từ 30 giây xuống 3 giây cũng giúp request không bị treo quá lâu khi Pool đã cạn kiệt.

Lý do: Giải quyết nút thắt giữa tầng API và Database. Tuy nhiên, số lượng kết nối cần được giới hạn phù hợp với năng lực PostgreSQL, không phải cứ tăng càng nhiều càng tốt.

#### c. Hibernate JDBC Batch

Trong hệ thống đặt vé, một đơn hàng có thể chứa nhiều ghế.Trước đây, nếu người dùng đặt 8 ghế, Hibernate có thể gửi 8 câu lệnh INSERT riêng biệt đến Database.

JDBC Batch cho phép gom nhiều câu lệnh SQL tương tự thành một nhóm để gửi đi theo batch, giảm chi phí giao tiếp giữa API và Database.

Trước tối ưu, Hibernate gửi 8 lệnh `INSERT` riêng tới PostgreSQL cho 8 ghế. Sau khi bật JDBC batching, 8 lệnh được gom vào một batch để giảm số lượt giao tiếp giữa ứng dụng và cơ sở dữ liệu.

Hệ thống cấu hình batch_size = 25, cho phép gom tối đa 25 thao tác tương thích trong một batch.

#### d. Nén dữ liệu bằng GZIP

GZIP là thuật toán nén dữ liệu không mất mát.

Thay vì gửi toàn bộ response JSON nguyên bản, server nén dữ liệu trước khi truyền qua mạng. Client sau đó giải nén để khôi phục nội dung ban đầu.

Hệ thống bật GZIP cho các response phù hợp có kích thước từ 512 bytes trở lên.

Lý do: Giảm dung lượng dữ liệu truyền tải, đặc biệt với các API trả về danh sách phim, lịch chiếu hoặc lịch sử đặt vé.

Tuy nhiên, GZIP cũng tiêu tốn CPU để thực hiện nén. Vì vậy, đây là sự đánh đổi giữa chi phí tính toán và chi phí truyền tải mạng.

### 3. Kết quả

| Mã | Chỉ số đo lường | Baseline | Final | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| S4.1 | Độ trễ đọc giờ cao điểm K6 (Read p95) | 17.692,83 ms | 1.279,51 ms | Giảm 92,8% | <= 30,00 ms | Cải thiện mạnh |

Trong phép đo, dung lượng response K1 giảm từ 7.659 xuống 2.578 byte và response K6 giảm từ 530.237 xuống 177.080 byte. P95 luồng đọc K6 giảm từ 16.118,09 xuống 1.279,51 ms; số lần HikariCP timeout giảm từ 816 xuống 0.

Biểu đồ tổng hợp cho thấy GZIP giảm khoảng hai phần ba dung lượng response ở cả K1 và K6. Đồng thời, p95 luồng đọc K6 giảm 12,60 lần và số timeout của HikariCP được loại bỏ trong phép đo final.

## Tối ưu tài nguyên JVM và Container

### 1. Vấn đề

Ứng dụng Java được triển khai trong Docker Container nhưng chưa có cấu hình quản lý tài nguyên phù hợp.

Để hiểu vấn đề này, cần phân biệt hai loại bộ nhớ chính của JVM:

- Heap Memory: Bộ nhớ dùng để lưu các đối tượng Java, được quản lý bởi Garbage Collector.

- Native/Non-heap Memory: Bộ nhớ dành cho Thread Stack, Metaspace, Direct Buffer, thư viện native và các thành phần khác của JVM.

RSS (Resident Set Size) là lượng bộ nhớ vật lý mà tiến trình đang sử dụng, bao gồm các vùng bộ nhớ resident của Heap và Native Memory.

Trong quá trình kiểm thử tải cao, RSS của API đạt 1.100,9 MiB ở Baseline và từng tăng lên 1.665,8 MiB ở vòng thực nghiệm B4.

Điều này làm tăng nguy cơ OOM (Out of Memory), đặc biệt khi Container bị giới hạn ở mức 1 GB RAM.

### 2. Giải pháp

#### a. Giới hạn tài nguyên Docker và JVM Heap

Cấu hình giới hạn tài nguyên cho API Container:Sử dụng UseContainerSupport để JVM nhận biết giới hạn tài nguyên của Container thông qua cgroups.

Môi trường container giới hạn ứng dụng ở 1.024 MiB RAM và 2 vCPU; `MaxRAMPercentage=75` dành tối đa khoảng ba phần tư phần bộ nhớ khả dụng cho heap. Phần còn lại cần cho native memory, thread stack và các thành phần ngoài heap.

Nếu JVM nhìn thấy 8 GB RAM của máy chủ nhưng không nhận diện giới hạn 1 GB của container, nó có thể tính heap theo mức 8 GB và vượt quota container. Khi bật container support, JVM dựa vào giới hạn 1 GB để đặt ngân sách bộ nhớ phù hợp.

MaxRAMPercentage = 75% giúp JVM xác định kích thước Heap tối đa dựa trên giới hạn RAM của Container, thay vì toàn bộ RAM của máy chủ.

Ví dụ, với Container 1.024 MiB, Heap tối đa theo tỷ lệ này khoảng 768 MiB, phần còn lại dành cho các thành phần ngoài Heap.

Đây là ngân sách dự kiến chứ không phải bảo đảm JVM sẽ luôn nằm dưới giới hạn RAM.

#### b. Tối ưu Garbage Collector

Garbage Collector (GC) là cơ chế tự động thu hồi bộ nhớ của các đối tượng Java không còn được sử dụng. Hệ thống sử dụng G1GC (Garbage First Garbage Collector) - 1 thuật toán của GC nhằm cân bằng hiệu suất xử lý và thời gian tạm dừng ứng dụng để dọn bộ nhớ.

G1GC chia heap thành nhiều region có tỷ lệ dữ liệu còn dùng và dữ liệu có thể thu hồi khác nhau. Nó ưu tiên xử lý các region nhiều rác trước, thay vì quét tất cả region như nhau, để kiểm soát thời gian dừng ứng dụng.

GC dọn rác không đồng nghĩa với JVM trả RAM về hệ điều hành.Bởi vì JVM dự đoán rằng có thể sắp tới sẽ có nhiều request mới. Giữ sẵn bộ nhớ giúp JVM không phải xin lại bộ nhớ từ hệ điều hành → Periodic GC: Định kì thu gọn mỗi 15 giây nếu đủ điều kiện

Lý do: Sau khi lượng request giảm, JVM không nên tiếp tục giữ quá nhiều bộ nhớ không còn cần thiết.

#### c. Kiểm soát Native Memory

Trong môi trường Linux, thư viện glibc có thể tạo nhiều vùng cấp phát bộ nhớ gọi là Memory Arena khi ứng dụng có nhiều thread. Memory Arena có thể hiểu đơn giản là một kho quản lý bộ nhớ để các thread lấy bộ nhớ khi cần.

Khi nhiều thread cùng xin cấp phát qua một memory arena của glibc, chúng có thể tranh chấp khóa và phải chờ. Dùng nhiều arena cho phép các thread cấp phát đồng thời hơn, đồng thời cần giới hạn số arena để tránh tăng bộ nhớ ngoài heap quá mức.

Điều này có thể khiến RSS tăng cao dù Java Heap chưa đầy.

Hệ thống áp dụng các cấu hình:Lý do: Kiểm soát tổng thể mức sử dụng bộ nhớ của JVM, thay vì chỉ tập trung vào Heap.

Các giới hạn native memory gồm `MALLOC_ARENA_MAX=2`, `MaxMetaspaceSize=160m` và `MaxDirectMemorySize=128m`; Periodic G1GC hỗ trợ thu hồi heap dư, còn `ExitOnOutOfMemoryError` giúp tiến trình thoát rõ ràng khi hết bộ nhớ.

### 3. Kết qủa

| Mã | Chỉ số đo lường | Baseline | Final | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| S4.2 | Hiệu suất phần cứng tầng đọc trên 4-vCPU (K1 req/CPU-s) | 472,51 req/CPU-s | 1.308,13 req/CPU-s | Tăng 2,77 lần | >= 600,00 req/CPU-s | Đạt |

Trong phép đo K6, RSS đỉnh của Java API giảm từ 1.100,9 xuống 747,5 MiB. Hiệu suất CPU tầng đọc K1 tăng từ 492,47 lên 1.308,13 req/CPU-s; bộ nhớ giảm khoảng 32,1% và hiệu suất CPU tăng 2,66 lần.

## Giám sát và kiểm chứng hiệu năng thực nghiệm

### 1. Vấn đề

#### a. Thiếu khả năng quan sát hệ thống

Hệ thống ban đầu chỉ có endpoint kiểm tra trạng thái hoạt động cơ bản.

Khi độ trễ tăng cao, nhóm không có đủ dữ liệu để xác định nguyên nhân thực sự đến từ CPU, Garbage Collector, Database, Connection Pool hay Cache.

Do đó, quá trình tối ưu dễ dựa trên phỏng đoán thay vì bằng chứng thực nghiệm.

#### b. Phương pháp kiểm thử tải chưa chính xác

Bộ kiểm thử k6 ban đầu sử dụng Closed Model, tức là mỗi người dùng ảo (Virtual User – VU) phải chờ request hiện tại hoàn thành rồi mới gửi request tiếp theo.

Khi server xử lý chậm, người dùng ảo cũng tự động gửi ít request hơn. Điều này làm giảm tải đúng vào thời điểm hệ thống đang gặp vấn đề, che giấu điểm bão hòa và độ trễ thực tế dưới tải đến liên tục.

Hiện tượng này liên quan đến Coordinated Omission.

#### c. Thiếu quy trình đo đối chứng

Các lần kiểm thử trước đây chưa được chuẩn hóa về môi trường phần cứng, số lần đo, dữ liệu và phương pháp tổng hợp kết quả.

Vì vậy, khó xác định mức cải thiện thực sự đến từ giải pháp tối ưu hay sự khác biệt của môi trường kiểm thử.

### 2. Giải pháp

#### a. Xây dựng hệ thống Observability

Observability là khả năng quan sát và suy luận trạng thái bên trong hệ thống thông qua các dữ liệu mà hệ thống cung cấp.

Nhóm sử dụng ba công cụ chính:

Micrometer thu thập và xuất chỉ số trong ứng dụng Java; Prometheus lấy mẫu và lưu chuỗi thời gian; Grafana dùng các số liệu đó để hiển thị dashboard. Nhờ vậy có thể theo dõi độ trễ, CPU, bộ nhớ và pool khi hệ thống chịu tải.

Các chỉ số quan trọng được thu thập bao gồm:

- HTTP Metrics: Throughput, p95, p99, tỷ lệ lỗi.

- HikariCP Metrics: Số kết nối đang sử dụng, kết nối rảnh và số lần timeout.

- JVM Metrics: Thời gian dừng do Garbage Collector.

- Cache Metrics: Tỷ lệ Cache Hit và Cache Miss.

Nhờ các chỉ số này, nhóm phát hiện Connection Pool bị cạn kiệt trong những vòng kiểm thử trung gian, từ đó có cơ sở điều chỉnh cấu hình và tích hợp các tối ưu truy vấn.

#### b. Chuyển từ Closed Model sang Open Model

Open Model là phương pháp kiểm thử trong đó tốc độ sinh tải được thiết lập độc lập với thời gian phản hồi của server.

Ví dụ, nếu đặt tốc độ 100 request/giây, bộ sinh tải sẽ cố gắng duy trì tốc độ đó ngay cả khi server xử lý chậm, miễn là còn đủ tài nguyên và VU.

Nhóm chuyển toàn bộ bộ kiểm thử K1–K6 sang Open Model, sử dụng constant-arrival-rate và ramping-arrival-rate.

Đồng thời mở rộng các kịch bản kiểm thử tranh chấp ghế, tải hỗn hợp, tải đột biến và tải kéo dài.

Lý do: Đánh giá trung thực hơn khả năng chịu tải, độ trễ đuôi dài và điểm bão hòa của hệ thống.

#### c. Xây dựng quy trình đo đối chứng A/B

A/B Benchmarking là phương pháp so sánh hai phiên bản hoặc hai cấu hình trong những điều kiện kiểm thử tương đương.

Nhóm chuẩn hóa quy trình:

- Sử dụng cùng môi trường Kaggle 4 vCPU.

- Sử dụng cùng quy mô dữ liệu và kịch bản kiểm thử.

- Mỗi kịch bản thực hiện 3 lượt đo, mỗi lượt 60 giây và có 15 giây warmup.

- Lấy Median (trung vị) của các lần đo để giảm ảnh hưởng của những giá trị bất thường.

- Thu thập đồng thời metrics của API, PostgreSQL và Redis.

Quy trình A/B chạy baseline và final trên cùng cấu hình Kaggle 4 vCPU, cùng dữ liệu và kịch bản, mỗi bên ba lượt đo. Giá trị median của latency, throughput, CPU, RAM và tỷ lệ lỗi được dùng để so sánh, tránh kết luận từ một lần chạy đơn lẻ.

Ngoài việc so sánh toàn hệ thống Before/After, nhóm còn xây dựng ma trận A/B để đánh giá riêng tác động của Virtual Threads, HikariCP, GZIP và triển khai nhiều API node.

#### d. Khảo sát giới hạn chịu tải bằng Step-Plateau

Step-Plateau là phương pháp tăng tải theo từng bậc và duy trì tải tại mỗi bậc trong một khoảng thời gian để quan sát trạng thái hệ thống.

Ví dụ, đối với kịch bản K6, nhóm tăng tải qua các mức trong khoảng 200–2.000 request/giây.

Ví dụ, đối với kịch bản K6, nhóm tăng tải qua các mức trong khoảng 200–2.000 request/giây.

Khảo sát Step-Plateau tăng mức tải qua năm bậc 200, 400, 800, 1.200 và 2.000 req/s trong ví dụ. Các bậc trên hình chỉ minh họa phương pháp tăng tải; chúng không phải số thông lượng thực đo của hệ thống.

Phương pháp này giúp xác định hai chỉ số khác nhau:

- Peak RPS: Thông lượng cao nhất mà hệ thống xử lý được.

- Max SLA RPS: Thông lượng cao nhất mà hệ thống vẫn đáp ứng các yêu cầu về độ trễ và tỷ lệ lỗi.

Một hệ thống có thể xử lý được nhiều request nhưng phản hồi quá chậm. Vì vậy, Peak RPS cao không đồng nghĩa với chất lượng phục vụ tốt.

#### e. Quy trình cải tiến dựa trên thực nghiệm

Nhóm thực hiện 8 vòng lặp cải tiến từ B1 đến B8.

Quy trình tối ưu lặp lại theo chuỗi: chạy benchmark, thu thập metrics bằng Prometheus, xác định nút thắt rồi điều chỉnh cấu hình hoặc mã nguồn. Chu trình được lặp qua tám vòng để kiểm tra tác động của từng thay đổi.

Ví dụ, trong quá trình đo, nhóm phát hiện số lần HikariCP Timeout tăng lên 816 ở B6. Sau khi điều chỉnh Connection Pool và tích hợp đầy đủ các tối ưu đọc, phân trang, số lần timeout giảm về 0 ở phiên bản Final.

Đây là minh chứng cho giá trị của việc tối ưu dựa trên dữ liệu thực nghiệm thay vì phỏng đoán.

### 3. Kết quả

| Mã | Chỉ số đo lường | Baseline | Final | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| S5.1 | Trạng thái xuất Prometheus Metrics (`1 = Đã bật`, `0 = Chưa bật`) | 0 | 1 | Đã kích hoạt | = 1 | Đạt |
| S5.1 | Số lỗi cạn kết nối HikariCP trong đo A/B (`hikaricp_timeout`) | 0 | 0 | Giữ nguyên | = 0 | Đạt |
| S6.1 | Số kịch bản k6 Open-Model chạy tự động hoàn chỉnh (`K1`..`K6`) | 6 kịch bản | 6 kịch bản | Giữ nguyên | = 6 kịch bản | Đạt |
| S6.1 | Tỷ lệ vượt qua kiểm tra toàn vẹn DB (`verify-invariants.sql`) | 100,0% | 100,0% | Giữ nguyên | = 100,0% | Đạt |
| S7.1 | Tỷ lệ pass bộ test ArchUnit, Smoke Test và Observability | Chưa bật đủ | 36/36 (100,0%) | Đạt toàn bộ | = 100,0% | Đạt |
| T3.1 | Tỷ lệ lỗi kỹ thuật trong đo A/B 5 cấu hình x 5 mức VU | - | 0,0% | 0 lỗi trên mọi mức tải | = 0,0% | Đạt |

Kết quả đối chứng cuối cho K6 cho thấy p99 đọc giảm từ 20.721,07 xuống 1.646,79 ms và p99 đặt vé giảm từ 17.197,56 xuống 594,58 ms. Đỉnh thông lượng hỗn hợp K6 tăng từ 49,58 lên 207,08 req/s; mức K1 cao nhất còn giữ SLA tăng từ 903,67 lên 1.698,10 req/s. Timeout HikariCP giảm từ 816 xuống 0; tỷ lệ lỗi kỹ thuật K6 giữ ở 0% và kiểm tra toàn vẹn dữ liệu giữ ở 100%.

Biểu đồ tổng hợp đối chiếu baseline và final cho thấy p99 luồng đọc K6 nhanh hơn 12,58 lần, p99 đặt vé nhanh hơn 28,92 lần. Đỉnh thông lượng K6 tăng 4,18 lần và mức tải đọc K1 còn giữ SLA tăng 1,88 lần.

Về độ tin cậy, phép đo final không ghi nhận HikariCP timeout, trong khi baseline có 816 lần ở B6. Tỷ lệ lỗi kỹ thuật K6 giữ ở 0% và các kiểm tra toàn vẹn cơ sở dữ liệu giữ 100% ở cả hai mốc.


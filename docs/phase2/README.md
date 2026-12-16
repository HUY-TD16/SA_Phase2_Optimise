# Báo cáo tổng Phase 2 — Tối ưu hiệu năng và bảo mật Cinema Backend

## Tối ưu truy vấn cơ sở dữ liệu

### 1. Vấn đề

#### a. Query Overhead và Over-fetching – Truy vấn lặp và nạp dữ liệu dư thừa

Trong hệ thống đặt vé ban đầu, mỗi khi khách hàng lựa chọn nhiều ghế, ứng dụng thực hiện một truy vấn Database riêng biệt để kiểm tra trạng thái của từng ghế.

Ví dụ, khi khách hàng đặt 8 ghế, hệ thống phải thực hiện 8 truy vấn liên tiếp xuống PostgreSQL.

→ Mỗi truy vấn đều phát sinh chi phí giao tiếp, thực thi SQL và chờ kết quả từ Database, làm kéo dài thời gian giao dịch đặt vé.

Ngoài ra, hệ thống còn gặp vấn đề Over-fetching, tức là truy xuất nhiều dữ liệu hơn mức thực sự cần thiết.

Với ví dụ một phòng chiếu có 200 ghế, khách chỉ đặt 8 ghế nhưng cách xử lý cũ vẫn nạp cả 200 ghế vào Java Heap. Như vậy có 192 ghế được đọc và giữ trong bộ nhớ dù không phục vụ yêu cầu này.

Mỗi khi khách hàng đặt vé, ứng dụng tải toàn bộ danh sách từ 150–300 ghế vật lý của phòng chiếu lên Java Heap, mặc dù khách hàng chỉ lựa chọn từ 1–8 ghế.

→ Điều này làm tăng lượng dữ liệu Database phải xử lý, tiêu tốn bộ nhớ Heap và tăng áp lực lên Garbage Collector.

#### b. N+1 Query và thiếu phân trang trong lịch sử đặt vé

N+1 Query là hiện tượng hệ thống thực hiện một truy vấn ban đầu để lấy danh sách dữ liệu, sau đó tiếp tục thực hiện N truy vấn bổ sung để lấy thông tin của từng phần tử trong danh sách.

Trong hệ thống ban đầu, khi người dùng xem lịch sử đặt vé, ứng dụng tải toàn bộ danh sách đơn hàng, sau đó tiếp tục truy vấn thông tin ghế của từng đơn, mặc dù màn hình lịch sử tóm tắt không cần hiển thị thông tin này.

Ví dụ, nếu người dùng có 2.000 đơn đặt vé, hệ thống có thể thực hiện tới 2.001 truy vấn SQL trong một request.

Khi xem lịch sử gồm 2.000 đơn, cách cũ lấy danh sách đơn bằng một truy vấn rồi tiếp tục truy vấn ghế riêng cho từng đơn. Tổng cộng một lần xem lịch sử có thể phát sinh 2.001 truy vấn SQL.

Bên cạnh đó, hệ thống chưa áp dụng phân trang, khiến toàn bộ lịch sử đặt vé được trả về trong một response JSON.

→ Khi số lượng đơn hàng tăng cao, cả chi phí truy vấn Database, mức tiêu thụ bộ nhớ và dung lượng dữ liệu truyền tải đều tăng theo.

#### c. SQL Overhead – Chi phí giao tiếp với Database

Trong hệ thống đặt vé, một đơn hàng có thể chứa nhiều ghế. Mỗi ghế cần được lưu thành một bản ghi trong Database.

Ví dụ, khi người dùng đặt 8 ghế, Hibernate thực hiện 8 câu lệnh INSERT riêng lẻ thay vì gom chúng thành một nhóm để gửi đi.

→ Việc gửi từng câu lệnh riêng biệt làm tăng số lần giao tiếp giữa ứng dụng và Database, phát sinh thêm chi phí truyền dữ liệu, xử lý và chờ kết quả.

→ Khi nhiều người dùng đồng thời đặt vé, các chi phí này tích lũy và làm giảm hiệu năng xử lý của hệ thống.

### 2. Giải pháp

#### a. Batch Query và Lightweight Metadata

Batch Query là kỹ thuật xử lý nhiều đối tượng dữ liệu trong cùng một truy vấn, thay vì thực hiện từng truy vấn riêng biệt.

Hệ thống sử dụng mệnh đề IN để kiểm tra trạng thái của toàn bộ danh sách ghế khách hàng lựa chọn chỉ bằng một truy vấn Database.

Với đơn đặt 8 ghế, cách cũ kiểm tra từng ghế bằng 8 truy vấn SQL; cách mới dùng một truy vấn `IN` để kiểm tra cả 8 ghế. Số lượt gọi cơ sở dữ liệu cho bước này giảm từ 8 xuống 1.

Thay vì tải toàn bộ 150–300 ghế của phòng chiếu, hệ thống chỉ tải thông tin của những ghế khách hàng thực sự lựa chọn.

Trong cùng ví dụ phòng có 200 ghế và khách đặt 8 ghế, bước kiểm tra trước tối ưu phải nạp 200 ghế; sau tối ưu chỉ xử lý 8 ghế được yêu cầu cùng thông tin suất chiếu cần thiết.

Đồng thời, hệ thống sử dụng cấu trúc dữ liệu gọn nhẹ (Lightweight Metadata) để chỉ truy xuất những thông tin cần thiết của suất chiếu như mã suất chiếu, mã phòng, thời gian chiếu, giá vé và trạng thái.

Đối tượng `Showtime` cũ mang cả danh sách 200 ghế khi bước xử lý chỉ cần mã suất chiếu, mã phòng, giờ chiếu, giá vé và trạng thái. `ShowtimeMetadata` giữ đúng các trường cần thiết nên không tải danh sách ghế ở bước này.

Lý do: Giảm số lần giao tiếp với Database, loại bỏ dữ liệu truy xuất dư thừa và giảm lượng bộ nhớ tạm thời được cấp phát trên Java Heap.

#### b. Pagination – Phân trang dữ liệu

Pagination là kỹ thuật chia một tập dữ liệu lớn thành nhiều trang nhỏ, giúp hệ thống chỉ cần truy xuất một phần dữ liệu trong mỗi request.

Hệ thống áp dụng phân trang cho API lịch sử đặt vé với kích thước mặc định 20 đơn hàng/trang và tối đa 100 đơn hàng/trang.

Nếu một khách có 2.000 đơn, cách cũ trả cả 2.000 đơn trong một request. Sau khi phân trang, mỗi request chỉ lấy khoảng 20 đơn; phần lớn dữ liệu không cần xem ngay không còn được truyền và xử lý ở lần tải đầu.

Ví dụ, đối với người dùng có 2.000 đơn hàng, hệ thống chỉ cần trả về 20 đơn trong lần truy cập đầu tiên. Khi người dùng chuyển sang trang tiếp theo, hệ thống mới truy xuất các đơn hàng tương ứng.

Lý do: Giới hạn lượng dữ liệu xử lý trên mỗi request, giảm mức tiêu thụ bộ nhớ, dung lượng JSON và độ trễ phản hồi.

#### d. Database Index – Tối ưu tìm kiếm dữ liệu

Index (chỉ mục) là cấu trúc dữ liệu bổ sung trong Database, giúp hệ quản trị cơ sở dữ liệu tìm kiếm các bản ghi phù hợp mà không nhất thiết phải duyệt qua toàn bộ bảng.

Hệ thống bổ sung Partial Index (chỉ mục trên một phần dữ liệu) để tối ưu các truy vấn lọc theo trạng thái, suất chiếu và sắp xếp theo thời gian đặt vé.

Trong ví dụ 10 đơn hàng, chỉ 3 đơn đang `CONFIRMED`; các đơn còn lại đã hủy. Partial index chỉ lập chỉ mục cho 3 đơn còn hiệu lực, dù cơ sở dữ liệu vẫn lưu đủ cả 10 đơn để giữ lịch sử.

Lý do: Giảm số lượng bản ghi PostgreSQL phải đọc và giảm chi phí tìm kiếm, lọc, sắp xếp khi lượng dữ liệu ngày càng lớn.

### 3. Kết quả

| Mã | Chỉ số đo lường | Baseline | Final | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| B2.1 | Số câu SQL kiểm tra ghế trống khi đặt 1 đơn 8 ghế | 8 queries | 1 query | Giảm 87,5% (giảm 8 lần) | <= 1 query | Đạt |
| B2.1 | Hiệu suất phần cứng xử lý đặt vé (K2 req/CPU-s) | 2,77 req/CPU-s | 78,01 req/CPU-s | Tăng 28,16 lần (+2.716,2%) | >= 80,00 req/CPU-s | Cải thiện mạnh |
| B6.1 | Thông lượng kịch bản lịch sử và phòng chiếu (K4 RPS) | 10,37 req/s | 80,02 req/s | Tăng 7,72 lần (+671,6%) | >= 80,00 req/s | Đạt |
| B6.1 | Độ trễ xem lịch sử user có 100 đơn (`tier100 p95`) | 6.074,24 ms | 3,98 ms | Giảm 99,93% (nhanh hơn 1.526 lần) | <= 15,00 ms | Đạt |
| B6.1 | Độ trễ xem lịch sử user có 2.000 đơn (`tier2000 p95`) | 53.564,12 ms | 3,95 ms | Giảm 99,99% (nhanh hơn 13.561 lần) | <= 15,00 ms | Đạt |
| B6.1 | Dung lượng JSON trả về khi xem lịch sử 2.000 đơn | 190.001 Bytes | 7.209 Bytes | Giảm 96,2% (nhỏ hơn 26,36 lần) | <= 5.000 Bytes | Cải thiện mạnh |
| B6.1 | Số dòng PostgreSQL đọc trên mỗi request lịch sử (K4) | 14.899,59 rows/req | 17,77 rows/req | Giảm 99,88% (giảm 838 lần) | <= 25,00 rows/req | Đạt |
| B6.1 | Đỉnh vật lý lịch sử và phòng chiếu (K4 Peak RPS) | 27,58 req/s | 874,70 req/s | Tăng 31,72 lần (+3.071,5%) | >= 150,00 req/s | Đạt |
| R2.1 | Độ trễ lấy 30 phòng chiếu Admin (K4 Admin p95) | 2.514,07 ms | 1,84 ms | Giảm 99,9% (nhanh hơn 1.366 lần) | <= 20,00 ms | Đạt |
| R2.1 | Thông lượng kịch bản Lịch sử và Phòng chiếu (K4 RPS) | 11,00 req/s | 80,02 req/s | Tăng 7,27 lần (+627,4%) | >= 80,00 req/s | Đạt |
| R2.2 | Số dòng PostgreSQL đọc trên mỗi request K4 (DB Rows/req) | 14.987,21 rows/req | 28,17 rows/req | Giảm 99,8% | <= 50,00 rows/req | Đạt |

Đối chứng nhóm truy vấn cho thấy kiểm tra ghế của đơn 8 ghế giảm từ 8 còn 1 câu SQL. P95 lịch sử 100 đơn giảm từ 6.074,24 xuống 3,98 ms; p95 lịch sử 2.000 đơn giảm từ 53.564,12 xuống 3,95 ms. Thông lượng kịch bản lịch sử và danh sách phòng tăng từ 10,37 lên 80,02 req/s.

## Xây dựng bộ nhớ đệm nhiều tầng

### 1. Vấn đề

#### a. Hệ thống không có bộ nhớ đệm (Cache)

Cache là bộ nhớ trung gian dùng để lưu lại những dữ liệu thường xuyên được truy cập, giúp hệ thống không phải truy vấn lại nguồn dữ liệu ban đầu.

Trong hệ thống cũ, mỗi lần người dùng xem danh sách phim, lịch chiếu hoặc sơ đồ ghế, ứng dụng đều phải truy vấn trực tiếp xuống PostgreSQL.

Mặc dù danh sách phim có thể không thay đổi trong suốt thời gian đó, Database vẫn phải thực hiện lại công việc nhiều lần.

Hậu quả: Tăng CPU PostgreSQL, tăng số lượng kết nối Database được sử dụng và giảm khả năng phục vụ những request khác.

#### b. Hiện tượng Cache Stampede

Việc bổ sung Cache giúp giảm tải Database, nhưng cũng tạo ra hai vấn đề mới.

Cache Stampede – Hiện tượng nhiều request đồng loạt truy vấn Database khi Cache hết hạn.

Mỗi dữ liệu trong Cache thường có một thời gian tồn tại gọi là TTL (Time To Live). Khi hết TTL, dữ liệu sẽ bị loại bỏ hoặc không còn được sử dụng.

Giả sử một danh sách phim được lưu trong Cache. Ngay khi dữ liệu này hết hạn, 100 request cùng đến và đều không tìm thấy dữ liệu trong Cache.

Khi cache vừa hết hạn và 100 request đến cùng lúc, nếu request nào cũng coi là cache miss rồi tự truy vấn PostgreSQL, cơ sở dữ liệu phải xử lý 100 lần đọc lại cùng một dữ liệu. Đây là hiện tượng cache stampede ở thời điểm hết hạn.

Điều này có thể khiến Database đột ngột bị quá tải dù trước đó hệ thống hoạt động ổn định.

c) Sai lệch dữ liệu giữa các API Server.

Khi triển khai nhiều API Server, mỗi server có thể lưu một bản Cache riêng trong RAM.

Sau khi một khách đặt ghế A1 qua server 1, server này có thể thấy A1 đã đặt trong khi cache trên server 2 và 3 vẫn báo ghế trống. Nếu không đồng bộ hoặc vô hiệu hóa cache giữa các node, người dùng nhận thông tin ghế không nhất quán.

Nếu không có cơ chế đồng bộ, người dùng truy cập Server 2 hoặc Server 3 vẫn có thể nhìn thấy ghế A1 đang trống mặc dù ghế đã được đặt.

### 2. Giải pháp

#### a. Xây dựng bộ nhớ đệm hai tầng L1 Caffeine và L2 Redis

Hệ thống sử dụng hai tầng Cache để giảm tối đa số lần truy vấn PostgreSQL.

- L1 Cache – Caffeine: Bộ nhớ đệm nằm trực tiếp trong RAM của từng API Server, tốc độ truy cập rất nhanh vì không cần giao tiếp qua mạng.

- L2 Cache – Redis: Bộ nhớ đệm dùng chung cho toàn bộ API Server, giúp các server chia sẻ dữ liệu với nhau.

Khi có request đọc dữ liệu, hệ thống kiểm tra lần lượt từ L1 đến L2, cuối cùng mới truy vấn PostgreSQL.

Khi dữ liệu được tìm thấy trong Cache, hiện tượng này gọi là Cache Hit. Ngược lại, khi không tìm thấy dữ liệu, gọi là Cache Miss.

Việc kết hợp hai tầng giúp hệ thống tận dụng tốc độ của RAM cục bộ, đồng thời vẫn chia sẻ được dữ liệu giữa nhiều server.

Lý do: Giảm số lần giao tiếp qua mạng và loại bỏ phần lớn các truy vấn đọc lặp lại xuống PostgreSQL.

#### b. Chống Cache Stampede bằng TTL Jitter và Distributed Lock

Hệ thống sử dụng hai cơ chế để tránh tình trạng nhiều request đồng loạt truy vấn Database.

TTL Jitter – Thêm độ lệch ngẫu nhiên vào thời gian hết hạn Cache.

Nếu nhiều dữ liệu được đưa vào Cache cùng lúc và có cùng TTL, chúng có thể hết hạn đồng thời.

TTL Jitter bổ sung một khoảng thời gian ngẫu nhiên vào TTL của từng dữ liệu, giúp phân tán thời điểm hết hạn.

Tuy nhiên, TTL Jitter chỉ giúp tránh nhiều key hết hạn đồng thời. Nếu một key phổ biến hết hạn và có hàng trăm request cùng truy cập, vẫn cần cơ chế khóa.

Distributed Lock – Khóa phân tán bằng Redis SET NX.

SET NX là thao tác chỉ tạo một key trong Redis nếu key đó chưa tồn tại. Hệ thống sử dụng thao tác này để chọn ra một request được quyền nạp lại Cache.

Khi nhiều request cùng gặp cache miss, một request lấy khóa và truy vấn PostgreSQL để nạp cache. Các request còn lại chờ, kiểm tra lại cache sau khi dữ liệu được nạp và sử dụng kết quả đó; chúng không cùng đánh xuống cơ sở dữ liệu.

Như vậy, thay vì để hàng trăm request cùng truy vấn Database, hệ thống hướng đến việc chỉ cho một request nạp lại dữ liệu của cùng một key tại một thời điểm.

Lý do: Hạn chế tải đột biến xuống Database khi Cache hết hạn.

#### c. Đồng bộ Cache giữa nhiều server bằng Redis Pub/Sub

Pub/Sub (Publish/Subscribe) là cơ chế truyền thông điệp theo mô hình phát và đăng ký nhận sự kiện.

Các API Server đăng ký lắng nghe một kênh thông báo chung trên Redis. Khi dữ liệu thay đổi, hệ thống phát thông báo để các server biết và xóa bản Cache cũ.

Khi ghế A1 đổi sang trạng thái đã đặt, Redis L2 phát sự kiện qua Pub/Sub để các server xóa bản cũ trong L1 Cache của mình. Request tiếp theo trên bất kỳ server nào sẽ lấy trạng thái ghế mới.

Cơ chế này được gọi là Cache Invalidation, tức là vô hiệu hóa dữ liệu Cache cũ khi dữ liệu nguồn thay đổi.

Ngoài ra, hệ thống sử dụng Circuit Breaker để xử lý trường hợp Redis gặp sự cố.

Circuit Breaker là cơ chế tạm thời ngừng gọi đến một dịch vụ đang gặp lỗi, tránh việc liên tục gửi request đến dịch vụ đó rồi phải chờ timeout.

Khi Redis hoạt động, API trả dữ liệu từ cache. Nếu Redis gặp sự cố và circuit breaker mở, API chuyển sang PostgreSQL để tiếp tục phục vụ request, dù đường đọc có thể chậm hơn.

Lý do: Giúp các API Server cập nhật dữ liệu nhất quán hơn và duy trì khả năng phục vụ luồng đọc ngay cả khi Redis tạm thời không hoạt động.

### 3. Kết quả

| Mã | Chỉ số đo lường | Baseline | Final | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| R3.1 | Thông lượng đọc duy trì tải chuẩn (K1 Sustained RPS) | 835,77 req/s | 1.119,23 req/s | Tăng 33,9% | >= 2.000,00 req/s | Cải thiện |
| R3.1 | Đỉnh trần đọc ép bậc (K1 Step-Plateau Peak / SLA RPS) | 947,23 req/s | 1.698,10 / 1.698,10 req/s | Tăng 1,79 lần (+79,3%) | >= 2.000,00 req/s | Cải thiện mạnh |
| R4.1 | Số dòng PostgreSQL thực fetch trên mỗi request K1 (DB Rows/req) | 751,96 rows/req | 0,03 rows/req | Giảm 99,996% | <= 20,00 rows/req | Đạt |
| R4.1 | Mức chiếm dụng CPU PostgreSQL dưới tải đọc (K1 DB CPU) | 19,70% | 0,02% | Giảm 99,9% | <= 5,00% | Đạt |
| R4.2 | Số ghế lệch trạng thái giữa Cache và PostgreSQL sau đặt/hủy | 0 ghế | 0 ghế | Giữ nguyên | = 0 ghế | Đạt |

Ở nhóm cache, tỷ lệ hit L1 đạt 99,8% và L2 đạt 99,3%; số dòng PostgreSQL đọc mỗi request giảm từ 753,06 xuống 0,03. CPU PostgreSQL ở tải đọc giảm từ 18,26% xuống 0,02%, trong khi thông lượng đọc ở mức tải khảo sát tăng từ 858,48 lên 1.119,23 req/s. Phép kiểm tra không thấy ghế sai lệch giữa cache và cơ sở dữ liệu.

## Tối ưu hiệu năng và tài nguyên hệ thống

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

#### c. Network Overhead – Chi phí truyền tải dữ liệu

Các API như lấy danh sách phim, lịch chiếu và lịch sử đặt vé có thể trả về lượng dữ liệu JSON lớn.

Trong hệ thống ban đầu, dữ liệu JSON được truyền nguyên bản từ server đến client mà không sử dụng cơ chế nén.

Ví dụ, nếu một API trả về 500 KB dữ liệu và có 100 request mỗi giây, server phải truyền khoảng 50 MB dữ liệu mỗi giây.

Điều này gây lãng phí băng thông mạng, làm tăng thời gian truyền tải dữ liệu và ảnh hưởng đến tốc độ phản hồi của hệ thống, đặc biệt khi số lượng người dùng tăng cao.

#### c. Lặp lại quá trình tạo JSON và nén GZIP

Đối với sơ đồ ghế lớn, ngay cả khi thông tin ghế đã được lưu trong Redis, hệ thống vẫn phải thực hiện nhiều công việc trên CPU để tạo phản hồi.

Mỗi request xem sơ đồ ghế phải thực hiện:

Ở đường xử lý cũ, mỗi request đọc cache từ Redis rồi lại tạo hàng nghìn đối tượng DTO, chuyển sang JSON và nén GZIP trước khi trả về. Cùng một dữ liệu được chuyển đổi và nén lặp lại cho mọi request.

Mặc dù cả 1.000 khách hàng đều nhận được dữ liệu giống nhau, hệ thống vẫn phải tạo DTO, chuyển thành JSON và nén GZIP lại 1.000 lần.

Hậu quả: Lãng phí CPU, tăng cấp phát bộ nhớ trên Heap và làm giảm hiệu quả của Cache.

#### d. Mức tiêu thụ bộ nhớ JVM và Container

Ứng dụng Java được triển khai trong Docker Container nhưng chưa có cấu hình quản lý tài nguyên phù hợp.

Để hiểu vấn đề này, cần phân biệt hai loại bộ nhớ chính của JVM:

- Heap Memory: Bộ nhớ dùng để lưu các đối tượng Java, được quản lý bởi Garbage Collector.

- Native/Non-heap Memory: Bộ nhớ dành cho Thread Stack, Metaspace, Direct Buffer, thư viện native và các thành phần khác của JVM.

RSS (Resident Set Size) là lượng bộ nhớ vật lý mà tiến trình đang sử dụng, bao gồm các vùng bộ nhớ resident của Heap và Native Memory.

Trong quá trình kiểm thử tải cao, RSS của API đạt 1.100,9 MiB ở Baseline và từng tăng lên 1.665,8 MiB ở vòng thực nghiệm B4.

Điều này làm tăng nguy cơ OOM (Out of Memory), đặc biệt khi Container bị giới hạn ở mức 1 GB RAM.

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

#### c. Nén dữ liệu bằng GZIP

GZIP là thuật toán nén dữ liệu không mất mát.

Thay vì gửi toàn bộ response JSON nguyên bản, server nén dữ liệu trước khi truyền qua mạng. Client sau đó giải nén để khôi phục nội dung ban đầu.

Hệ thống bật GZIP cho các response phù hợp có kích thước từ 512 bytes trở lên.

Lý do: Giảm dung lượng dữ liệu truyền tải, đặc biệt với các API trả về danh sách phim, lịch chiếu hoặc lịch sử đặt vé.

Tuy nhiên, GZIP cũng tiêu tốn CPU để thực hiện nén. Vì vậy, đây là sự đánh đổi giữa chi phí tính toán và chi phí truyền tải mạng.

#### d. Pre-Gzip – Lưu sẵn dữ liệu JSON đã nén theo Version

Thay vì tạo lại JSON và nén GZIP cho mỗi request, hệ thống lưu trực tiếp bản dữ liệu đã được nén vào Cache.

Mỗi trạng thái sơ đồ ghế được gắn với một Version (số phiên bản dữ liệu).

Trước tối ưu, từng request đều chuyển DTO thành JSON và nén GZIP. Sau tối ưu, request đầu tạo bản GZIP theo version và lưu cache; các request sau dùng lại đúng byte đã nén cho đến khi dữ liệu đổi version.

Khi trạng thái ghế không thay đổi, Version cũng không thay đổi. Các request tiếp theo có thể sử dụng lại bản GZIP đã được tạo trước đó.

Khi có người đặt hoặc hủy ghế, Version tăng lên. Hệ thống tạo lại bản GZIP tương ứng với trạng thái mới.

Lý do: Tránh thực hiện lặp lại các thao tác tạo đối tượng, chuyển đổi JSON và nén dữ liệu cho hàng nghìn người dùng cùng xem một suất chiếu.

#### e. Giới hạn tài nguyên Docker và JVM Heap

Cấu hình giới hạn tài nguyên cho API Container:Sử dụng UseContainerSupport để JVM nhận biết giới hạn tài nguyên của Container thông qua cgroups.

Môi trường container giới hạn ứng dụng ở 1.024 MiB RAM và 2 vCPU; `MaxRAMPercentage=75` dành tối đa khoảng ba phần tư phần bộ nhớ khả dụng cho heap. Phần còn lại cần cho native memory, thread stack và các thành phần ngoài heap.

Nếu JVM nhìn thấy 8 GB RAM của máy chủ nhưng không nhận diện giới hạn 1 GB của container, nó có thể tính heap theo mức 8 GB và vượt quota container. Khi bật container support, JVM dựa vào giới hạn 1 GB để đặt ngân sách bộ nhớ phù hợp.

MaxRAMPercentage = 75% giúp JVM xác định kích thước Heap tối đa dựa trên giới hạn RAM của Container, thay vì toàn bộ RAM của máy chủ.

Ví dụ, với Container 1.024 MiB, Heap tối đa theo tỷ lệ này khoảng 768 MiB, phần còn lại dành cho các thành phần ngoài Heap.

Đây là ngân sách dự kiến chứ không phải bảo đảm JVM sẽ luôn nằm dưới giới hạn RAM.

#### f. Tối ưu Garbage Collector

Garbage Collector (GC) là cơ chế tự động thu hồi bộ nhớ của các đối tượng Java không còn được sử dụng. Hệ thống sử dụng G1GC (Garbage First Garbage Collector) - 1 thuật toán của GC nhằm cân bằng hiệu suất xử lý và thời gian tạm dừng ứng dụng để dọn bộ nhớ.

G1GC chia heap thành nhiều region có tỷ lệ dữ liệu còn dùng và dữ liệu có thể thu hồi khác nhau. Nó ưu tiên xử lý các region nhiều rác trước, thay vì quét tất cả region như nhau, để kiểm soát thời gian dừng ứng dụng.

GC dọn rác không đồng nghĩa với JVM trả RAM về hệ điều hành.Bởi vì JVM dự đoán rằng có thể sắp tới sẽ có nhiều request mới. Giữ sẵn bộ nhớ giúp JVM không phải xin lại bộ nhớ từ hệ điều hành → Periodic GC: Định kì thu gọn mỗi 15 giây nếu đủ điều kiện

Lý do: Sau khi lượng request giảm, JVM không nên tiếp tục giữ quá nhiều bộ nhớ không còn cần thiết.

#### g. Kiểm soát Native Memory

Trong môi trường Linux, thư viện glibc có thể tạo nhiều vùng cấp phát bộ nhớ gọi là Memory Arena khi ứng dụng có nhiều thread. Memory Arena có thể hiểu đơn giản là một kho quản lý bộ nhớ để các thread lấy bộ nhớ khi cần.

Khi nhiều thread cùng xin cấp phát qua một memory arena của glibc, chúng có thể tranh chấp khóa và phải chờ. Dùng nhiều arena cho phép các thread cấp phát đồng thời hơn, đồng thời cần giới hạn số arena để tránh tăng bộ nhớ ngoài heap quá mức.

Điều này có thể khiến RSS tăng cao dù Java Heap chưa đầy.

Hệ thống áp dụng các cấu hình:Lý do: Kiểm soát tổng thể mức sử dụng bộ nhớ của JVM, thay vì chỉ tập trung vào Heap.

Các giới hạn native memory gồm `MALLOC_ARENA_MAX=2`, `MaxMetaspaceSize=160m` và `MaxDirectMemorySize=128m`; Periodic G1GC hỗ trợ thu hồi heap dư, còn `ExitOnOutOfMemoryError` giúp tiến trình thoát rõ ràng khi hết bộ nhớ.

### 3. Kết quả

| Mã | Chỉ số đo lường | Baseline | Final | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| S4.1 | Độ trễ đọc giờ cao điểm K6 (Read p95) | 17.692,83 ms | 1.279,51 ms | Giảm 92,8% | <= 30,00 ms | Cải thiện mạnh |
| S4.2 | Hiệu suất phần cứng tầng đọc trên 4-vCPU (K1 req/CPU-s) | 472,51 req/CPU-s | 1.308,13 req/CPU-s | Tăng 2,77 lần | >= 600,00 req/CPU-s | Đạt |

Cấu hình bộ nhớ ngoài heap giới hạn số arena của glibc bằng `MALLOC_ARENA_MAX=2`, Metaspace ở 160 MiB và Direct Memory ở 128 MiB. Periodic G1GC thu hồi heap dư; `ExitOnOutOfMemoryError` cho phép hệ thống quản lý khởi động lại tiến trình khi xảy ra OOM.

## Mở rộng hệ thống

### 1. Vấn đề

#### a. Kiến trúc một API Server giới hạn khả năng mở rộng

Hệ thống ban đầu chỉ triển khai một API Server kết nối với PostgreSQL.

Với một API server duy nhất, toàn bộ người dùng phải đi qua cùng một nút trước khi đến PostgreSQL. CPU và RAM của nút này giới hạn khả năng phục vụ và khi nút ngừng hoạt động, đường API cũng gián đoạn.

Kiến trúc này tồn tại hai hạn chế chính:

- Giới hạn khả năng xử lý: Khi số lượng người dùng tăng cao, toàn bộ request phải cạnh tranh tài nguyên CPU và RAM của một API Server duy nhất.

- Single Point of Failure (SPOF): Nếu API Server gặp sự cố, toàn bộ hệ thống không thể tiếp nhận và xử lý request của người dùng.

Tuy nhiên, nếu chỉ đơn thuần nhân bản API Server thành nhiều server khác nhau mà mỗi server vẫn quản lý trạng thái riêng biệt, hệ thống có thể gặp vấn đề không nhất quán dữ liệu.

Ví dụ, khách hàng giữ ghế A1 thông qua Server 1, nhưng request tiếp theo lại được chuyển đến Server 2. Nếu trạng thái giữ ghế chỉ được lưu tại Server 1 thì Server 2 sẽ không biết khách hàng đã giữ ghế trước đó.

### 2. Giải pháp

#### a. Xây dựng kiến trúc Stateless

Stateless là kiến trúc trong đó mỗi API Server có thể xử lý request độc lập mà không phụ thuộc vào trạng thái phiên được lưu riêng tại một server cụ thể.

Thay vì lưu những trạng thái quan trọng như thông tin giữ ghế, token bị thu hồi, giới hạn tần suất và hàng đợi xử lý tại từng API Server, hệ thống chuyển các trạng thái dùng chung sang Redis và PostgreSQL.

Nhờ đó, hệ thống có thể triển khai đồng thời ba API Server có chức năng tương đương nhau.

Ở cụm nhiều API server, các node không giữ trạng thái phiên riêng. Chúng dùng Redis chung cho cache, giữ ghế, rate limiting và thu hồi token, còn PostgreSQL lưu dữ liệu nghiệp vụ chính thức; vì vậy request có thể được chuyển sang node khác.

#### Đồng bộ Cache giữa nhiều server bằng Redis Pub/Sub

#### b. Cân bằng tải bằng Nginx Load Balancer

Khi có nhiều API Server, hệ thống cần một thành phần đứng phía trước để tiếp nhận và phân phối request đến từng server. Thành phần này được gọi là Load Balancer (bộ cân bằng tải).

Hệ thống sử dụng Nginx làm Reverse Proxy và Load Balancer, áp dụng thuật toán least_conn.

Least Connections là thuật toán ưu tiên chuyển request mới đến API Server đang có ít kết nối hoạt động nhất, giúp hạn chế tình trạng một server quá tải trong khi những server khác vẫn còn khả năng xử lý.

Nginx nhận request mới và phân phối tới các API node theo số kết nối đang mở. Trong ví dụ ba node có lần lượt 12, 3 và 8 kết nối, `least_conn` sẽ ưu tiên node đang có 3 kết nối.

#### c. Duy trì hoạt động khi server gặp sự cố (Failover)

Failover là cơ chế chuyển hướng xử lý sang những server còn hoạt động khi một server gặp sự cố.

Khi Nginx phát hiện một API Server không thể phục vụ request, hệ thống có thể tạm thời loại server đó khỏi quá trình phân phối tải và chuyển các request phù hợp sang những server còn hoạt động.

Nếu API 2 ngừng hoạt động, Nginx không tiếp tục gửi request tới nút đó; API 1 và API 3 vẫn nhận và xử lý request. Khả năng phục vụ của cụm được duy trì trong lúc một nút gặp lỗi.

#### Đồng bộ Cache giữa nhiều server bằng Redis Pub/Sub

### 3. Kết quả

| Mã | Chỉ số đo lường | Baseline | Final | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| R7.1 | Tổng thông lượng phục vụ giờ cao điểm (K6 RPS) | 27,93 req/s | 238,93 req/s | Tăng 8,55 lần (+755,4%) | >= 350,00 req/s | Cải thiện mạnh |
| R7.1 | Hiệu suất xử lý trên mỗi nhân CPU giờ cao điểm (K6 req/CPU-s) | 10,14 req/CPU-s | 261,19 req/CPU-s | Tăng 25,76 lần | >= 150,00 req/CPU-s | Đạt |

Trong kịch bản mở rộng, số API server có thể triển khai tăng từ một lên ba và Nginx phân phối tải bằng `least_conn`. Với cụm hai API server ở phép đo riêng, thông lượng đạt 2.589,13 req/s, p95 đạt 35,73 ms; tỷ lệ lỗi tải là 0% và không ghi nhận HikariCP timeout.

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

Kết quả phép thử K5 cho thấy tỷ lệ chặn request tấn công đạt 99,4%, CPU API giảm từ 60,63% xuống 6,25%, p95 của khách hợp lệ giảm từ 10.181,83 xuống 10,88 ms và thông lượng phục vụ khách hợp lệ tăng từ 19,10 lên 40 req/s.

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

Kiểm tra xác thực cho thấy token đã logout bị chặn 100% và đăng ký bằng mật khẩu dài trên 16 ký tự thành công 100%. Giới hạn mật khẩu tăng từ 16 lên 128 ký tự Unicode; cấu hình JWT secret ngắn hơn 32 byte bị từ chối khi khởi động.


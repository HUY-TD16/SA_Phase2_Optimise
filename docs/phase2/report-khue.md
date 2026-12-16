# Báo cáo Phase 2 — Khuê: Read & Cache

## Tối ưu truy vấn cơ sở dữ liệu và luồng đọc

### 1. Vấn đề

Trong hệ thống đặt vé xem phim, phần lớn lưu lượng truy cập đến từ các thao tác đọc dữ liệu như xem danh sách phim, tìm suất chiếu, xem sơ đồ ghế và danh sách phòng chiếu.

Tuy nhiên, hệ thống ban đầu tồn tại ba vấn đề chính:

#### a. Truy xuất dữ liệu dư thừa và lọc dữ liệu trên RAM

Khi người dùng tìm kiếm các suất chiếu đang mở bán của một bộ phim, hệ thống ban đầu truy vấn toàn bộ danh sách suất chiếu từ PostgreSQL, sau đó mới sử dụng Java Stream để lọc những suất có trạng thái SCHEDULED.

Giả sử một bộ phim có 100 suất chiếu, trong đó chỉ có 20 suất đang mở bán, còn 80 suất đã kết thúc hoặc bị hủy.

Trong ví dụ có 100 suất chiếu nhưng chỉ 20 suất đang mở bán, cách cũ truyền cả 100 suất từ PostgreSQL lên ứng dụng rồi dùng Java Stream lọc còn 20. Như vậy 80 suất không cần thiết vẫn tiêu tốn băng thông và bộ nhớ.

Như vậy, hệ thống phải đọc, truyền tải và cấp phát bộ nhớ cho cả 80 suất chiếu không cần thiết.

Tương tự, khi người dùng mở sơ đồ ghế, hệ thống còn tạo ra nhiều lớp đối tượng trung gian trên Java Heap. Với hàng nghìn ghế và nhiều request đồng thời, việc cấp phát và thu hồi liên tục các đối tượng này làm tăng áp lực lên Garbage Collector.

Hậu quả: Lãng phí tài nguyên Database, băng thông mạng, bộ nhớ JVM và tăng độ trễ phản hồi.

#### b. Truy vấn N+1 và tải toàn bộ dữ liệu phòng chiếu

N+1 Query là hiện tượng hệ thống thực hiện một truy vấn để lấy danh sách N đối tượng, sau đó thực hiện thêm N truy vấn để lấy dữ liệu liên quan của từng đối tượng.

Trong API quản trị danh sách phòng chiếu, hệ thống ban đầu tải toàn bộ danh sách phòng, sau đó lặp qua từng phòng để truy vấn danh sách ghế.

Khi lấy danh sách 30 phòng, cách cũ truy vấn danh sách phòng một lần rồi truy vấn ghế cho từng phòng. Một request vì thế tạo 31 truy vấn SQL, dù màn hình danh sách không cần tải toàn bộ ghế.

Trong khi đó, màn hình danh sách phòng chiếu chỉ cần hiển thị thông tin tổng quan như tên phòng, trạng thái và tổng số ghế, không cần thông tin chi tiết của từng ghế.

Đặc biệt, trong kịch bản kiểm thử có phòng chiếu chứa tới 24.000 ghế, việc tải toàn bộ danh sách ghế khiến kích thước phản hồi tăng rất lớn.

Hậu quả: Số lần truy vấn Database tăng, dữ liệu trả về quá lớn và độ trễ p95 của API danh sách phòng lên tới 4.251,30 ms.

#### c. Thiếu chỉ mục chuyên biệt trong Database

Database Index là cấu trúc dữ liệu hỗ trợ tìm kiếm bản ghi nhanh hơn, tương tự mục lục của một cuốn sách.

Hệ thống ban đầu thiếu các chỉ mục phù hợp với điều kiện lọc và sắp xếp của những truy vấn thường xuyên được sử dụng.

Ví dụ, khi tìm danh sách phim đang hoạt động, PostgreSQL có thể phải quét cả những phim đã bị xóa mềm.

Khi số lượng dữ liệu tăng lên, việc quét và sắp xếp nhiều bản ghi không cần thiết làm tăng chi phí xử lý của PostgreSQL.

### 2. Giải pháp

#### a. Đẩy điều kiện lọc xuống SQL và loại bỏ dữ liệu dư thừa

Thay vì tải toàn bộ suất chiếu lên RAM rồi mới lọc bằng Java Stream, hệ thống đưa điều kiện lọc trực tiếp xuống PostgreSQL thông qua mệnh đề WHERE.

Sau tối ưu, điều kiện `status = SCHEDULED` được áp dụng trong SQL. PostgreSQL chỉ trả về 20 suất hợp lệ trong ví dụ 100 suất, thay vì để Java nạp 100 suất rồi loại 80 suất.

Đồng thời, hệ thống sử dụng cấu trúc dữ liệu gọn nhẹ SeatAvailabilitySummary để giảm số lượng đối tượng trung gian được tạo ra trong quá trình xử lý sơ đồ ghế.

Lý do: Loại bỏ dữ liệu dư thừa ngay từ nguồn, giảm lượng dữ liệu truyền qua mạng và áp lực cấp phát bộ nhớ trên Java Heap.

#### b. Batch Query, Summary DTO và Pagination

Batch Query là kỹ thuật gom nhiều truy vấn riêng lẻ thành một truy vấn tập hợp.

Thay vì truy vấn danh sách ghế của từng phòng chiếu, hệ thống sử dụng mệnh đề IN để truy vấn theo danh sách mã phòng. Khi chỉ cần tổng số ghế, hệ thống sử dụng COUNT kết hợp GROUP BY để PostgreSQL tính trực tiếp số ghế của từng phòng.

Với 30 phòng chiếu, cách cũ gọi một truy vấn ghế cho từng phòng. Truy vấn `COUNT` kết hợp `GROUP BY` trả số ghế của cả 30 phòng trong một lượt, giảm từ 30 truy vấn xuống 1.

Ngoài ra, hệ thống tách riêng hai loại dữ liệu:

Màn hình danh sách phòng sử dụng `Summary DTO` gồm mã phòng, tên, trạng thái và tổng số ghế; danh sách ghế chỉ được tải trong `Detail DTO` khi người dùng mở chi tiết phòng. Điều này tránh đưa dữ liệu ghế vào mọi dòng của danh sách.

Kết hợp với Pagination, hệ thống chỉ tải một số lượng phòng nhất định trên mỗi trang, thay vì tải toàn bộ danh sách phòng cùng lúc.

Lý do: Giảm số lần truy vấn, loại bỏ N+1 và giữ kích thước phản hồi nhỏ ngay cả khi số lượng phòng và ghế tăng cao.

#### c. Sử dụng Partial Index để tối ưu tìm kiếm

Partial Index là kỹ thuật chỉ xây dựng chỉ mục cho những bản ghi thỏa mãn một điều kiện nhất định, thay vì lập chỉ mục cho toàn bộ bảng.

Ví dụ, Database chứa 30.000 bộ phim, trong đó giả sử chỉ có 10.000 phim đang hoạt động.

Trong ví dụ bảng phim có 30.000 bản ghi nhưng chỉ 10.000 bản ghi thuộc trạng thái cần tra cứu, partial index chỉ lập chỉ mục cho nhóm 10.000 đó. Kích thước chỉ mục giảm trong khi dữ liệu phim còn lại vẫn được giữ nguyên.

### 3. Kết quả đạt được

| Mã | Chỉ số đo lường | Baseline | Final | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| R1.1 | Độ trễ đọc luồng chính K1 (Read p95) | 144,96 ms | 64,48 ms | Giảm 55,5% | <= 15,00 ms | Cải thiện mạnh |
| R1.1 | Độ trễ luồng đọc trong tải hỗn hợp K6 (Read p95) | 17.692,83 ms | 1.279,51 ms | Giảm 92,8% | <= 25,00 ms | Cải thiện mạnh |
| R2.1 | Độ trễ lấy 30 phòng chiếu Admin (K4 Admin p95) | 2.514,07 ms | 1,84 ms | Giảm 99,9% (nhanh hơn 1.366 lần) | <= 20,00 ms | Đạt |
| R2.1 | Thông lượng kịch bản Lịch sử và Phòng chiếu (K4 RPS) | 11,00 req/s | 80,02 req/s | Tăng 7,27 lần (+627,4%) | >= 80,00 req/s | Đạt |
| R2.2 | Số dòng PostgreSQL đọc trên mỗi request K4 (DB Rows/req) | 14.987,21 rows/req | 28,17 rows/req | Giảm 99,8% | <= 50,00 rows/req | Đạt |

Sau tối ưu, p95 lấy danh sách 30 phòng của Admin giảm từ 4.251,30 xuống 1,84 ms; JSON trả về giảm từ 888.648 xuống 5.902 byte. Số hàng cơ sở dữ liệu trả về cho một request K1 giảm từ 1.388,89 xuống 0,22; thông lượng K4 tăng từ 10,37 lên 80,02 req/s và truy vấn thử bằng `EXPLAIN ANALYZE` giảm từ 24,844 xuống 0,108 ms.

## Xây dựng bộ nhớ đệm nhiều tầng và tối ưu xử lý dữ liệu

### 1. Vấn đề

#### a. Hệ thống không có bộ nhớ đệm (Cache)

Cache là bộ nhớ trung gian dùng để lưu lại những dữ liệu thường xuyên được truy cập, giúp hệ thống không phải truy vấn lại nguồn dữ liệu ban đầu.

Trong hệ thống cũ, mỗi lần người dùng xem danh sách phim, lịch chiếu hoặc sơ đồ ghế, ứng dụng đều phải truy vấn trực tiếp xuống PostgreSQL.

Mặc dù danh sách phim có thể không thay đổi trong suốt thời gian đó, Database vẫn phải thực hiện lại công việc nhiều lần.

Hậu quả: Tăng CPU PostgreSQL, tăng số lượng kết nối Database được sử dụng và giảm khả năng phục vụ những request khác.

#### b. Hiện tượng Cache Stampede và sai lệch dữ liệu giữa các server

Việc bổ sung Cache giúp giảm tải Database, nhưng cũng tạo ra hai vấn đề mới.

Cache Stampede – Hiện tượng nhiều request đồng loạt truy vấn Database khi Cache hết hạn.

Mỗi dữ liệu trong Cache thường có một thời gian tồn tại gọi là TTL (Time To Live). Khi hết TTL, dữ liệu sẽ bị loại bỏ hoặc không còn được sử dụng.

Giả sử một danh sách phim được lưu trong Cache. Ngay khi dữ liệu này hết hạn, 100 request cùng đến và đều không tìm thấy dữ liệu trong Cache.

Khi cache vừa hết hạn và 100 request đến cùng lúc, nếu request nào cũng coi là cache miss rồi tự truy vấn PostgreSQL, cơ sở dữ liệu phải xử lý 100 lần đọc lại cùng một dữ liệu. Đây là hiện tượng cache stampede ở thời điểm hết hạn.

Điều này có thể khiến Database đột ngột bị quá tải dù trước đó hệ thống hoạt động ổn định.

Sai lệch dữ liệu giữa các API Server.

Khi triển khai nhiều API Server, mỗi server có thể lưu một bản Cache riêng trong RAM.

Sau khi một khách đặt ghế A1 qua server 1, server này có thể thấy A1 đã đặt trong khi cache trên server 2 và 3 vẫn báo ghế trống. Nếu không đồng bộ hoặc vô hiệu hóa cache giữa các node, người dùng nhận thông tin ghế không nhất quán.

Nếu không có cơ chế đồng bộ, người dùng truy cập Server 2 hoặc Server 3 vẫn có thể nhìn thấy ghế A1 đang trống mặc dù ghế đã được đặt.

#### c. Lặp lại quá trình tạo JSON và nén GZIP

Đối với sơ đồ ghế lớn, ngay cả khi thông tin ghế đã được lưu trong Redis, hệ thống vẫn phải thực hiện nhiều công việc trên CPU để tạo phản hồi.

Mỗi request xem sơ đồ ghế phải thực hiện:

Ở đường xử lý cũ, mỗi request đọc cache từ Redis rồi lại tạo hàng nghìn đối tượng DTO, chuyển sang JSON và nén GZIP trước khi trả về. Cùng một dữ liệu được chuyển đổi và nén lặp lại cho mọi request.

Mặc dù cả 1.000 khách hàng đều nhận được dữ liệu giống nhau, hệ thống vẫn phải tạo DTO, chuyển thành JSON và nén GZIP lại 1.000 lần.

Hậu quả: Lãng phí CPU, tăng cấp phát bộ nhớ trên Heap và làm giảm hiệu quả của Cache.

#### d. Hiện tượng Virtual Thread Pinning trên Java 21

Virtual Thread là luồng nhẹ do JVM quản lý, cho phép nhiều luồng Java sử dụng chung một nhóm Carrier Thread (luồng nền được ánh xạ xuống OS Thread).

Thông thường, khi một Virtual Thread phải chờ I/O từ Redis hoặc Database, JVM có thể tạm thời tách Virtual Thread đó khỏi Carrier Thread để Carrier Thread phục vụ request khác.

Tuy nhiên, trên Java 21, nếu thao tác I/O được thực hiện bên trong khối synchronized, Virtual Thread có thể bị ghim vào Carrier Thread trong suốt thời gian chờ. Hiện tượng này được gọi là Virtual Thread Pinning.

Khi virtual thread chờ Redis mà được tháo khỏi carrier thread, carrier có thể tiếp tục chạy công việc khác. Nếu virtual thread bị pin vào carrier trong đoạn chờ, một carrier thread bị chiếm suốt thời gian chờ và các tác vụ khác phải đợi.

Nếu nhiều Carrier Thread cùng bị ghim, hệ thống mất đi phần lớn lợi ích của Virtual Thread, khiến các request khác phải xếp hàng chờ xử lý.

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

#### d. Pre-Gzip – Lưu sẵn dữ liệu JSON đã nén theo Version

Thay vì tạo lại JSON và nén GZIP cho mỗi request, hệ thống lưu trực tiếp bản dữ liệu đã được nén vào Cache.

Mỗi trạng thái sơ đồ ghế được gắn với một Version (số phiên bản dữ liệu).

Trước tối ưu, từng request đều chuyển DTO thành JSON và nén GZIP. Sau tối ưu, request đầu tạo bản GZIP theo version và lưu cache; các request sau dùng lại đúng byte đã nén cho đến khi dữ liệu đổi version.

Khi trạng thái ghế không thay đổi, Version cũng không thay đổi. Các request tiếp theo có thể sử dụng lại bản GZIP đã được tạo trước đó.

Khi có người đặt hoặc hủy ghế, Version tăng lên. Hệ thống tạo lại bản GZIP tương ứng với trạng thái mới.

Lý do: Tránh thực hiện lặp lại các thao tác tạo đối tượng, chuyển đổi JSON và nén dữ liệu cho hàng nghìn người dùng cùng xem một suất chiếu.

### 3. Kết quả đạt được

| Mã | Chỉ số đo lường | Baseline | Final | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| R3.1 | Thông lượng đọc duy trì tải chuẩn (K1 Sustained RPS) | 835,77 req/s | 1.119,23 req/s | Tăng 33,9% | >= 2.000,00 req/s | Cải thiện |
| R3.1 | Đỉnh trần đọc ép bậc (K1 Step-Plateau Peak / SLA RPS) | 947,23 req/s | 1.698,10 / 1.698,10 req/s | Tăng 1,79 lần (+79,3%) | >= 2.000,00 req/s | Cải thiện mạnh |
| R4.1 | Số dòng PostgreSQL thực fetch trên mỗi request K1 (DB Rows/req) | 751,96 rows/req | 0,03 rows/req | Giảm 99,996% | <= 20,00 rows/req | Đạt |
| R4.1 | Mức chiếm dụng CPU PostgreSQL dưới tải đọc (K1 DB CPU) | 19,70% | 0,02% | Giảm 99,9% | <= 5,00% | Đạt |
| R4.2 | Số ghế lệch trạng thái giữa Cache và PostgreSQL sau đặt/hủy | 0 ghế | 0 ghế | Giữ nguyên | = 0 ghế | Đạt |
| R5.1 | Độ trễ xử lý tranh chấp 1 ghế nóng (K3 Booking p95) | 190,17 ms | 47,43 ms | Giảm 75,1% | <= 20,00 ms | Cải thiện mạnh |
| R5.1 | Số dòng PostgreSQL đọc mỗi lượt va chạm tranh ghế (K3 DB Rows/req) | 289,27 rows/req | 1,05 rows/req | Giảm 99,6% | <= 10,00 rows/req | Đạt |
| R6.1 | Mức chiếm dụng CPU PostgreSQL giờ cao điểm (K6 DB CPU) | 23,63% | 3,93% | Giảm 83,4% | <= 10,00% | Đạt |

Kết quả đo cho thấy cache hit L1 đạt 99,81% và L2 đạt 99,32%, so với 0% ở baseline. Số dòng cơ sở dữ liệu đọc mỗi request K1 giảm từ 753,06 xuống 0,03; CPU PostgreSQL giảm từ 18,26% xuống 0,02%. Ở mức tải đọc cao, thông lượng còn giữ SLA tăng từ 903,7 lên 1.698,1 req/s.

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

### 3. Kết quả đạt được

| Mã | Chỉ số đo lường | Baseline | Final | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| R7.1 | Tổng thông lượng phục vụ giờ cao điểm (K6 RPS) | 27,93 req/s | 238,93 req/s | Tăng 8,55 lần (+755,4%) | >= 350,00 req/s | Cải thiện mạnh |
| R7.1 | Hiệu suất xử lý trên mỗi nhân CPU giờ cao điểm (K6 req/CPU-s) | 10,14 req/CPU-s | 261,19 req/CPU-s | Tăng 25,76 lần | >= 150,00 req/CPU-s | Đạt |
| T2.1 | Hiệu suất phần cứng tầng đọc (K1 req/CPU-s) | 472,51 req/CPU-s | 1.308,13 req/CPU-s | Tăng 2,77 lần | >= 600,00 req/CPU-s | Đạt |


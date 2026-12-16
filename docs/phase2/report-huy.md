# Báo cáo Phase 2 — Huy: Booking & Lock

## Tối ưu xử lý đặt vé đồng thời

### 1. Vấn đề

#### a. Lock Bottleneck – Nút thắt khóa đồng thời

Trong hệ thống đặt vé, cần đảm bảo Admin không thể hủy suất chiếu trong khi khách hàng đang thực hiện giao dịch đặt vé cho suất chiếu đó.

Để giải quyết vấn đề này, hệ thống ban đầu sử dụng Exclusive Lock (khóa độc quyền) trên dòng dữ liệu của suất chiếu.

Khóa độc quyền chỉ cho phép một giao dịch giữ khóa tại một thời điểm. Các giao dịch khác muốn lấy khóa xung đột trên cùng dữ liệu đều phải chờ.

Tuy nhiên, cơ chế này không chỉ ngăn Admin hủy suất chiếu mà còn vô tình ngăn các khách hàng khác thực hiện đặt vé.

Trong hệ thống ban đầu, khách đặt ghế A1 giữ khóa độc quyền trên toàn bộ suất chiếu. Khách đặt B5, C8 và thao tác hủy suất chiếu đều phải chờ, dù các ghế không trùng nhau.

Ví dụ, ba khách hàng cùng đặt các ghế A1, B5 và C8 trong một suất chiếu. Mặc dù các ghế hoàn toàn khác nhau, hệ thống vẫn phải xử lý lần lượt từng giao dịch.

Điều này khiến quá trình đặt vé bị tuần tự hóa, làm tăng độ trễ và giảm khả năng phục vụ đồng thời của hệ thống.

#### b. Transaction Overhead – Giao dịch Database kéo dài

Transaction là tập hợp các thao tác được thực hiện như một đơn vị thống nhất. Nếu một thao tác thất bại, toàn bộ các thay đổi trong giao dịch có thể được hoàn tác để đảm bảo tính nhất quán của dữ liệu.

Tuy nhiên, hệ thống ban đầu đưa toàn bộ quá trình xử lý đặt vé vào Transaction, bao gồm cả những thao tác không cần thực hiện trong giao dịch như kiểm tra định dạng đầu vào, kiểm tra trùng ID và chuẩn hóa dữ liệu.

Điều này khiến kết nối Database bị giữ lâu hơn mức cần thiết, làm giảm khả năng tái sử dụng kết nối và tăng nguy cơ cạn kiệt Connection Pool khi tải cao.

### 2. Giải pháp

#### a. Shared Lock – Sử dụng khóa chia sẻ

Shared Lock (khóa chia sẻ) là cơ chế cho phép nhiều giao dịch cùng giữ khóa trên một đối tượng mà không chặn lẫn nhau, nhưng vẫn ngăn các giao dịch yêu cầu khóa độc quyền trên đối tượng đó.

Hệ thống thay đổi cơ chế khóa trên suất chiếu như sau:

- Khách hàng đặt vé: sử dụng Shared Lock (FOR SHARE).

- Admin hủy suất chiếu: tiếp tục sử dụng Exclusive Lock (FOR UPDATE).

Sau khi chuyển sang khóa chia sẻ cho thao tác đặt vé, ba khách đặt A1, B5 và C8 có thể cùng xử lý; thao tác hủy suất chiếu vẫn phải chờ khóa độc quyền. Nhờ đó, các đơn đặt những ghế khác nhau không còn xếp hàng sau một đơn duy nhất.

Nhờ đó, nhiều khách hàng có thể đồng thời đặt các ghế khác nhau trong cùng một suất chiếu, trong khi Admin vẫn phải chờ các giao dịch đặt vé hoàn thành trước khi thực hiện hủy suất chiếu.

Lý do: Loại bỏ nút thắt khóa độc quyền trên toàn suất chiếu mà vẫn đảm bảo tính nhất quán giữa thao tác đặt vé và hủy suất chiếu. Việc chống đặt trùng ghế tiếp tục được kiểm soát riêng tại Database.

#### b. Lean Transaction Boundary – Thu hẹp phạm vi giao dịch

Lean Transaction Boundary là phương pháp chỉ đưa những thao tác thực sự cần đảm bảo tính nhất quán và tính nguyên tử vào bên trong Transaction.

Hệ thống đưa các thao tác kiểm tra đầu vào, chuẩn hóa dữ liệu, tính mã băm và sắp xếp danh sách ghế ra ngoài Transaction.

Trước tối ưu, giao dịch bắt đầu ngay từ bước kiểm tra đầu vào, chuẩn hóa dữ liệu và sắp xếp ghế, rồi mới khóa suất chiếu, kiểm tra ghế trống và ghi đơn. Sau tối ưu, ba bước chuẩn bị được thực hiện trước; giao dịch chỉ bao quanh phần khóa, kiểm tra và ghi dữ liệu nên thời gian giữ khóa ngắn hơn.

Lý do: Rút ngắn thời gian giữ khóa và kết nối Database trong giao dịch chính, giúp Connection Pool phục vụ được nhiều request hơn.

#### c. Lock Ordering – Ngăn chặn Deadlock

Khi nhiều khách hàng được phép đặt vé đồng thời, Deadlock có thể xảy ra nếu các giao dịch cùng giữ tài nguyên mà giao dịch khác đang cần.

Ví dụ, khách hàng 1 đặt ghế theo thứ tự A2 → A1, trong khi khách hàng 2 đặt theo thứ tự A1 → A2. Nếu mỗi giao dịch giữ được khóa đầu tiên rồi chờ khóa còn lại, cả hai sẽ rơi vào trạng thái chờ lẫn nhau.

Hệ thống áp dụng Lock Ordering bằng cách sắp xếp ID ghế theo thứ tự tăng dần trước khi thực hiện giao dịch.

Lý do: Ngăn hiện tượng chờ vòng tròn (Circular Wait) do các giao dịch lấy khóa ghế theo thứ tự ngược nhau.

### 3. Kết quả

| Mã | Chỉ số đo lường | Baseline | Final | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| B1.1 | Đơn đặt vé song song thành công (K2 50 POST/s) | 3,88 đơn/s | 50,02 đơn/s | Tăng 12,89 lần (+1.189,2%) | >= 45,00 đơn/s | Đạt |
| B1.1 | Độ trễ đặt vé song song Booking p95 (K2) | 52.687,00 ms | 18,87 ms | Giảm 99,96% (nhanh hơn 2.792 lần) | <= 50,00 ms | Đạt |
| B1.1 | Đỉnh vật lý đơn đặt vé song song (K2 Peak 201/s) | 8,42 đơn/s | 140,90 đơn/s | Tăng 16,73 lần (+1.573,4%) | >= 150,00 đơn/s | Cải thiện mạnh |
| B1.1 | Đỉnh giữ chuẩn SLA đơn đặt vé (K2 Max SLA 201/s) | 0,00 đơn/s | 89,10 đơn/s | Tăng 89,10 đơn/s | >= 100,00 đơn/s | Cải thiện mạnh |
| B1.2 | Mức chiếm dụng CPU PostgreSQL khi đặt vé (K2) | 9,53% | 5,73% | Giảm 39,9% | <= 15,00% | Đạt |
| B1.2 | Mức chiếm dụng CPU tầng API khi đặt vé (K2) | 25,45% | 9,25% | Giảm 63,7% | <= 35,00% | Đạt |
| B1.2 | Số vụ Deadlock PostgreSQL khi đặt chéo đa ghế (K3) | 0 vụ | 0 vụ | Giữ nguyên | = 0 vụ | Đạt |

Ở kịch bản K2, thông lượng đặt vé tăng từ 3,88 lên 50,02 đơn mỗi giây; p95 giảm từ 52.687 xuống 18,87 ms. CPU PostgreSQL giảm từ 9,53% xuống 5,73%, CPU API giảm từ 25,45% xuống 9,25%; kiểm tra K3 không ghi nhận deadlock ở cả hai mốc. Đỉnh đặt vé tăng từ 8,42 lên 140,90 đơn mỗi giây và mức cao nhất còn giữ SLA tăng từ 0 lên 89,10 đơn mỗi giây.

## Tối ưu truy vấn Database và bộ nhớ xử lý

### 1. Vấn đề

#### a. Query Overhead và Over-fetching – Truy vấn lặp và nạp dữ liệu dư thừa

Trong hệ thống đặt vé ban đầu, mỗi khi khách hàng lựa chọn nhiều ghế, ứng dụng thực hiện một truy vấn Database riêng biệt để kiểm tra trạng thái của từng ghế.

Ví dụ, khi khách hàng đặt 8 ghế, hệ thống phải thực hiện 8 truy vấn liên tiếp xuống PostgreSQL.

Mỗi truy vấn đều phát sinh chi phí giao tiếp, thực thi SQL và chờ kết quả từ Database, làm kéo dài thời gian giao dịch đặt vé.

Ngoài ra, hệ thống còn gặp vấn đề Over-fetching, tức là truy xuất nhiều dữ liệu hơn mức thực sự cần thiết.

Với ví dụ một phòng chiếu có 200 ghế, khách chỉ đặt 8 ghế nhưng cách xử lý cũ vẫn nạp cả 200 ghế vào Java Heap. Như vậy có 192 ghế được đọc và giữ trong bộ nhớ dù không phục vụ yêu cầu này.

Mỗi khi khách hàng đặt vé, ứng dụng tải toàn bộ danh sách từ 150–300 ghế vật lý của phòng chiếu lên Java Heap, mặc dù khách hàng chỉ lựa chọn từ 1–8 ghế.

Điều này làm tăng lượng dữ liệu Database phải xử lý, tiêu tốn bộ nhớ Heap và tăng áp lực lên Garbage Collector.

#### b. N+1 Query và thiếu phân trang trong lịch sử đặt vé

N+1 Query là hiện tượng hệ thống thực hiện một truy vấn ban đầu để lấy danh sách dữ liệu, sau đó tiếp tục thực hiện N truy vấn bổ sung để lấy thông tin của từng phần tử trong danh sách.

Trong hệ thống ban đầu, khi người dùng xem lịch sử đặt vé, ứng dụng tải toàn bộ danh sách đơn hàng, sau đó tiếp tục truy vấn thông tin ghế của từng đơn, mặc dù màn hình lịch sử tóm tắt không cần hiển thị thông tin này.

Ví dụ, nếu người dùng có 2.000 đơn đặt vé, hệ thống có thể thực hiện tới 2.001 truy vấn SQL trong một request.

Khi xem lịch sử gồm 2.000 đơn, cách cũ lấy danh sách đơn bằng một truy vấn rồi tiếp tục truy vấn ghế riêng cho từng đơn. Tổng cộng một lần xem lịch sử có thể phát sinh 2.001 truy vấn SQL.

Bên cạnh đó, hệ thống chưa áp dụng phân trang, khiến toàn bộ lịch sử đặt vé được trả về trong một response JSON.

Khi số lượng đơn hàng tăng cao, cả chi phí truy vấn Database, mức tiêu thụ bộ nhớ và dung lượng dữ liệu truyền tải đều tăng theo.

### 2. Giải pháp

#### a. Batch Query và Lightweight Metadata

Batch Query là kỹ thuật xử lý nhiều đối tượng dữ liệu trong cùng một truy vấn, thay vì thực hiện từng truy vấn riêng biệt.

Hệ thống sử dụng mệnh đề IN để kiểm tra trạng thái của toàn bộ danh sách ghế khách hàng lựa chọn chỉ bằng một truy vấn Database.

Với đơn đặt 8 ghế, cách cũ kiểm tra từng ghế bằng 8 truy vấn SQL; cách mới dùng một truy vấn `IN` để kiểm tra cả 8 ghế. Số lượt gọi cơ sở dữ liệu cho bước này giảm từ 8 xuống 1.

Đồng thời, hệ thống sử dụng cấu trúc dữ liệu gọn nhẹ (Lightweight Metadata) để chỉ truy xuất những thông tin cần thiết của suất chiếu như mã suất chiếu, mã phòng, thời gian chiếu, giá vé và trạng thái.

Đối tượng `Showtime` cũ mang cả danh sách 200 ghế khi bước xử lý chỉ cần mã suất chiếu, mã phòng, giờ chiếu, giá vé và trạng thái. `ShowtimeMetadata` giữ đúng các trường cần thiết nên không tải danh sách ghế ở bước này.

Thay vì tải toàn bộ 150–300 ghế của phòng chiếu, hệ thống chỉ tải thông tin của những ghế khách hàng thực sự lựa chọn.

Trong cùng ví dụ phòng có 200 ghế và khách đặt 8 ghế, bước kiểm tra trước tối ưu phải nạp 200 ghế; sau tối ưu chỉ xử lý 8 ghế được yêu cầu cùng thông tin suất chiếu cần thiết.

Lý do: Giảm số lần giao tiếp với Database, loại bỏ dữ liệu truy xuất dư thừa và giảm lượng bộ nhớ tạm thời được cấp phát trên Java Heap.

#### b. DTO Projection – Chỉ truy xuất dữ liệu cần thiết

DTO (Data Transfer Object) là đối tượng được sử dụng để truyền dữ liệu giữa các thành phần trong hệ thống.

DTO Projection là kỹ thuật chỉ truy vấn những trường dữ liệu cần thiết và ánh xạ trực tiếp kết quả vào DTO, thay vì tải toàn bộ đối tượng cùng các dữ liệu liên quan.

Trong API lịch sử đặt vé, màn hình tóm tắt chỉ cần hiển thị những thông tin như mã đơn hàng, thời gian đặt, tổng tiền và trạng thái.

Do đó, hệ thống sử dụng DTO Projection để chỉ lấy các trường thông tin tóm tắt, không truy vấn thêm danh sách ghế của từng đơn hàng.

Màn hình danh sách đơn chỉ cần mã đơn, thời gian đặt, tổng tiền và trạng thái. Cách cũ còn tải danh sách ghế và thông tin chi tiết; DTO projection trả về các trường gọn cho danh sách, còn chi tiết ghế chỉ được lấy khi người dùng mở một đơn cụ thể.

Lý do: Loại bỏ các truy vấn N+1 phát sinh khi tải thông tin ghế, đồng thời giảm lượng dữ liệu cần xử lý và truyền tải.

#### c. Pagination – Phân trang dữ liệu

Pagination là kỹ thuật chia một tập dữ liệu lớn thành nhiều trang nhỏ, giúp hệ thống chỉ cần truy xuất một phần dữ liệu trong mỗi request.

Hệ thống áp dụng phân trang cho API lịch sử đặt vé với kích thước mặc định 20 đơn hàng/trang và tối đa 100 đơn hàng/trang.

Nếu một khách có 2.000 đơn, cách cũ trả cả 2.000 đơn trong một request. Sau khi phân trang, mỗi request chỉ lấy khoảng 20 đơn; phần lớn dữ liệu không cần xem ngay không còn được truyền và xử lý ở lần tải đầu.

Ví dụ, đối với người dùng có 2.000 đơn hàng, hệ thống chỉ cần trả về 20 đơn trong lần truy cập đầu tiên. Khi người dùng chuyển sang trang tiếp theo, hệ thống mới truy xuất các đơn hàng tương ứng.

Lý do: Giới hạn lượng dữ liệu xử lý trên mỗi request, giảm mức tiêu thụ bộ nhớ, dung lượng JSON và độ trễ phản hồi.

#### d. Database Index – Tối ưu tìm kiếm dữ liệu

Index (chỉ mục) là cấu trúc dữ liệu bổ sung trong Database, giúp hệ quản trị cơ sở dữ liệu tìm kiếm các bản ghi phù hợp mà không nhất thiết phải duyệt qua toàn bộ bảng.

Hệ thống bổ sung Composite Index (chỉ mục kết hợp nhiều cột) và Partial Index (chỉ mục trên một phần dữ liệu) để tối ưu các truy vấn lọc theo trạng thái, suất chiếu và sắp xếp theo thời gian đặt vé.

Chỉ mục ghép theo trạng thái và thời gian tạo cho phép cơ sở dữ liệu tìm các đơn `CONFIRMED` theo thứ tự mới nhất ngay trong chỉ mục, thay vì đọc nhiều bản ghi rồi sắp xếp bổ sung.

Trong ví dụ 10 đơn hàng, chỉ 3 đơn đang `CONFIRMED`; các đơn còn lại đã hủy. Partial index chỉ lập chỉ mục cho 3 đơn còn hiệu lực, dù cơ sở dữ liệu vẫn lưu đủ cả 10 đơn để giữ lịch sử.

Lý do: Giảm số lượng bản ghi PostgreSQL phải đọc và giảm chi phí tìm kiếm, lọc, sắp xếp khi lượng dữ liệu ngày càng lớn.

### 3. Kết quả

| Mã | Chỉ số đo lường | Baseline | Final | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| B2.1 | Số câu SQL kiểm tra ghế trống khi đặt 1 đơn 8 ghế | 8 queries | 1 query | Giảm 87,5% (giảm 8 lần) | <= 1 query | Đạt |
| B2.1 | Hiệu suất phần cứng xử lý đặt vé (K2 req/CPU-s) | 2,77 req/CPU-s | 78,01 req/CPU-s | Tăng 28,16 lần (+2.716,2%) | >= 80,00 req/CPU-s | Cải thiện mạnh |
| B2.2 | Số dòng PostgreSQL đọc trên mỗi đơn (K2 DB Rows/req) | 11.592,04 rows/req | 3.421,35 rows/req | Giảm 70,5% (giảm 3,39 lần) | <= 25,00 rows/req | Cải thiện mạnh |
| B6.1 | Thông lượng kịch bản lịch sử và phòng chiếu (K4 RPS) | 10,37 req/s | 80,02 req/s | Tăng 7,72 lần (+671,6%) | >= 80,00 req/s | Đạt |
| B6.1 | Độ trễ xem lịch sử user có 100 đơn (`tier100 p95`) | 6.074,24 ms | 3,98 ms | Giảm 99,93% (nhanh hơn 1.526 lần) | <= 15,00 ms | Đạt |
| B6.1 | Độ trễ xem lịch sử user có 2.000 đơn (`tier2000 p95`) | 53.564,12 ms | 3,95 ms | Giảm 99,99% (nhanh hơn 13.561 lần) | <= 15,00 ms | Đạt |
| B6.1 | Dung lượng JSON trả về khi xem lịch sử 2.000 đơn | 190.001 Bytes | 7.209 Bytes | Giảm 96,2% (nhỏ hơn 26,36 lần) | <= 5.000 Bytes | Cải thiện mạnh |
| B6.1 | Số dòng PostgreSQL đọc trên mỗi request lịch sử (K4) | 14.899,59 rows/req | 17,77 rows/req | Giảm 99,88% (giảm 838 lần) | <= 25,00 rows/req | Đạt |
| B6.1 | Đỉnh vật lý lịch sử và phòng chiếu (K4 Peak RPS) | 27,58 req/s | 874,70 req/s | Tăng 31,72 lần (+3.071,5%) | >= 150,00 req/s | Đạt |

Sau tối ưu, bước kiểm tra 8 ghế giảm từ 8 còn 1 truy vấn; hiệu suất CPU đặt vé tăng từ 2,77 lên 78,01 req/CPU-s. Với lịch sử 2.000 đơn, p95 giảm từ 53.564,12 xuống 3,95 ms; số hàng cơ sở dữ liệu đọc trên mỗi request lịch sử giảm từ 14.899,59 xuống 17,77 và dung lượng JSON giảm từ 190.001 xuống 7.209 byte.

Kết quả nổi bật: Độ trễ khi xem lịch sử của người dùng có 2.000 đơn hàng giảm từ hơn 53 giây xuống còn 3,95 ms. Dung lượng JSON giảm 96,2% và thông lượng cực đại của kịch bản K4 tăng 31,72 lần.

## Bảo toàn dữ liệu và chịu lỗi mạng

### 1. Vấn đề

#### a. Data Consistency – Tính nhất quán khi tranh chấp ghế

Khi nhiều khách hàng đồng thời đặt cùng một ghế, hệ thống cần đảm bảo chỉ có một khách hàng được phép đặt thành công.

Khi khách yêu cầu bốn ghế A1, A2, A3 và A4 nhưng A3 đã có người đặt, hệ thống không thể tạo đơn chỉ chứa A1, A2 và A4. Toàn bộ đơn phải thất bại để tránh bán thiếu ghế hoặc để dữ liệu đơn và ghế không khớp.

Đặc biệt, trong trường hợp đặt nhiều ghế, nếu một trong các ghế đã được người khác đặt, hệ thống phải hủy toàn bộ giao dịch thay vì chỉ đặt thành công một phần.

Hệ thống cần duy trì tính nguyên tử của giao dịch ngay cả khi chuyển sang cơ chế đặt vé đồng thời.

#### b. Hard Delete – Mất dữ liệu lịch sử khi hủy vé

Hard Delete (xóa cứng) là thao tác xóa vĩnh viễn một bản ghi khỏi Database.

Trong hệ thống ban đầu, khi khách hàng hủy vé, thông tin đơn hàng và dữ liệu liên quan bị xóa khỏi Database.

Mặc dù cách này cho phép giải phóng ghế để khách hàng khác đặt lại, hệ thống không còn lưu giữ được thông tin lịch sử của giao dịch đã hủy.

Điều này gây khó khăn cho quá trình thống kê, kiểm tra lịch sử giao dịch và đối soát dữ liệu của hệ thống.

#### c. Duplicate Request – Nguy cơ tạo trùng đơn khi mạng gặp sự cố

Trong các hệ thống giao tiếp qua mạng, Retry là cơ chế gửi lại request khi client không nhận được phản hồi hoặc gặp lỗi kết nối.

Tuy nhiên, việc client không nhận được phản hồi không đồng nghĩa với việc server chưa xử lý request thành công.

Ví dụ, khách hàng gửi yêu cầu đặt vé, server đã tạo đơn thành công nhưng kết nối mạng bị gián đoạn trước khi response được trả về.

Nếu server đã tạo đơn thành công nhưng phản hồi bị mất trên mạng, client có thể gửi lại request. Khi không nhận diện lần gửi lại, hệ thống có nguy cơ tạo hai đơn hoặc báo trùng ghế cho chính yêu cầu vừa thành công.

Khi client gửi lại request, hệ thống ban đầu không có cơ chế nhận diện đây là yêu cầu đã được xử lý trước đó.

Điều này có thể dẫn đến việc tạo đơn hàng trùng lặp hoặc trả về lỗi ghế đã được đặt, mặc dù chính khách hàng đó đã đặt vé thành công.

### 2. Giải pháp

#### a. Atomic Rollback – Đảm bảo tính nguyên tử của giao dịch

Atomicity (tính nguyên tử) là một trong bốn tính chất ACID của Transaction, đảm bảo toàn bộ các thao tác trong giao dịch phải cùng thành công hoặc cùng thất bại.

Hệ thống duy trì việc tạo đơn hàng và ghi nhận toàn bộ danh sách ghế trong cùng một Transaction, đồng thời sử dụng ràng buộc tại Database làm cơ chế bảo vệ cuối cùng chống đặt trùng ghế.

Nếu một ghế bị trùng, toàn bộ giao dịch sẽ được Rollback.

Trong giao dịch đặt bốn ghế, A1 và A2 có thể đã được ghi tạm trước khi phát hiện A3 xung đột. Cơ chế rollback hủy cả đơn hàng lẫn các ghế ghi tạm; A4 chưa được ghi. Kết quả là cơ sở dữ liệu không giữ một đơn đặt dở.

Lý do: Ngăn tình trạng đặt vé thành công một phần, đảm bảo tính nhất quán của dữ liệu khi nhiều khách hàng đồng thời tranh chấp ghế.

#### b. Soft Delete và Partial Unique Index

Soft Delete (xóa mềm) là kỹ thuật không xóa vĩnh viễn dữ liệu khỏi Database mà chỉ đánh dấu bản ghi đã bị hủy hoặc không còn hoạt động.

Khi khách hàng hủy vé, hệ thống chuyển trạng thái đơn hàng từ CONFIRMED sang CANCELLED, đồng thời ghi nhận thời điểm giải phóng ghế.

Tuy nhiên, nếu bản ghi đặt ghế cũ vẫn tồn tại trong Database, hệ thống cần giải quyết một vấn đề mới: làm sao khách hàng khác có thể đặt lại ghế đó mà không vi phạm ràng buộc duy nhất?

Hệ thống sử dụng Partial Unique Index.

Unique Index là cơ chế đảm bảo một giá trị hoặc một tổ hợp giá trị không được xuất hiện trùng lặp. Partial Unique Index chỉ áp dụng ràng buộc duy nhất đối với những bản ghi thỏa mãn một điều kiện nhất định.

Trong hệ thống đặt vé, ràng buộc này chỉ áp dụng đối với những ghế chưa được giải phóng (released_at IS NULL).

Nhờ đó, những đơn hàng đã hủy vẫn được lưu giữ trong Database để phục vụ thống kê và đối soát, nhưng không ngăn khách hàng khác đặt lại các ghế đã được giải phóng.

Lý do: Vừa đảm bảo tính duy nhất của các ghế đang được đặt, vừa bảo toàn toàn bộ lịch sử giao dịch của hệ thống.

#### c. Idempotency-Key – Chống tạo trùng đơn khi Retry

Idempotency (tính lũy đẳng) là tính chất đảm bảo việc thực hiện cùng một yêu cầu nhiều lần không tạo thêm tác động ngoài kết quả của lần thực hiện thành công ban đầu.

Hệ thống áp dụng Idempotency-Key bằng cách gắn một mã định danh duy nhất cho mỗi yêu cầu đặt vé.

Khi client gặp lỗi mạng và gửi lại request, client tiếp tục sử dụng mã định danh của yêu cầu ban đầu.

Server lưu Idempotency-Key trong PostgreSQL cùng với thông tin đơn hàng và mã băm SHA-256 của nội dung yêu cầu, với thời hạn lưu trữ 24 giờ.

Client gửi request với `Idempotency-Key: ABC123`; server tạo đơn BK001 và lưu khóa. Nếu phản hồi mất rồi client gửi lại cùng khóa, server trả lại BK001 đã tạo thay vì tạo thêm đơn. Hai request vì vậy chỉ tạo một đơn hàng.

Khi nhận được request, hệ thống kiểm tra hai trường hợp chính:

- Nếu Idempotency-Key và nội dung yêu cầu trùng với giao dịch đã thành công, server trả lại thông tin đơn hàng đã tạo trước đó.

- Nếu Idempotency-Key trùng nhưng nội dung yêu cầu khác nhau, server từ chối để tránh sử dụng cùng một mã định danh cho nhiều giao dịch khác nhau.

Việc lưu Idempotency-Key và tạo đơn hàng được thực hiện trong cùng một Transaction. Nếu quá trình đặt vé thất bại, thao tác lưu key cũng được Rollback.

Lý do: Đảm bảo hệ thống không tạo trùng đơn khi client gửi lại request do lỗi mạng, đồng thời tránh tình trạng khách hàng đã đặt vé thành công nhưng lại nhận được thông báo lỗi.

### 3. Kết quả

| Mã | Chỉ số đo lường | Baseline | Final | Mức thay đổi | Mục tiêu | Đánh giá |
|---|---|---:|---:|---|---|---|
| B3.1 | Số phản hồi xung đột đúng chuẩn `409 SEAT_ALREADY_BOOKED` | 0 | 1.950 | Tăng 1.950 | >= 975 | Đạt |
| B3.1 | Số phản hồi rơi vào mã lỗi cũ (HTTP 400 text / 500) | 975 lỗi | 0 lỗi | Giảm 100,0% | = 0 | Đạt |
| B3.2 | Tỷ lệ rollback nguyên tử 15 cặp đặt chéo 4 ghế giao nhau | 100,0% | 100,0% | Giữ nguyên | = 100,0% | Đạt |
| B3.2 | Độ trễ xử lý va chạm tranh ghế (K3 Booking p95) | 174,90 ms | 47,43 ms | Giảm 72,9% (nhanh hơn 3,69 lần) | <= 100,00 ms | Đạt |
| B4.1 | Bảo toàn lịch sử đơn hủy trong DB (1 = Soft Delete, 0 = Xóa cứng) | 0 | 1 | Đạt Soft Delete | = 1 | Đạt |
| B4.1 | Tỷ lệ khách khác đặt lại ghế thành công sau khi hủy | 100,0% | 100,0% | Giữ nguyên | = 100,0% | Đạt |
| B4.2 | Tỷ lệ chặn hủy vé sát giờ chiếu dưới 30 phút (HTTP 422) | 0,0% | 100,0% | Tăng 100,0% | = 100,0% | Đạt |
| B4.2 | Tỷ lệ an toàn khi 2 request cùng gọi hủy 1 vé đồng thời | 0,0% | 100,0% | Tăng 100,0% | = 100,0% | Đạt |
| B5.1 | Tỷ lệ chỉ tạo đúng 1 đơn khi gửi 13 request trùng `Idempotency-Key` | 0,0% | 100,0% | Tăng 100,0% | = 100,0% | Đạt |

Kết quả nổi bật: Hệ thống duy trì tính nguyên tử khi đặt vé đồng thời, bảo toàn lịch sử giao dịch sau khi hủy và đạt tỷ lệ chống tạo trùng đơn 100% trong kịch bản kiểm thử Idempotency.

Kiểm tra tranh chấp nhiều ghế cho kết quả rollback nguyên vẹn 100% ở cả hai mốc; sau khi hủy, ghế có thể đặt lại 100%. Với 13 request dùng cùng một idempotency key, tỷ lệ chỉ tạo một đơn tăng từ 0% lên 100%; p95 xử lý tranh chấp giảm từ 174,90 xuống 47,43 ms.

Sau khi đặt hoặc hủy vé thành công, module Booking phát `BookingCreatedEvent` hoặc `BookingCancelledEvent`. Module Cache nhận sự kiện để cập nhật hoặc vô hiệu hóa dữ liệu ghế trống mà không cần gọi trực tiếp vào phần triển khai nội bộ của Booking.


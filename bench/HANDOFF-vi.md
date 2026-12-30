# TachyonCore 2.0.0 · Bản thử NeoForge 1.21.1 (chưa phát hành)

**Kết luận:** Hai thay đổi code và đầu đo NeoForge đã có bản build thử. Có cải thiện ở một số số đo, nhưng có số đo chậm hơn và phần chưa đo. **Không đủ bằng chứng nói bản này tốt nhất hoặc nên thay bản đang dùng.**

## Bản và phạm vi

- NeoForge **21.1.227**, Minecraft **1.21.1**, Java **21.0.9**, G1, heap 4 GiB, Hari Windows; loopback, thế giới riêng seed **20261216999**. Không chạm save thật, không đăng mod.
- Control nguồn **edd8bad**, JAR SHA-256 **325cea72a36958cc80cdfa7afb6ace7e61a6b8cdbeadb3f73a7bf16c0f9dd2cb**.
- Ứng viên nguồn **b106349**, JAR SHA-256 **df34f6e404f56b1220d8718cbd9efac53dc4b0f3f760674be548003ae006c6b4**. Chỉ dùng một JAR mỗi lần, chúng có cùng mod ID.
- Ứng viên thay quét khoảng cách gần nhất bằng điều kiện kết thúc sớm tương đương tại biên 112 block; chuyển builder/chunk-cache callback sang đầu vào cố định thay vì lambda/mảng trạng thái mỗi lần gọi. Không thay slot hash có phản ví dụ đã ghi, không trộn nhánh I/O/storage độc lập.
- Xác minh **375 tệp gốc** khớp SHA-256 sau toàn bộ việc này. Mã, cache, output được tách riêng.

## A/B có raw data, mỗi số đo giữ độc lập

Hai cặp đảo thứ tự (không JFR), 90 tick warmup, 240 tick đo mỗi lượt. Cả bốn lượt xác nhận 100/100 lượt đưa người chơi mô phỏng vào PLAY, 8.100/8.100 lượt ghi gói hub được chấp nhận và xả, 20 mẫu nén đối chiếu theo byte, không phát hiện chunk hỏng trong vùng kiểm và không trip circuit breaker trong cửa sổ đo. Match exact TNT và recipe hash. NeoForge lưu cả ba dimension và thoát sạch. Đây **không phải** 100 người thật, TCP/auth hoặc kiểm mở lại save.

| Chỉ số | Trung vị control → ứng viên | Kết quả từng cặp |
| --- | --- | --- |
| MSPT trung bình | 5.551→5.297 ms | Giảm cả hai |
| MSPT P50 | 5.1565→4.9875 ms | Giảm cả hai |
| MSPT P95 | 8.251→7.532 ms | Giảm cả hai, một cặp chỉ 0.003 ms |
| MSPT P99 | 11.891→11.7365 ms | Trái chiều |
| TPS quan sát | xấp xỉ 20 ở cả hai | Không có cơ sở gọi cải thiện |
| Tick >50 ms | 0/480 và 0/480 | 0 lần và 0 ms vượt ngưỡng / 1.000 tick trong mẫu; không suy rộng |
| Đưa 100 người chơi mô phỏng vào PLAY | 4310.364→4437.839 ms | Chậm hơn cả hai |
| Gửi 8100 gói hub | 127.828→102.553 ms | Giảm cả hai |
| Nén + kiểm mẫu | 4411.914→4378.870 ms | Trái chiều; tổng byte đầu vào/vật liệu chưa ghim bằng fixture riêng |
| Hopper | 8.568→8.493 ms | Trái chiều |
| TNT | 10.862→12.831 ms | Chậm hơn cả hai; digest kết quả khớp |
| Dân làng | 134.106→97.984 ms | Giảm cả hai |
| Item/XP | 99.8985→90.6365 ms | Trái chiều |
| Tra recipe | 4.5155→3.9445 ms | Giảm cả hai |
| Peak working set cả tiến trình, lấy mẫu | 3.713→3.751 GB | Tăng cả hai; không phải heap riêng hotspot |
| CPU user cả tiến trình, lấy mẫu | 142.52→141.86 s | Giảm cả hai; CPU kernel trái chiều |

Không có điểm tổng hay trọng số. Mỗi chiều mới có hai cặp; không kết luận thứ hạng. Thời gian codec qua hai cấu hình không được coi là đối sánh cùng byte input nếu chưa ghim payload. Log/từng số đo ở evidence/neoforge-ab.

## Lỗi đo bị chặn, kiểm hạt nhân và các việc còn mở

1. Fixture NeoForge cũ có **100 EncoderException mỗi lượt vẫn báo PASS**; fixture sửa lần đầu còn thiếu connection type. Đã ghi các lượt đó là FAILED và giữ log. Fixture cuối dựng đúng trạng thái PLAY và NeoForge vanilla-like; kiểm trạng thái người chơi, kết quả từng outbound write và lỗi codec, không dựa vào marker PASS. 3 bài test âm cho runner.
2. Core JUnit **46/46** cho nhánh ứng viên (control 42/42). Microbenchmark riêng dùng JDK, không Minecraft, **70 mẫu**: ngắt quét sớm 74.64→1.39 ns/lần ở tình huống gặp player sớm, 80.81→59.00 ns khi phân tán, nhưng 20.92→22.48 ns nếu không có player hợp lệ. Cache dispatch 4.43→3.95 ns ở fixture và cùng số hit/build, **cả hai 6.82 B/lần**; không có bằng chứng giảm cấp phát ở fixture đó. Không suy rộng sang MSPT sản phẩm.
3. Bản storage-only khác đã có **41 JUnit**, các bài JVM stub/sector parser phát hiện lỗi và kiểm sửa theo mô hình; test save→stop→mở lại thực tế **CHƯA CHẠY**. Không trộn vào kết quả A/B và không gọi đó là bản phát hành.
4. TCP/auth, tải chunk/CPS mới trên NeoForge, JFR mới, redstone phức tạp, long soak, các loader/máy khác, các đối thủ NeoForge đã ghim: **CHƯA ĐO** trong batch này. Chín JAR đối thủ khớp checksum nhưng chưa chạy. Fabric pilot được lưu riêng, không dùng kết quả Fabric thay NeoForge. Không hề có số “mạnh nhất mọi chỉ số”.
5. Lượt dedicated mới bị giữ lại vì chưa xác minh được cấu hình kiểm thử Minecraft đã chấp thuận từ trước, cùng người vận hành và điều khoản. Runner hiện chỉ nhận tệp cấu hình tiền nhiệm đã xác minh, dùng nguyên byte; không tự tạo hay chỉnh chấp thuận. Đây là điều kiện nhỏ nhất để chạy tiếp dedicated suite. Cache/lab setup đã ghim, không mở cổng ngoài.
6. Đã dọn **2.486.451.646 byte logic** world/runtime copy của 14 lượt tạm đã đóng sau khi lưu báo cáo, manifest, SHA và log. Build thử và bằng chứng vẫn giữ.

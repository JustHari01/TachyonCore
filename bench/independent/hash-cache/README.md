# TachyonCore 2.0.0 · điều tra bộ nhớ, hàng đợi và tải đông người

**Phạm vi:** mã gốc cho Fabric 1.21.1, hai báo cáo cũ và phép đếm hình học độc lập. Không chạy Minecraft/Gradle, không sửa mã, không dùng save người chơi. Phép đếm không đo tốc độ JVM, MSPT, bộ nhớ hay tính tương đương gameplay. Các hạng mục dưới đây độc lập, không gộp thành điểm hoặc dùng một hạng mục để bù kết quả kém ở hạng mục khác.

## Tái lập

- `probe.cjs`: mã JavaScript thuần, không phụ thuộc gói ngoài. Bản ghi này chạy trong V8 tách biệt với máy benchmark. Trong thư mục này, dùng Node.js để chạy lại. Với PowerShell, tránh sai khác mã hóa khi redirect:

```powershell
$actual = node .\probe.cjs
if ($LASTEXITCODE -ne 0) { throw "probe failed" }
$expected = [IO.File]::ReadAllText((Resolve-Path .\observed.json)).TrimEnd()
if ($actual -cne $expected) { throw "result mismatch" }
"same result"
```

- Lệnh tương đương để lưu một bản khác trong shell ghi UTF-8: `node probe.cjs > replay.json`. Đừng ghi đè bản bằng chứng.
- `observed.json`: 10 trường hợp × 5.000 thử nghiệm. Từng trường hợp khởi động lại xorshift32 với seed `0x51A7C0DE`. Mỗi lượt lấy salt 32-bit và 2 tâm trong ±1.800.000 chunk, kể cả khi kịch bản bỏ qua tâm. Tên `random9Positive` dùng salt 31-bit không âm. Cột `pairs` giữ toàn bộ cặp kết quả theo thứ tự thử, không chỉ trung bình. Với mỗi nhóm `width` ký tự, chuyển theo bảng `alphabet` cơ số 64 (ký tự đầu là hàng cao) thành số v; cặp là `floor(v/(n+1)), v%(n+1)`. Script tự kiểm giải mã đủ 50.000 cặp.
- Nguồn: `core/src/main/java/dev/tachyoncore/engine/cache/TickEpochDirectCache.java:49–86,93–113`; thư mục `mc1.21.1/common/src/main/java/dev/tachyoncore/mc/` chứa `TachyonSharedChunkPacketCache.java:21–33`, `TachyonMassMultiplayerCertifier.java:196–205,273–286`. SHA-256 ở cuối. Không biết salt của tiến trình cũ.

## Số đã có và giả thuyết

Báo cáo multiplayer cũ ghi 8.100 lần gửi, 5.742 cache hit khi chạy riêng và 7.623 hit khi kèm Lithium. Hai số bằng 58×99 và 77×99; chênh số yêu cầu không ghi nhận hit là 2.358 so với 477. Chưa có trace gốc để kết luận số lần tạo đối tượng, nguyên nhân hay hiệu quả của Lithium. Để kiểm riêng cơ chế đụng ô: 2.048 ô direct map; x, z từ −4 đến +4; cùng 81 khóa theo thứ tự cố định, 100 lượt liên tiếp trong một epoch không có invalidation. Chỉ một khóa trong ô thì trúng 99 lần; từ hai khóa thì các khóa liên tục đẩy nhau ra. Hai salt **giả lập** 2 và 11 tái hiện chính xác 5.742 và 7.623 hit trong mô hình cũ. Không xem đó là ID thật.

Ứng viên chỉ thay `slotFor`: sau `h ^= h >>> 33` hiện có, nhân thêm `0xC4CEB9FE1A85EC53L` rồi `h ^= h >>> 33` trước mask, giống `WaitFreeLongObjectTable.mix64`. Giữ nguyên `packKey`, so sánh đủ khóa, epoch, CAS và invalidation. Đây không sửa vấn đề trùng định danh của `System.identityHashCode` nếu có. Bản thử chỉ lấy bit thấp hai tọa độ bị loại: hai hub cách nhau 32 chunk theo X cho 0/16.200 hit ở kiểm soát salt=2. Các ví dụ trong `controls` tính bằng cách quét thật 100 vòng trong mô hình JavaScript chứ không phải thực thi lớp Java đã sửa.

|Bố trí|Số khóa|Số ô chỉ có một khóa, cũ → ứng viên (trung bình)|Tốt hơn / bằng / kém (trên 5.000)|
|---|---:|---:|---:|
|origin9|81|68.1112 → 77.8926|4453 / 280 / 267|
|random9|81|62.931 → 77.8984|4511 / 197 / 292|
|random9Positive|81|63.0252 → 77.8564|4493 / 226 / 281|
|random17|289|159.1484 → 251.101|4999 / 0 / 1|
|translated32|162|120.5058 → 149.7454|4736 / 42 / 222|
|translated64|162|121.9602 → 149.6518|4673 / 54 / 273|
|hubs8|648|392.093 → 472.455|4754 / 13 / 233|
|spread|81|77.8806 → 77.9364|1913 / 1205 / 1882|
|stride|81|74.213 → 77.914|2937 / 559 / 1504|
|line|81|77.704 → 77.9306|1988 / 1125 / 1887|

Kết quả không đồng đều. Với salt=79.639.366 ở gốc, cũ có 8.019 hit nhưng ứng viên chỉ 7.029; với salt=11 giảm từ 7.623 xuống 7.227. 81 vị trí ngẫu nhiên cách xa nhau gần như không đổi. Không lấy trường hợp tốt nhất làm kết luận. Chưa đo chi phí nhân, số byte cấp phát hay hit thật sau các sự kiện cập nhật.

**Kiểm trực tiếp Java cần làm:** dùng cùng bộ khóa với `getOrBuild` và supplier có đếm, so với thứ tự hit/build của `controls`; kiểm giá trị trả về theo đủ khóa ở hai salt, cặp alias trong bảng một ô, epoch mới, null builder-result, invalidation trước/trong/sau build và xóa khi dừng. Dùng latch để điều khiển invalidation giữa lúc build (xem test BL16/34 cũ); không được tái dùng giá trị cũ ở lần gọi kế tiếp. Trong server, đối chiếu payload theo byte ở từng thay đổi block, ánh sáng, biome, block entity và đổi dimension. Không tăng hit bằng cách vô hiệu kiểm tra stale.

## Các cơ chế độc lập cần đo

1. **Tải đông người.** `TachyonParallelEntityRunner.mustRunOnMainThread:308–315` gọi `PlayerSpatialIndex.Snapshot.nearestAliveNonSpectatorDistSq:141–159` dù chỉ cần biết có người chơi hợp lệ trong ngưỡng. Có thể thoát ngay khi tìm được khoảng cách bình phương ≤112²; giữ nguyên guard hasPlayers và lọc chết/khán giả. Không thay bằng hàm dùng <. So đầu ra với hàm cũ tại 112 chính xác, một bước số thực hai phía, toàn spectator, không ai sống, mixed và tọa độ âm. 320 mob ×100 vị trí chỉ là trần số so sánh khi đủ điều kiện, không phải số đã quan sát. Không giảm AI, phạm vi, collision hay bỏ tick để tạo lợi thế.
2. **Cấp phát theo di chuyển.** `TachyonFrustumPrefetcher:30–43` gọi `TickTelemetry.snapshot:152–193` mỗi lần xét trung bình: chép và sắp xếp tới 256 long, cộng LongAdder và tạo record. Khi ≥32 người trong dimension, nhánh short circuit bỏ qua snapshot; đây không phải lời giải cho 100 người. Kiểm riêng 1/16/31/32 người. Thử tổng trượt theo ring ở main thread, so trung bình cũ qua wrap và reset. Theo dõi `LAST_PREFETCH_EPOCH` cùng `PredictiveChunkPrioritizer.players` qua đợt đăng nhập/rời liên tục; trong nguồn này chỉ thấy removePlayer ở certifier, chưa có bằng chứng đo retention thực.
3. **Điều tiết hàng đợi.** `TopologyAwareScheduler:82,108–120` dùng fixed pool; `MinecraftServerMixin:37` bỏ kết quả permit PID. `TachyonAsyncPlayerDataCache:58–77,84–101,130–135` gửi đọc NBT vào pool chung, có thể chờ 50 ms mỗi consume, clear CACHE không dừng task đã gửi. `TachyonFrustumPrefetcher:58–76` cũng đưa chunk future vào đó. Đếm số việc được nhận/đợi/hoàn tất/bỏ, tuổi lâu nhất, độ dài queue, số future chưa xong sau khi submit xong, timeout và cache fallback. Nếu thử giới hạn, chỉ từ chối dự đoán tùy chọn, trả về vanilla cho đọc hụt; không drop save, dùng caller-runs chặn server hay đợi permit khi giữ khóa. Cần tách riêng `TachyonFeatureDagScheduler.releaseAndDrain:465–519`: quét toàn PENDING trong DAG_LOCK, dispatch bên ngoài. Đo lượt duyệt, hold time, độ sâu, chờ theo stage, starvation, không thay invariant vùng ghi.
4. **Thời gian trong tick.** `ServerChunkCacheMixin:185–208` có deadline 2,5 ms mỗi level (khác comment 1,8), điều kiện ≥32 người và elapsed ≥18 ms chỉ xét khi vào; một poll dài có thể vượt hạn. Đo theo level, count/time và P99 poll; theo dõi cả backlog và CPS, không chuyển chi phí sang tick sau rồi công bố nhanh hơn. Tách booster tùy chọn với queue-only pump bắt buộc của `ParallelWaveBarrier:116–134`; không tắt pump khi worker có thể chờ main.
5. **Bộ nhớ và save.** 611,2 so 562,6 và 506,8 MiB là một mẫu cuối sau save + yêu cầu System.gc trong `TachyonSelfTestHarness:292–305`, không phải peak, RSS hay tốc độ cấp phát. `AsyncRegionIoCache:51–56,78–123` dùng access-order map nhưng get dưới shared read lock; `RegionFileMixin:49–76` vẫn copy sau write khi tắt dedup; cần kiểm đúng đắn trước khi đo. Đo payload qua getTotalBytes, số packet còn được giữ (cache có thể giữ tham chiếu hết epoch tới ghi đè), heap sau GC, RSS/private bytes, direct buffers, queue, GC pauses ở từng pha. `IOWorkerMixin:66–72` clear cả TRUE khi chạm giới hạn; kiểm store đang đợi rồi load/scan khi chạm trần, phân biệt không tồn tại với không xác định bằng chứng. Không khẳng định mất dữ liệu khi chưa tái hiện. Kiểm độc lập sau save → stop → tiến trình mới mở lại bản sao và so chunk/block/biome/light/fluid, tick chờ, entity/inventory/playerdata theo trạng thái hợp lệ.

## Giới hạn số cũ và đo đối chứng

- `reports/multiplayer-100p-and-smp-1.21.1.json`: hotspot cũ P95 32,556 ms, P99 43,346 ms khi chạy riêng; 100 ServerPlayer qua EmbeddedChannel, không phải 100 client mạng; 15 warmup + 60 tick. `TachyonMassMultiplayerCertifier:231–254` dành tối đa 250 ms prefetch trước timer đăng nhập và gọi thẳng placeNewPlayer, không đi qua toàn bộ login pacer. Ghi riêng tổng thời gian đầu-cuối và thời gian phần được đo. Dòng 318–339 chỉ kiểm chiều dài 20 payload chứ không so nội dung 8.100. Kiểm byte toàn bộ trong lượt kiểm chứng tách riêng.
- `reports/competitor-head-to-head-1.21.1.json`: 41 tick thực ghi chứ không phải 40 như mô tả; 997–999 entity sống; `TachyonMixinPlugin:41–43` observer vẫn inject MinecraftServerMixin. Ghi nhãn rõ. `TickTelemetry:12,152–176` chỉ giữ 256 tick gần nhất, TPS suy từ trung bình, percentile là chỉ số floor(n·q) zero-based. Khi mở rộng phải lưu chuỗi từng tick, TPS wall-clock, số tick >50 ms, quy tắc phân vị công bố nhất quán, không dùng snapshot cho cửa sổ dài.
- Dùng bản sao độc lập, SHA từng JAR/config, cùng seed/state, loader, JVM, RAM, thread, view/simulation distance, trace và số work units, đấu A/B hoán đổi thứ tự nhiều lần. Báo từng đối thủ và từng chỉ số, cả kết quả xấu, log lỗi và độ phân tán; không xếp hạng nếu khác workload hay thiếu dữ liệu. Giữ log thô và tệp tái lập, chỉ dọn thư mục test sinh ra không còn tham chiếu sau khi tiến trình dừng.

### JFR chẩn đoán (công thức, chưa chạy ở nhánh này)

Trong một lượt chẩn đoán tách khỏi lượt chấm, thêm các tùy chọn này trước `-jar` vào launcher server thử đã được duyệt, thư mục riêng từng lượt. Kiểm tra máy trống trước khi chạy. Không dùng Minecraft `/debug` để quy kết parallel path vì `ServerLevelMixin:191–196` yêu cầu InactiveProfiler.

```text
-XX:StartFlightRecording=name=tc,settings=profile,filename=tc.jfr,dumponexit=true,maxsize=128m
-Xlog:gc*,safepoint:file=gc.log:uptime,level,tags
```

```powershell
jfr summary .\tc.jfr
jfr print --events "jdk.GarbageCollection,jdk.GCPhasePause,jdk.ThreadPark,jdk.JavaMonitorEnter,jdk.ObjectAllocationSample,jdk.ExecutionSample" --stack-depth 24 .\tc.jfr
```

Đối chiếu mốc wall-clock/uptime của từng pha với worker, server thread và GC; sample không phải số cấp phát tuyệt đối, ngưỡng JFR có thể bỏ lỡ park ngắn. So riêng no-profiler trước khi báo hiệu năng. Xem [tùy chọn java 21](https://docs.oracle.com/en/java/javase/21/docs/specs/man/java.html) và [lệnh jfr](https://docs.oracle.com/en/java/javase/21/docs/specs/man/jfr.html).

## SHA-256

```text
33523961CA7F849F831E56D8C66578B1F9B9401F59BE0B12BA02825B6ED5BF50  TickEpochDirectCache.java (gốc)
447CE7714D163182121FAFAD562E67EE0E4B10D32D8F00B0DCFCAEDBC47D61B0  TachyonMassMultiplayerCertifier.java (gốc)
DE57222FFFAC8B801F30289BD2EBB539FE421B6BA0C4B5646C6EA675339CAFAE  multiplayer-100p-and-smp-1.21.1.json (gốc)
714288E7CB0F2F410DF12F9748D35287AC4BB0A28FC6335423DA96180738C0C8  competitor-head-to-head-1.21.1.json (gốc)
2A3C55CBE70AD6D155DEFEE8954A1A9F9DC6DB964E58ACD352DCA2734D155ADD  probe.cjs
AF7DE6B06EF56B17B59175466C1678A81EA0A2DE5C93712ACB60CF4A0067195B  observed.json
```

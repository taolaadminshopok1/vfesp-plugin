<div align="center">

# AntiESPFreecam (`vfesp-plugin`)

**Zero-GC PacketEvents 2.x Anti-ESP & Anti-Freecam Engine for Paper / Purpur 1.21.11 (`1.21.x`)**

[![Release](https://img.shields.io/github/v/release/taolaadminshopok1/vfesp-plugin?style=for-the-badge&labelColor=0f172a&color=38bdf8)](https://github.com/taolaadminshopok1/vfesp-plugin/releases)
[![CI](https://img.shields.io/github/actions/workflow/status/taolaadminshopok1/vfesp-plugin/release.yml?branch=main&style=for-the-badge&label=CI&labelColor=0f172a&color=22c55e)](https://github.com/taolaadminshopok1/vfesp-plugin/actions/workflows/release.yml)
[![Paper](https://img.shields.io/badge/Paper%20%2F%20Purpur-1.21.11%20(1.21.x)-38bdf8?style=for-the-badge&labelColor=0f172a)](https://papermc.io/)
[![Java](https://img.shields.io/badge/Java-21-f97316?style=for-the-badge&labelColor=0f172a)](https://adoptium.net/)
[![PacketEvents](https://img.shields.io/badge/PacketEvents-2.x-22c55e?style=for-the-badge&labelColor=0f172a)](https://github.com/retrooper/packetevents)
[![License](https://img.shields.io/badge/License-GPL--3.0-6366f1?style=for-the-badge&labelColor=0f172a)](LICENSE)

[English](#english) | [Tiếng Việt](#tieng-viet)

</div>

---

<a id="english"></a>

## English

### Overview

`AntiESPFreecam` v2.0.0 is a high-throughput, zero-GC **PacketEvents 2.x** Anti-ESP and Anti-Freecam plugin engineered for **Paper / Purpur 1.21.11** (compatible across `1.21.x`, Java 21). It eliminates entity/container ESP data leaks and blocks detached-camera Freecam interactions while enforcing a strict Netty thread boundary with zero Bukkit API calls off the main thread.

### Key Capabilities

| Subsystem | Implementation Highlights |
| :--- | :--- |
| **External PacketEvents 2.x Lifecycle** | `PacketEventsGuard` strictly treats `packetevents` as an external dependency: never invokes `setAPI()`, `load()`, `init()`, or `terminate()`; guards `PacketEvents.getAPI() != null && isInitialized()`; cleanly restores all hidden entities and unregisters listeners in `onDisable()`. |
| **Zero-GC Block Snapshot Cache** | `WorldBlockCache` maintains per-section `byte[4096]` snapshots inside a lock-free primitive chunk table with `VarHandle` acquire/release visibility. Populated strictly on the main thread, updated on block break/place/burn/explode/piston/fade/form/grow/spread/leaves-decay/door events, and evicted on `ChunkUnloadEvent` / `WorldUnloadEvent`. |
| **Multi-Point Peek-Safe VoxelDDA** | `VoxelDDA` and `BoundingBoxSampler` raytrace exact 1.21 pose eye heights (standing `1.62`, sneaking `1.27`, swimming/elytra/spin-attack `0.40`, scaled by `Attribute.SCALE`) against target AABB corners, center, eye, feet, and silhouette shoulders with wall-safe velocity peek lead (`175ms` default) to eliminate corner pop-in. Glass, water, lava, single slabs, stairs, fences, walls, leaves, grates, and non-occluding blocks are treated as transparent. |
| **Packet-Level Entity Culling** | `RehydrationHandler` and `PacketHider` hide occluded targets (`PLAYER`, configurable `ITEM`, `ARMOR_STAND`, `ITEM_FRAME` / `GLOW_ITEM_FRAME`, `CHEST_MINECART`, and mobs) beyond `min-hide-distance` (`8.0` blocks default) via `DESTROY_ENTITIES` while suppressing movement, `ENTITY_POSITION_SYNC`, head-look, equipment, metadata, velocity, effect, mount, and sound/particle leaks. Full position, rotation, head look, metadata, equipment, velocity, and passengers are resynced immediately when line-of-sight returns. |
| **PvP & Coexistence Safety** | `CombatTracker` never hides players within `min-hide-distance` (`8.0` blocks) or inside `combat-grace-ticks` (`100` ticks / 5s default), preserving fluid PvP and safe coexistence with `VNIAC`, `AntiXag`, `floodgate`, and `ViaVersion`. |
| **Opt-In Metadata Anti-ESP** | `MetadataSpoofer` (disabled by default) spoofs enemy health, absorption hearts, potion particles/ambient flags, and optionally armor durability/enchantment glint to defeat HealthIndicators and ArmorESP mods without breaking visible shields, totems of undying, or death animations. |
| **Anti-Freecam Engine** | `FreecamPacketListener`, `FreecamReachCheck`, `FreecamLineOfSightCheck`, and `FreecamAlertManager` validate `PLAYER_BLOCK_PLACEMENT`, `PLAYER_DIGGING` (dig actions only), and `INTERACT_ENTITY` against server-side eye position using cached `VoxelDDA` and 1.21 `BLOCK_INTERACTION_RANGE` / `ENTITY_INTERACTION_RANGE` attributes, emitting throttled staff alerts with configurable VL decay and opt-in VL kicking. |
| **Adaptive MSPT Throttle** | `AdaptiveMsptThrottle` dynamically stretches visibility scan intervals (`2 -> 4 -> 8` ticks) and prioritizes players over passive entities when server MSPT exceeds `42.0ms` (`48.0ms` critical). |

### Requirements

- **Server:** Paper or Purpur `1.21.x` (built and verified against `1.21.11`)
- **Java:** Java `21`
- **Required Dependency:** `packetevents` (PacketEvents 2.x external plugin)
- **Soft Dependencies:** `VNIAC`, `AntiXag`, `floodgate`, `ViaVersion`

### Installation

1. Install the standalone **PacketEvents 2.x** plugin into `plugins/`.
2. Download `AntiESPFreecam-<version>.jar` from [Releases](https://github.com/taolaadminshopok1/vfesp-plugin/releases) and place it into `plugins/`.
3. Restart the server to generate `plugins/AntiESPFreecam/config.yml` and set `language: en` or `language: vi`.
4. (Recommended) Enable Paper's built-in Anti-Xray (`config/paper-world-defaults.yml`) to conceal raw block palettes inside chunk packets.

### Commands & Permissions

Primary command: `/vfesp` (aliases: `/antiespfreecam`, `/aef`)

| Command | Permission | Description |
| :--- | :--- | :--- |
| `/vfesp status` | `vfesp.admin` | Displays engine state, PacketEvents status, hidden entity count, raycasts/sec, avg scan latency (us), and MSPT throttle state. |
| `/vfesp stats` | `vfesp.admin` | Displays `WorldBlockCache` chunks/sections/dirty counts, `VoxelDDA` raycast totals, combat-grace count, and throttle priority mode. |
| `/vfesp doctor` | `vfesp.admin` | Verifies PacketEvents readiness, coexistence hooks (`VNIAC`, `AntiXag`, `floodgate`, `ViaVersion`), PvP safety values, and blocked worlds. |
| `/vfesp reload` | `vfesp.admin` | Hot-reloads `config.yml` atomically across all threads and restores hidden entities if ESP is disabled. |
| `/vfesp toggle <world>` | `vfesp.admin` | Toggles Anti-ESP/Freecam per world, persists `exempt.blocked-worlds`, and immediately restores hidden entities when disabled. |

| Permission | Default | Description |
| :--- | :--- | :--- |
| `vfesp.admin` | `op` | Grants access to all `/vfesp` administration and diagnostic commands. |
| `vfesp.alerts` | `op` | Receives throttled staff alerts when Anti-Freecam cancels illegal interactions. |
| `vfesp.bypass` | `false` | Exempts a player from Anti-ESP culling and Anti-Freecam checks. |

### Building from Source

```bash
mvn -B clean test package
```

Packaged plugin JAR: `target/AntiESPFreecam-2.0.0.jar`.

---

<a id="tieng-viet"></a>

## Tiếng Việt

### Tổng Quan

`AntiESPFreecam` v2.0.0 là plugin **Anti-ESP** và **Anti-Freecam** hiệu năng cao, tối ưu zero-GC sử dụng **PacketEvents 2.x** cho **Paper / Purpur 1.21.11** (tương thích toàn bộ `1.21.x`, Java 21). Plugin chặn rò rỉ tọa độ entity/container qua gói tin mạng và ngăn tương tác xuyên tường từ camera Freecam, tuân thủ nghiêm ngặt ranh giới luồng Netty (không gọi bất kỳ API Bukkit nào ngoài main thread).

### Tính Năng Chính

| Thành Phần | Mô Tả Kỹ Thuật |
| :--- | :--- |
| **Vòng Đời PacketEvents 2.x Độc Lập** | `PacketEventsGuard` sử dụng `packetevents` như plugin ngoài: tuyệt đối không gọi `setAPI()`, `load()`, `init()` hay `terminate()`; kiểm tra `PacketEvents.getAPI() != null && isInitialized()`; khôi phục sạch toàn bộ entity đang bị ẩn và gỡ listener trong `onDisable()`. |
| **Bộ Đệm Snapshot Zero-GC** | `WorldBlockCache` lưu trạng thái độ che khuất `byte[4096]` cho từng chunk section 16x16x16 với cơ chế `VarHandle` acquire/release. Chỉ cập nhật trên main thread theo sự kiện block (`break`, `place`, `burn`, `explode`, `piston`, `fade`, `leaves-decay`, cửa) và giải phóng ngay khi `ChunkUnloadEvent` / `WorldUnloadEvent`. |
| **Raytrace Đa Điểm VoxelDDA** | `VoxelDDA` và `BoundingBoxSampler` bắn tia từ độ cao mắt chuẩn 1.21 (đứng `1.62`, cúi `1.27`, bơi/elytra/spin-attack `0.40`, hỗ trợ `Attribute.SCALE`) tới các góc AABB, tâm, đầu, chân và vai của mục tiêu kèm bù vận tốc peek (`175ms` mặc định) giúp peek góc không bị pop-in. Kính, nước, dung nham, slab đơn, cầu thang, hàng rào, lá cây và các khối không che khuất đều được coi là trong suốt. |
| **Ẩn Thực Thể Cấp Gói Tin** | `RehydrationHandler` và `PacketHider` ẩn các mục tiêu bị che khuất (`PLAYER`, tùy chọn `ITEM`, `ARMOR_STAND`, `ITEM_FRAME` / `GLOW_ITEM_FRAME`, `CHEST_MINECART`, mob) ngoài `min-hide-distance` (`8.0` block mặc định) bằng `DESTROY_ENTITIES`, đồng thời chặn các gói di chuyển, `ENTITY_POSITION_SYNC`, quay đầu, trang bị, metadata và âm thanh/particle. Khi có lại tầm nhìn, plugin đồng bộ lại đầy đủ vị trí, góc quay, metadata và trang bị. |
| **An Toàn PvP & Tương Thích** | `CombatTracker` không bao giờ ẩn người chơi trong bán kính `min-hide-distance` (`8.0` block) hoặc trong cửa sổ giao tranh `combat-grace-ticks` (`100` tick / 5 giây mặc định), giữ PvP mượt mà và tương thích an toàn với `VNIAC`, `AntiXag`, `floodgate`, `ViaVersion`. |
| **Giả Mạo Metadata Chống ESP (Tùy Chọn)** | `MetadataSpoofer` (mặc định tắt) giả mạo máu, tim hấp thụ, hiệu ứng thuốc và tùy chọn giả mạo độ bền/ánh kim giáp để vô hiệu hóa mod HealthIndicators và ArmorESP mà không làm hỏng khiên, totem hay hoạt ảnh chết. |
| **Động Cơ Chống Freecam** | `FreecamPacketListener`, `FreecamReachCheck`, `FreecamLineOfSightCheck` và `FreecamAlertManager` xác thực mở rương/tương tác khối, đào/đặt block và tương tác entity từ vị trí mắt phía server bằng `VoxelDDA` + thuộc tính 1.21 `BLOCK_INTERACTION_RANGE` / `ENTITY_INTERACTION_RANGE`, gửi cảnh báo staff có giới hạn tần suất và tùy chọn kick theo ngưỡng VL. |
| **Điều Tiết MSPT Tự Động** | `AdaptiveMsptThrottle` tự động giãn chu kỳ quét tầm nhìn (`2 -> 4 -> 8` tick) và ưu tiên quét người chơi trước các thực thể thụ động khi MSPT vượt ngưỡng `42.0ms` (`48.0ms` mức nguy cấp). |

### Yêu Cầu Hệ Thống

- **Server:** Paper hoặc Purpur `1.21.x` (kiểm thử trên `1.21.11`)
- **Java:** Java `21`
- **Plugin Bắt Buộc:** `packetevents` (PacketEvents 2.x)
- **Plugin Tương Thích Mềm:** `VNIAC`, `AntiXag`, `floodgate`, `ViaVersion`

### Cài Đặt

1. Cài đặt plugin **PacketEvents 2.x** độc lập vào thư mục `plugins/`.
2. Tải `AntiESPFreecam-<version>.jar` từ [Releases](https://github.com/taolaadminshopok1/vfesp-plugin/releases) và đặt vào `plugins/`.
3. Khởi động lại server để sinh `plugins/AntiESPFreecam/config.yml`, sau đó chọn `language: vi` hoặc `language: en`.
4. (Khuyến nghị) Bật Paper Anti-Xray (`config/paper-world-defaults.yml`) để che giấu block palette thô trong chunk packet.

### Lệnh & Quyền Hạn

Lệnh chính: `/vfesp` (lệnh phụ: `/antiespfreecam`, `/aef`)

| Lệnh | Quyền | Chức Năng |
| :--- | :--- | :--- |
| `/vfesp status` | `vfesp.admin` | Xem trạng thái động cơ, PacketEvents, số entity đang ẩn, raycasts/giây, độ trễ quét TB (us) và trạng thái điều tiết MSPT. |
| `/vfesp stats` | `vfesp.admin` | Xem thông số chi tiết `WorldBlockCache`, `VoxelDDA`, người chơi trong combat grace và chế độ ưu tiên. |
| `/vfesp doctor` | `vfesp.admin` | Kiểm tra PacketEvents, kết nối tương thích (`VNIAC`, `AntiXag`, `floodgate`, `ViaVersion`), thông số PvP và danh sách thế giới đang tắt. |
| `/vfesp reload` | `vfesp.admin` | Tải lại `config.yml` tức thì không cần khởi động lại server. |
| `/vfesp toggle <world>` | `vfesp.admin` | Bật/tắt nhanh Anti-ESP & Anti-Freecam theo từng thế giới và khôi phục ngay các entity đang bị ẩn. |

| Quyền | Mặc Định | Mô Tả |
| :--- | :--- | :--- |
| `vfesp.admin` | `op` | Sử dụng toàn bộ lệnh quản trị `/vfesp`. |
| `vfesp.alerts` | `op` | Nhận cảnh báo khi phát hiện hành vi Freecam. |
| `vfesp.bypass` | `false` | Miễn kiểm tra Anti-ESP và Anti-Freecam. |

### Biên Dịch Từ Mã Nguồn

```bash
mvn -B clean test package
```

File JAR sau khi đóng gói: `target/AntiESPFreecam-2.0.0.jar`.

---

## License

Licensed under the **GNU General Public License v3.0**. See [LICENSE](LICENSE) for details.

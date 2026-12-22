package com.bakicode.antiespfreecam.esp;

import com.bakicode.antiespfreecam.config.CheatConfig;
import com.comphenix.protocol.PacketType;
import com.comphenix.protocol.events.ListenerPriority;
import com.comphenix.protocol.events.PacketAdapter;
import com.comphenix.protocol.events.PacketContainer;
import com.comphenix.protocol.events.PacketEvent;
import com.comphenix.protocol.wrappers.BlockPosition;
import com.comphenix.protocol.wrappers.MinecraftKey;
import com.comphenix.protocol.wrappers.WrappedLevelChunkData;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * [SEC / NETTY-SAFE] Bộ lọc gói tin outbound cho Anti-ESP.
 *
 * <p>Các lỗ hổng lớn đã vá so với bản gốc:</p>
 * <ul>
 *   <li><b>Hỗ trợ {@code PacketType.Play.Server.BUNDLE} (1.19.4+)</b>: lọc atomically từng sub-packet
 *       bên trong bundle (không để lọt gói SPAWN/METADATA/EQUIPMENT đóng gói chung và không bao giờ
 *       cắt nửa bundle gây mất giáp/mất skin).</li>
 *   <li><b>Bịt toàn bộ rò rỉ entity/tọa độ</b>: bổ sung {@code ENTITY_HEAD_ROTATION},
 *       {@code ENTITY_VELOCITY}, {@code ENTITY_EFFECT}, {@code REMOVE_ENTITY_EFFECT},
 *       {@code UPDATE_ATTRIBUTES}, {@code MOUNT} (strip passenger ẩn), {@code ATTACH_ENTITY},
 *       {@code ENTITY_STATUS}, {@code ANIMATION}, {@code HURT_ANIMATION}, {@code DAMAGE_EVENT},
 *       {@code ENTITY_SOUND}, {@code COLLECT}, {@code SPAWN_ENTITY_EXPERIENCE_ORB}.</li>
 *   <li><b>Chặn Sound/Event/Particle ESP</b>: lọc {@code NAMED_SOUND_EFFECT}, {@code WORLD_EVENT},
 *       {@code WORLD_PARTICLES}, {@code BLOCK_BREAK_ANIMATION} phía sau tường (giữ bán kính gần
 *       cho PvP chân thực).</li>
 *   <li><b>Bảo vệ Container trong {@code MAP_CHUNK}</b>: xóa {@code additionalData} NBT nhạy cảm
 *       (Items, Lock, CustomName, SpawnData) của các rương/spawner/shulker bị che khuất mà vẫn
 *       giữ mô hình block nguyên vẹn (không gây lỗi tàng hình rương khi đi lại gần).</li>
 *   <li><b>Bịt leak 1-tick khi entity mới spawn</b>: chặn {@code SPAWN_ENTITY} chưa mirror đối với
 *       player/mob/item thuộc diện theo dõi để client ESP không chụp được tọa độ lần đầu.</li>
 *   <li><b>100% Netty Thread-Safe</b>: không gọi {@code player.hasPermission()} hay Bukkit API;
 *       đọc cờ exempt từ {@link VisibilityTracker#isObserverExempt(UUID)}.</li>
 * </ul>
 */
public final class PacketHider extends PacketAdapter {

    private static final PacketType[] FILTERED_SERVER_PACKETS = {
            PacketType.Play.Server.BUNDLE, // [SEC-FIX] 1.19.4+ ClientboundBundlePacket
            PacketType.Play.Server.SPAWN_ENTITY,
            PacketType.Play.Server.SPAWN_ENTITY_EXPERIENCE_ORB, // [SEC-FIX]
            PacketType.Play.Server.ENTITY_METADATA,
            PacketType.Play.Server.REL_ENTITY_MOVE,
            PacketType.Play.Server.REL_ENTITY_MOVE_LOOK,
            PacketType.Play.Server.ENTITY_LOOK,
            PacketType.Play.Server.ENTITY_TELEPORT,
            PacketType.Play.Server.ENTITY_HEAD_ROTATION, // [SEC-FIX]
            PacketType.Play.Server.ENTITY_VELOCITY, // [SEC-FIX]
            PacketType.Play.Server.ENTITY_EQUIPMENT,
            PacketType.Play.Server.ENTITY_EFFECT, // [SEC-FIX]
            PacketType.Play.Server.REMOVE_ENTITY_EFFECT, // [SEC-FIX]
            PacketType.Play.Server.UPDATE_ATTRIBUTES, // [SEC-FIX]
            PacketType.Play.Server.MOUNT, // [SEC-FIX] passengers
            PacketType.Play.Server.ATTACH_ENTITY, // [SEC-FIX] leash/attach
            PacketType.Play.Server.ENTITY_STATUS, // [SEC-FIX]
            PacketType.Play.Server.ANIMATION, // [SEC-FIX]
            PacketType.Play.Server.HURT_ANIMATION, // [SEC-FIX]
            PacketType.Play.Server.DAMAGE_EVENT, // [SEC-FIX]
            PacketType.Play.Server.ENTITY_SOUND, // [SEC-FIX]
            PacketType.Play.Server.COLLECT, // [SEC-FIX]
            PacketType.Play.Server.BLOCK_ACTION,
            PacketType.Play.Server.BLOCK_BREAK_ANIMATION, // [SEC-FIX]
            PacketType.Play.Server.TILE_ENTITY_DATA,
            PacketType.Play.Server.NAMED_SOUND_EFFECT, // [SEC-FIX]
            PacketType.Play.Server.WORLD_EVENT, // [SEC-FIX]
            PacketType.Play.Server.WORLD_PARTICLES, // [SEC-FIX]
            PacketType.Play.Server.MAP_CHUNK // [SEC-FIX] container NBT scrubbing
    };

    /** Các loại BlockEntity storage cần xóa NBT nhạy cảm khi bị tường che khuất. */
    private static final Set<String> SENSITIVE_CONTAINER_KEYS = Set.of(
            "chest",
            "trapped_chest",
            "ender_chest",
            "barrel",
            "shulker_box",
            "furnace",
            "blast_furnace",
            "smoker",
            "hopper",
            "dropper",
            "dispenser",
            "brewing_stand",
            "mob_spawner",
            "trial_spawner",
            "vault",
            "chiseled_bookshelf"
    );

    private final AtomicReference<CheatConfig> configRef;
    private final VisibilityTracker tracker;

    public PacketHider(Plugin plugin, AtomicReference<CheatConfig> configRef, VisibilityTracker tracker) {
        super(plugin, ListenerPriority.LOW, FILTERED_SERVER_PACKETS);
        this.configRef = configRef;
        this.tracker = tracker;
    }

    @Override
    public void onPacketSending(PacketEvent event) {
        CheatConfig cfg = configRef.get();
        if (!cfg.isEspEnabled()) {
            return;
        }
        Player observer = event.getPlayer();
        if (observer == null) {
            return;
        }
        UUID observerId = observer.getUniqueId();
        // [THREAD-SAFETY] Đọc cache miễn kiểm tra thay vì gọi player.hasPermission() trên Netty.
        if (tracker.isObserverExempt(observerId)) {
            return;
        }
        int selfEntityId = observer.getEntityId();
        PacketContainer packet = event.getPacket();
        PacketType type = packet.getType();

        if (type == PacketType.Play.Server.BUNDLE) {
            handleBundle(event, observerId, selfEntityId, packet, cfg);
            return;
        }
        if (type == PacketType.Play.Server.MAP_CHUNK) {
            handleMapChunk(observerId, packet, cfg);
            return;
        }

        if (shouldCancelPacket(observerId, selfEntityId, packet, cfg, null)) {
            event.setCancelled(true);
        }
    }

    /**
     * [SEC-FIX] Lọc sub-packets bên trong {@code ClientboundBundlePacket}.
     * Quyết định visibility cho từng entity chỉ lấy ĐÚNG 1 LẦN trong cùng 1 bundle để
     * {@code SPAWN_ENTITY + METADATA + EQUIPMENT + EFFECTS} luôn đi cùng nhau nguyên vẹn.
     */
    private void handleBundle(PacketEvent event, UUID observerId, int selfEntityId,
                              PacketContainer bundlePacket, CheatConfig cfg) {
        try {
            Iterable<PacketContainer> subPackets = bundlePacket.getPacketBundles().readSafely(0);
            if (subPackets == null) {
                return;
            }
            List<PacketContainer> kept = null;
            Map<Integer, Boolean> bundleDecisions = null;
            boolean modified = false;

            int index = 0;
            for (PacketContainer sub : subPackets) {
                if (sub == null) {
                    continue;
                }
                if (bundleDecisions == null) {
                    bundleDecisions = new HashMap<>(4);
                }
                boolean cancel = shouldCancelPacket(observerId, selfEntityId, sub, cfg, bundleDecisions);
                if (cancel) {
                    if (!modified) {
                        modified = true;
                        kept = new ArrayList<>();
                        int copy = 0;
                        for (PacketContainer prev : subPackets) {
                            if (copy++ >= index) {
                                break;
                            }
                            if (prev != null) {
                                kept.add(prev);
                            }
                        }
                    }
                } else if (modified) {
                    kept.add(sub);
                }
                index++;
            }

            if (!modified) {
                return;
            }
            if (kept == null || kept.isEmpty()) {
                event.setCancelled(true);
            } else {
                bundlePacket.getPacketBundles().write(0, kept);
            }
        } catch (Exception ignored) {
            // Không làm gián đoạn Netty pipeline nếu định dạng bundle thay đổi ở phiên bản tương lai.
        }
    }

    /**
     * Trả về {@code true} nếu gói tin phải bị hủy bỏ.
     */
    private boolean shouldCancelPacket(UUID observerId, int selfEntityId,
                                       PacketContainer packet, CheatConfig cfg,
                                       Map<Integer, Boolean> bundleDecisions) {
        PacketType type = packet.getType();

        // --- Container / Block entity ---
        if (type == PacketType.Play.Server.BLOCK_ACTION || type == PacketType.Play.Server.TILE_ENTITY_DATA) {
            if (!cfg.isHideContainers()) {
                return false;
            }
            BlockPosition pos = readBlockPosition(packet);
            return pos != null && !tracker.isContainerVisible(observerId, pos.getX(), pos.getY(), pos.getZ());
        }

        // --- Block break crack animation (lộ vị trí người đào xuyên tường) ---
        if (type == PacketType.Play.Server.BLOCK_BREAK_ANIMATION) {
            if (!cfg.isFilterAudioParticles()) {
                return false;
            }
            Integer breakerId = readFirstInt(packet);
            if (breakerId != null && breakerId != selfEntityId && isEntityHidden(observerId, breakerId, cfg, bundleDecisions)) {
                return true;
            }
            BlockPosition pos = readBlockPosition(packet);
            return pos != null && !tracker.isPositionVisible(observerId,
                    pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D,
                    cfg.getAudioAlwaysVisibleDistance());
        }

        // --- Audio / World Event / Particle ESP ---
        if (type == PacketType.Play.Server.NAMED_SOUND_EFFECT) {
            if (!cfg.isFilterAudioParticles() || packet.getIntegers().size() < 3) {
                return false;
            }
            Integer ix = packet.getIntegers().readSafely(0);
            Integer iy = packet.getIntegers().readSafely(1);
            Integer iz = packet.getIntegers().readSafely(2);
            if (ix == null || iy == null || iz == null) {
                return false;
            }
            // Giao thức MC mã hóa tọa độ âm thanh theo fixed-point 1/8 block.
            return !tracker.isPositionVisible(observerId, ix / 8.0D, iy / 8.0D, iz / 8.0D,
                    cfg.getAudioAlwaysVisibleDistance());
        }

        if (type == PacketType.Play.Server.WORLD_EVENT) {
            if (!cfg.isFilterAudioParticles()) {
                return false;
            }
            // Không chặn sự kiện toàn cục (Wither spawn, Ender Dragon death...).
            Boolean global = packet.getBooleans().size() > 0 ? packet.getBooleans().readSafely(0) : Boolean.FALSE;
            if (Boolean.TRUE.equals(global)) {
                return false;
            }
            BlockPosition pos = readBlockPosition(packet);
            return pos != null && !tracker.isPositionVisible(observerId,
                    pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D,
                    cfg.getAudioAlwaysVisibleDistance());
        }

        if (type == PacketType.Play.Server.WORLD_PARTICLES) {
            if (!cfg.isFilterAudioParticles() || packet.getDoubles().size() < 3) {
                return false;
            }
            Double x = packet.getDoubles().readSafely(0);
            Double y = packet.getDoubles().readSafely(1);
            Double z = packet.getDoubles().readSafely(2);
            if (x == null || y == null || z == null) {
                return false;
            }
            return !tracker.isPositionVisible(observerId, x, y, z, cfg.getAudioAlwaysVisibleDistance());
        }

        if (type == PacketType.Play.Server.SPAWN_ENTITY_EXPERIENCE_ORB) {
            if (!cfg.isHideItems() || packet.getDoubles().size() < 3) {
                return false;
            }
            Double x = packet.getDoubles().readSafely(0);
            Double y = packet.getDoubles().readSafely(1);
            Double z = packet.getDoubles().readSafely(2);
            if (x == null || y == null || z == null) {
                return false;
            }
            return !tracker.isPositionVisible(observerId, x, y, z, cfg.getAlwaysVisibleDistance());
        }

        // --- Quan hệ 2 entity: MOUNT (vehicle/passengers), ATTACH_ENTITY, COLLECT, DAMAGE_EVENT ---
        if (type == PacketType.Play.Server.MOUNT) {
            return handleMount(observerId, selfEntityId, packet, cfg, bundleDecisions);
        }
        if (type == PacketType.Play.Server.ATTACH_ENTITY) {
            return handleAttach(observerId, selfEntityId, packet, cfg, bundleDecisions);
        }
        if (type == PacketType.Play.Server.COLLECT) {
            return handleCollect(observerId, selfEntityId, packet, cfg, bundleDecisions);
        }
        if (type == PacketType.Play.Server.DAMAGE_EVENT) {
            return handleDamageEvent(observerId, selfEntityId, packet, cfg, bundleDecisions);
        }

        // --- Gói tin theo 1 entityId ---
        if (!isSingleEntityScoped(type)) {
            return false;
        }
        Integer entityId = readFirstInt(packet);
        if (entityId == null || entityId == selfEntityId) {
            return false;
        }

        VisibilityTracker.EntityState target = tracker.findState(entityId);
        if (target == null) {
            // [SEC-FIX] Chặn SPAWN_ENTITY chưa kịp mirror đối với player/mob/item ngoài bán kính gần
            // để bịt lỗ hổng rò rỉ tọa độ 1-tick đầu tiên vào cache ESP của Meteor/Wurst.
            // Vẫn cho qua tức thì nếu entity nằm ngay trong bán kính luôn hiển thị (<= 3.0m).
            if (type == PacketType.Play.Server.SPAWN_ENTITY && isTrackedSpawnType(packet, cfg)) {
                return !isSpawnWithinAlwaysVisible(observerId, packet, cfg);
            }
            return false;
        }
        if (!tracker.shouldTrack(target, cfg)) {
            return false;
        }

        boolean hidden = isEntityHidden(observerId, entityId, cfg, bundleDecisions);
        if (hidden) {
            return true;
        }

        if (type == PacketType.Play.Server.SPAWN_ENTITY) {
            tracker.setClientState(observerId, entityId, VisibilityTracker.ClientState.VISIBLE);
        }
        return false;
    }

    private boolean isEntityHidden(UUID observerId, int entityId,
                                   CheatConfig cfg, Map<Integer, Boolean> bundleDecisions) {
        VisibilityTracker.EntityState target = tracker.findState(entityId);
        if (target == null || !tracker.shouldTrack(target, cfg)) {
            return false;
        }
        if (bundleDecisions != null) {
            Boolean cached = bundleDecisions.get(entityId);
            if (cached != null) {
                return !cached;
            }
        }
        Boolean visible = tracker.desiredVisibility(observerId, entityId);
        // [SEC-FIX] Nếu chưa được đánh giá (null), coi như đang ẩn để tránh leak spawn đầu.
        boolean isVisible = Boolean.TRUE.equals(visible);
        if (bundleDecisions != null) {
            bundleDecisions.put(entityId, isVisible);
        }
        return !isVisible;
    }

    /**
     * [SEC-FIX] Chặn lộ vị trí thông qua phương tiện/hành khách: nếu vehicle ẩn thì hủy cả gói;
     * nếu hành khách ẩn thì loại bỏ entityId của hành khách khỏi mảng passengers.
     */
    private boolean handleMount(UUID observerId, int selfEntityId, PacketContainer packet,
                                CheatConfig cfg, Map<Integer, Boolean> bundleDecisions) {
        Integer vehicleId = readFirstInt(packet);
        if (vehicleId == null) {
            return false;
        }
        if (vehicleId != selfEntityId && isEntityHidden(observerId, vehicleId, cfg, bundleDecisions)) {
            return true;
        }
        if (packet.getIntegerArrays().size() == 0) {
            return false;
        }
        int[] passengers = packet.getIntegerArrays().readSafely(0);
        if (passengers == null || passengers.length == 0) {
            return false;
        }
        int visibleCount = 0;
        for (int pid : passengers) {
            if (pid == selfEntityId || !isEntityHidden(observerId, pid, cfg, bundleDecisions)) {
                visibleCount++;
            }
        }
        if (visibleCount == passengers.length) {
            return false;
        }
        int[] filtered = new int[visibleCount];
        int idx = 0;
        for (int pid : passengers) {
            if (pid == selfEntityId || !isEntityHidden(observerId, pid, cfg, bundleDecisions)) {
                filtered[idx++] = pid;
            }
        }
        packet.getIntegerArrays().write(0, filtered);
        return false;
    }

    private boolean handleAttach(UUID observerId, int selfEntityId, PacketContainer packet,
                                 CheatConfig cfg, Map<Integer, Boolean> bundleDecisions) {
        if (packet.getIntegers().size() < 2) {
            return false;
        }
        Integer attached = packet.getIntegers().readSafely(0);
        Integer holding = packet.getIntegers().readSafely(1);
        if (attached != null && attached != selfEntityId && isEntityHidden(observerId, attached, cfg, bundleDecisions)) {
            return true;
        }
        return holding != null && holding > 0 && holding != selfEntityId
                && isEntityHidden(observerId, holding, cfg, bundleDecisions);
    }

    private boolean handleCollect(UUID observerId, int selfEntityId, PacketContainer packet,
                                  CheatConfig cfg, Map<Integer, Boolean> bundleDecisions) {
        if (packet.getIntegers().size() < 2) {
            return false;
        }
        Integer collected = packet.getIntegers().readSafely(0);
        Integer collector = packet.getIntegers().readSafely(1);
        if (collected != null && collected != selfEntityId && isEntityHidden(observerId, collected, cfg, bundleDecisions)) {
            return true;
        }
        return collector != null && collector != selfEntityId && isEntityHidden(observerId, collector, cfg, bundleDecisions);
    }

    /**
     * [SEC-FIX] {@code DAMAGE_EVENT} (1.19.4+) chứa entityId nạn nhân, sourceCauseId (+1),
     * sourceDirectId (+1). Hủy nếu nạn nhân ẩn; xóa id kẻ tấn công nếu nạn nhân chính là observer.
     */
    private boolean handleDamageEvent(UUID observerId, int selfEntityId, PacketContainer packet,
                                      CheatConfig cfg, Map<Integer, Boolean> bundleDecisions) {
        if (packet.getIntegers().size() < 3) {
            return false;
        }
        Integer victimId = packet.getIntegers().readSafely(0);
        if (victimId == null) {
            return false;
        }
        if (victimId != selfEntityId) {
            return isEntityHidden(observerId, victimId, cfg, bundleDecisions);
        }
        Integer causeEncoded = packet.getIntegers().readSafely(1);
        if (causeEncoded != null && causeEncoded > 0) {
            int causeId = causeEncoded - 1;
            if (causeId != selfEntityId && isEntityHidden(observerId, causeId, cfg, bundleDecisions)) {
                packet.getIntegers().write(1, 0);
            }
        }
        Integer directEncoded = packet.getIntegers().readSafely(2);
        if (directEncoded != null && directEncoded > 0) {
            int directId = directEncoded - 1;
            if (directId != selfEntityId && isEntityHidden(observerId, directId, cfg, bundleDecisions)) {
                packet.getIntegers().write(2, 0);
            }
        }
        return false;
    }

    /**
     * [SEC-FIX] Xóa {@code additionalData} NBT nhạy cảm của container bị tường che trong {@code MAP_CHUNK}.
     * Giữ lại node {@code BlockEntityInfo} với tag {@code null} để rương/lò/spawner không bị tàng
     * hình khi người chơi tiến lại gần.
     */
    private void handleMapChunk(UUID observerId, PacketContainer packet, CheatConfig cfg) {
        if (!cfg.isHideContainers() || !cfg.isFilterChunkBlockEntities()) {
            return;
        }
        try {
            if (packet.getIntegers().size() < 2 || packet.getLevelChunkData().size() == 0) {
                return;
            }
            Integer chunkX = packet.getIntegers().readSafely(0);
            Integer chunkZ = packet.getIntegers().readSafely(1);
            WrappedLevelChunkData.ChunkData chunkData = packet.getLevelChunkData().readSafely(0);
            if (chunkX == null || chunkZ == null || chunkData == null) {
                return;
            }
            List<WrappedLevelChunkData.BlockEntityInfo> blockEntities = chunkData.getBlockEntityInfo();
            if (blockEntities == null || blockEntities.isEmpty()) {
                return;
            }
            int baseWorldX = chunkX << 4;
            int baseWorldZ = chunkZ << 4;
            boolean changed = false;

            for (WrappedLevelChunkData.BlockEntityInfo info : blockEntities) {
                if (info == null || info.getAdditionalData() == null) {
                    continue;
                }
                MinecraftKey key = info.getTypeKey();
                if (key == null || !SENSITIVE_CONTAINER_KEYS.contains(key.getKey())) {
                    continue;
                }
                int worldX = baseWorldX + (info.getSectionX() & 15);
                int worldZ = baseWorldZ + (info.getSectionZ() & 15);
                int worldY = info.getY();
                if (!tracker.isContainerVisible(observerId, worldX, worldY, worldZ)) {
                    info.setAdditionalData(null);
                    changed = true;
                }
            }
            if (changed) {
                chunkData.setBlockEntityInfo(blockEntities);
            }
        } catch (Exception ignored) {
            // An toàn trước khác biệt cấu trúc giữa các minor version.
        }
    }

    private boolean isSpawnWithinAlwaysVisible(UUID observerId, PacketContainer spawnPacket, CheatConfig cfg) {
        VisibilityTracker.ObserverState obs = tracker.getObserverState(observerId);
        if (obs == null || spawnPacket.getDoubles().size() < 3) {
            return false;
        }
        Double x = spawnPacket.getDoubles().readSafely(0);
        Double y = spawnPacket.getDoubles().readSafely(1);
        Double z = spawnPacket.getDoubles().readSafely(2);
        if (x == null || y == null || z == null) {
            return false;
        }
        double dx = obs.eyeX - x;
        double dy = obs.eyeY - y;
        double dz = obs.eyeZ - z;
        double vis = cfg.getAlwaysVisibleDistance();
        return ((dx * dx) + (dy * dy) + (dz * dz)) <= (vis * vis);
    }

    private static boolean isTrackedSpawnType(PacketContainer spawnPacket, CheatConfig cfg) {
        try {
            if (spawnPacket.getEntityTypeModifier().size() == 0) {
                return false;
            }
            EntityType entityType = spawnPacket.getEntityTypeModifier().readSafely(0);
            if (entityType == null) {
                return false;
            }
            if (entityType == EntityType.PLAYER) {
                return cfg.isHidePlayers();
            }
            if (entityType == EntityType.ITEM) {
                return cfg.isHideItems();
            }
            return cfg.isHideMobs() && entityType.isAlive();
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean isSingleEntityScoped(PacketType type) {
        return type == PacketType.Play.Server.SPAWN_ENTITY
                || type == PacketType.Play.Server.ENTITY_METADATA
                || type == PacketType.Play.Server.REL_ENTITY_MOVE
                || type == PacketType.Play.Server.REL_ENTITY_MOVE_LOOK
                || type == PacketType.Play.Server.ENTITY_LOOK
                || type == PacketType.Play.Server.ENTITY_TELEPORT
                || type == PacketType.Play.Server.ENTITY_HEAD_ROTATION
                || type == PacketType.Play.Server.ENTITY_VELOCITY
                || type == PacketType.Play.Server.ENTITY_EQUIPMENT
                || type == PacketType.Play.Server.ENTITY_EFFECT
                || type == PacketType.Play.Server.REMOVE_ENTITY_EFFECT
                || type == PacketType.Play.Server.UPDATE_ATTRIBUTES
                || type == PacketType.Play.Server.ENTITY_STATUS
                || type == PacketType.Play.Server.ANIMATION
                || type == PacketType.Play.Server.HURT_ANIMATION
                || type == PacketType.Play.Server.ENTITY_SOUND;
    }

    private static Integer readFirstInt(PacketContainer packet) {
        try {
            return packet.getIntegers().size() == 0 ? null : packet.getIntegers().readSafely(0);
        } catch (Exception ex) {
            return null;
        }
    }

    private static BlockPosition readBlockPosition(PacketContainer packet) {
        try {
            return packet.getBlockPositionModifier().size() == 0
                    ? null
                    : packet.getBlockPositionModifier().readSafely(0);
        } catch (Exception ex) {
            return null;
        }
    }

    public void forget(UUID observer) {
        tracker.forgetObserverState(observer);
    }
}

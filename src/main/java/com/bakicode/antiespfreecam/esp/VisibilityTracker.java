package com.bakicode.antiespfreecam.esp;

import com.bakicode.antiespfreecam.config.CheatConfig;
import com.bakicode.antiespfreecam.util.BoundingBoxSampler;
import com.comphenix.protocol.wrappers.BlockPosition;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Vehicle;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * [PERF / SEC / THREAD-SAFETY] Cầu nối bất biến giữa Main Thread, Raytrace Workers và Netty.
 *
 * <p>Các lỗi nghiêm trọng đã được vá:</p>
 * <ul>
 *   <li>Thay thế 2 lần {@code world.getNearbyEntities(48,48,48)} mỗi người/tick bằng Spatial Grid
 *       theo chunk (chỉ quét mỗi loaded chunk quanh người chơi đúng 1 lần/tick).</li>
 *   <li>Sửa lỗi {@code removeIf(dist >= maxDist)} xóa ngay bản ghi {@code FALSE} trước khi
 *       {@link RehydrationHandler} kịp gọi {@code hideEntity()} (bug thực thể kẹt ngoài 48m!).</li>
 *   <li>Sửa lỗi mặc định {@code Boolean.TRUE} cho entity mới gây rò rỉ gói SPAWN ban đầu tới
 *       cache ESP của Meteor/Wurst: nay mặc định {@code FALSE} + raytrace ưu tiên tức thì!</li>
 *   <li>Sửa va chạm hash {@code pairKey()} bằng cách đóng gói 2 entityId 32-bit vào {@code long}.</li>
 *   <li>Xóa {@code lastTraceTime.clear()} / {@code pendingTraces.clear()} toàn cục khi 1 người quit.</li>
 *   <li>Cache đầy đủ {@link ObserverState} (reach attributes 1.20.5+/1.21, ping, gamemode, exempt,
 *       velocity, look vector) để Netty tuyệt đối không gọi Bukkit API nữa.</li>
 *   <li>Thêm chống flicker ({@code hideDebounceTicks} khi chuyển VISIBLE→HIDDEN, 0 tick khi hiện lại)
 *       và throttle phía sau lưng (vẫn giữ an toàn F5 / xoay nhanh).</li>
 *   <li>Chấm dứt memory leak ở {@code clientStates}, {@code lastTraceTime}, {@code hiddenStreaks}
 *       và bỏ giữ strong reference Bukkit {@link Entity} giữa các tick.</li>
 * </ul>
 */
public final class VisibilityTracker {

    /** Trạng thái entity phía client (strict pairing cho hideEntity / showEntity). */
    public enum ClientState {
        UNKNOWN,
        VISIBLE,
        DESTROYED,
        FILTERED
    }

    /** Bản sao không gian bất biến của entity (Netty & worker đọc an toàn). */
    public static final class EntityState {
        public final int entityId;
        public final UUID uuid;
        public final EntityType type;
        public final double minX;
        public final double minY;
        public final double minZ;
        public final double maxX;
        public final double maxY;
        public final double maxZ;
        public final double headY;
        public final double vx;
        public final double vy;
        public final double vz;
        public final UUID worldId;
        public final boolean player;
        public final boolean item;
        public final boolean living;
        public volatile long lastSeenMillis;

        EntityState(int entityId, UUID uuid, EntityType type, BoundingBox box, double headY,
                    double vx, double vy, double vz, UUID worldId,
                    boolean player, boolean item, boolean living, long nowMillis) {
            this.entityId = entityId;
            this.uuid = uuid;
            this.type = type;
            this.minX = box.getMinX();
            this.minY = box.getMinY();
            this.minZ = box.getMinZ();
            this.maxX = box.getMaxX();
            this.maxY = box.getMaxY();
            this.maxZ = box.getMaxZ();
            this.headY = headY;
            this.vx = vx;
            this.vy = vy;
            this.vz = vz;
            this.worldId = worldId;
            this.player = player;
            this.item = item;
            this.living = living;
            this.lastSeenMillis = nowMillis;
        }

        public int getEntityId() {
            return entityId;
        }

        public UUID getUuid() {
            return uuid;
        }

        public EntityType getType() {
            return type;
        }

        public boolean isPlayer() {
            return player;
        }

        public boolean isItem() {
            return item;
        }

        public boolean isLiving() {
            return living;
        }

        public UUID getWorldId() {
            return worldId;
        }

        public double centerX() {
            return (minX + maxX) * 0.5D;
        }

        public double centerY() {
            return (minY + maxY) * 0.5D;
        }

        public double centerZ() {
            return (minZ + maxZ) * 0.5D;
        }
    }

    /** Bản sao bất biến của người quan sát (dùng cho cả Anti-ESP và Anti-Freecam trên Netty). */
    public static final class ObserverState {
        public final int entityId;
        public final UUID uuid;
        public final String name;
        public final double eyeX;
        public final double eyeY;
        public final double eyeZ;
        public final double lookX;
        public final double lookY;
        public final double lookZ;
        public final double vx;
        public final double vy;
        public final double vz;
        public final int pingMs;
        public final GameMode gameMode;
        public final double blockReach;
        public final double entityReach;
        public final UUID worldId;
        public final boolean exempt;

        ObserverState(int entityId, UUID uuid, String name,
                      double eyeX, double eyeY, double eyeZ,
                      double lookX, double lookY, double lookZ,
                      double vx, double vy, double vz,
                      int pingMs, GameMode gameMode,
                      double blockReach, double entityReach,
                      UUID worldId, boolean exempt) {
            this.entityId = entityId;
            this.uuid = uuid;
            this.name = name;
            this.eyeX = eyeX;
            this.eyeY = eyeY;
            this.eyeZ = eyeZ;
            this.lookX = lookX;
            this.lookY = lookY;
            this.lookZ = lookZ;
            this.vx = vx;
            this.vy = vy;
            this.vz = vz;
            this.pingMs = pingMs;
            this.gameMode = gameMode;
            this.blockReach = blockReach;
            this.entityReach = entityReach;
            this.worldId = worldId;
            this.exempt = exempt;
        }
    }

    private static final Attribute BLOCK_REACH_ATTR = lookupAttribute(
            "block_interaction_range", "generic.block_interaction_range");
    private static final Attribute ENTITY_REACH_ATTR = lookupAttribute(
            "entity_interaction_range", "generic.entity_interaction_range");

    private final AtomicReference<CheatConfig> configRef;
    private final OcclusionEngine occlusion;
    private final VisibilityCache cache;

    /** EntityId -> state (đọc an toàn từ Netty & workers). */
    private final ConcurrentHashMap<Integer, EntityState> entities = new ConcurrentHashMap<>();

    /** UUID -> observer state (đọc an toàn từ Netty & workers). */
    private final ConcurrentHashMap<UUID, ObserverState> observers = new ConcurrentHashMap<>();

    /** Set UUID được miễn kiểm tra, cập nhật trên main thread để Netty đọc zero-Bukkit. */
    private final Set<UUID> exemptObservers = ConcurrentHashMap.newKeySet();

    /** Chống submit trùng raytrace; key đóng gói (observerEntityId, targetEntityId) không đụng độ. */
    private final ConcurrentHashMap<Long, Boolean> pendingTraces = new ConcurrentHashMap<>();

    /** Lần raytrace cuối cùng theo từng cặp (observerEntityId, targetEntityId). */
    private final ConcurrentHashMap<Long, Long> lastTraceTime = new ConcurrentHashMap<>();

    /** Đếm số kết quả ẩn liên tiếp để debounce VISIBLE -> HIDDEN chống nhấp nháy. */
    private final ConcurrentHashMap<Long, Integer> hiddenStreaks = new ConcurrentHashMap<>();

    /** Đánh dấu 1 entityId thuộc những observer pairKey nào để dọn nhanh theo observer quit. */
    private final ConcurrentHashMap<UUID, Integer> observerEntityIds = new ConcurrentHashMap<>();

    /** Kết quả tầm nhìn mong muốn (nguồn sự thật duy nhất cho PacketHider & RehydrationHandler). */
    private final ConcurrentHashMap<UUID, ConcurrentHashMap<Integer, Boolean>> desired =
            new ConcurrentHashMap<>();

    /** Trạng thái thực tế client đang nắm giữ. */
    private final ConcurrentHashMap<UUID, ConcurrentHashMap<Integer, ClientState>> clientStates =
            new ConcurrentHashMap<>();

    /** [MAIN THREAD ONLY] Map entityId -> live Entity của đúng tick hiện tại (không rò rỉ lâu dài). */
    private final Map<Integer, Entity> currentTickEntities = new HashMap<>();

    /** [MAIN THREAD ONLY] Spatial Grid chunkKey -> list EntityState trong chunk đó (rebuild mỗi tick). */
    private final Map<OcclusionEngine.ChunkKey, List<EntityState>> spatialGrid = new HashMap<>();

    /** [MAIN THREAD ONLY] Cache tái sử dụng tránh cấp phát mỗi tick. */
    private final Map<OcclusionEngine.ChunkKey, ChunkSnapshot> roundChunkCache = new HashMap<>();
    private final Set<OcclusionEngine.ChunkKey> activeChunks = new HashSet<>();
    private final List<EntityState> candidateBuffer = new ArrayList<>(128);
    private final Map<UUID, List<Player>> playersByWorld = new HashMap<>();

    public VisibilityTracker(AtomicReference<CheatConfig> configRef) {
        this.configRef = configRef;
        CheatConfig cfg = configRef.get();
        this.cache = new VisibilityCache(cfg.getCacheTtlMillis());
        this.occlusion = new OcclusionEngine(cache, cfg.getRaytraceThreads());
    }

    /* ------------------------------------------------------------------ */
    /* Main-thread Spatial Grid tick pipeline                              */
    /* ------------------------------------------------------------------ */

    /**
     * [PERF] Một vòng quét duy nhất trên Main Thread cho toàn bộ server:
     * 1) Cập nhật ObserverState + thu thập các chunk duy nhất quanh người chơi.
     * 2) Chụp các chunk section bị thiếu/dirty (có giới hạn ngân sách/tick).
     * 3) Đọc {@code chunk.getEntities()} đúng 1 lần mỗi chunk để dựng Spatial Grid.
     * 4) Đánh giá toàn bộ cặp (observer, target) từ Spatial Grid — không gọi {@code getNearbyEntities}!
     */
    public void tickAll(Collection<? extends Player> onlinePlayers) {
        CheatConfig cfg = configRef.get();
        currentTickEntities.clear();
        spatialGrid.clear();
        roundChunkCache.clear();
        activeChunks.clear();
        playersByWorld.clear();

        if (!cfg.isEspEnabled() && !cfg.isFreecamEnabled()) {
            return;
        }

        long nowMillis = System.currentTimeMillis();
        double maxDist = cfg.getAlwaysHiddenDistance() + cfg.getDistanceHysteresis();
        int chunkRadius = Math.max(1, (int) Math.ceil(maxDist / 16.0D));
        int sectionRadiusY = Math.max(1, (int) Math.ceil(maxDist / 16.0D));
        int captureBudget = cfg.getMaxSectionCapturesPerTick();

        // 1) Cập nhật trạng thái toàn bộ online players trước (phục vụ cả Anti-ESP & Anti-Freecam).
        for (Player player : onlinePlayers) {
            ObserverState obs = refreshObserver(player, cfg, nowMillis);
            if (obs == null) {
                continue;
            }
            // Đưa chính người chơi vào bảng entities & map tick hiện tại (để resolve nhanh + hide/show).
            EntityState selfState = buildEntityState(player, nowMillis);
            if (selfState != null) {
                entities.put(selfState.entityId, selfState);
                currentTickEntities.put(selfState.entityId, player);
            }

            if (cfg.isEspEnabled() && !obs.exempt) {
                World world = player.getWorld();
                playersByWorld.computeIfAbsent(world.getUID(), ignored -> new ArrayList<>()).add(player);
            } else if (cfg.isFreecamEnabled() && !obs.exempt) {
                // Vẫn cần chụp section nhỏ quanh player cho Freecam LoS check.
                int cx = ((int) Math.floor(obs.eyeX)) >> 4;
                int sy = ((int) Math.floor(obs.eyeY)) >> 4;
                int cz = ((int) Math.floor(obs.eyeZ)) >> 4;
                captureBudget -= occlusion.ensureSectionsForChunk(
                        player.getWorld(), cx, cz, sy - 1, sy + 1, roundChunkCache, captureBudget);
            }
        }

        if (!cfg.isEspEnabled()) {
            return;
        }

        // 2) Thu thập chunk duy nhất trong phạm vi quanh tất cả người quan sát + chụp section dirty.
        for (Map.Entry<UUID, List<Player>> worldEntry : playersByWorld.entrySet()) {
            List<Player> worldPlayers = worldEntry.getValue();
            if (worldPlayers.isEmpty()) {
                continue;
            }
            World world = worldPlayers.get(0).getWorld();
            UUID worldId = world.getUID();

            activeChunks.clear();
            for (Player observer : worldPlayers) {
                ObserverState obs = observers.get(observer.getUniqueId());
                if (obs == null) {
                    continue;
                }
                int centerCx = ((int) Math.floor(obs.eyeX)) >> 4;
                int centerCz = ((int) Math.floor(obs.eyeZ)) >> 4;
                int centerSy = ((int) Math.floor(obs.eyeY)) >> 4;

                for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                    int cz = centerCz + dz;
                    for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
                        int cx = centerCx + dx;
                        if (!world.isChunkLoaded(cx, cz)) {
                            continue;
                        }
                        OcclusionEngine.ChunkKey key = new OcclusionEngine.ChunkKey(worldId, cx, cz);
                        if (activeChunks.add(key) && captureBudget > 0) {
                            captureBudget -= occlusion.ensureSectionsForChunk(
                                    world, cx, cz,
                                    centerSy - sectionRadiusY, centerSy + sectionRadiusY,
                                    roundChunkCache, captureBudget);
                        }
                    }
                }
            }

            // 3) Quét mỗi loaded chunk ĐÚNG 1 LẦN để dựng Spatial Grid (giảm >10x CPU ở đông người).
            for (OcclusionEngine.ChunkKey ck : activeChunks) {
                if (!world.isChunkLoaded(ck.chunkX, ck.chunkZ)) {
                    continue;
                }
                Chunk chunk = world.getChunkAt(ck.chunkX, ck.chunkZ);
                Entity[] chunkEntities = chunk.getEntities();
                if (chunkEntities.length == 0) {
                    continue;
                }
                List<EntityState> bucket = null;
                for (Entity entity : chunkEntities) {
                    if (entity == null || !entity.isValid()) {
                        continue;
                    }
                    // Chỉ giữ các entity liên quan tới Anti-ESP hoặc Anti-Freecam interaction.
                    if (!isRelevantEntity(entity)) {
                        continue;
                    }
                    int id = entity.getEntityId();
                    EntityState state = currentTickEntities.containsKey(id)
                            ? entities.get(id)
                            : buildEntityState(entity, nowMillis);
                    if (state == null) {
                        continue;
                    }
                    entities.put(id, state);
                    currentTickEntities.put(id, entity);
                    if (bucket == null) {
                        bucket = new ArrayList<>(chunkEntities.length);
                    }
                    bucket.add(state);
                }
                if (bucket != null) {
                    spatialGrid.put(ck, bucket);
                }
            }

            // 4) Đánh giá từng observer bằng Spatial Grid.
            for (Player observer : worldPlayers) {
                evaluateObserver(observer, cfg, chunkRadius);
            }
        }
    }

    /**
     * Đưa observer vào cache bất biến (chỉ gọi trên Main Thread).
     */
    public ObserverState refreshObserver(Player player, CheatConfig cfg, long nowMillis) {
        if (player == null || !player.isOnline()) {
            return null;
        }
        Location loc = player.getLocation();
        World world = loc.getWorld();
        if (world == null) {
            return null;
        }
        boolean exempt = cfg.isExempt(player);
        UUID uuid = player.getUniqueId();
        if (exempt) {
            exemptObservers.add(uuid);
        } else {
            exemptObservers.remove(uuid);
        }

        Vector look = loc.getDirection();
        Vector vel = player.getVelocity();
        double blockReach = resolveReach(player, BLOCK_REACH_ATTR,
                player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR
                        ? cfg.getCreativeReach() : cfg.getSurvivalReach());
        double entityReach = resolveReach(player, ENTITY_REACH_ATTR,
                player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR
                        ? cfg.getCreativeReach() : cfg.getSurvivalReach());

        ObserverState state = new ObserverState(
                player.getEntityId(),
                uuid,
                player.getName(),
                loc.getX(),
                loc.getY() + player.getEyeHeight(),
                loc.getZ(),
                look.getX(),
                look.getY(),
                look.getZ(),
                vel.getX(),
                vel.getY(),
                vel.getZ(),
                Math.max(0, player.getPing()),
                player.getGameMode(),
                blockReach,
                entityReach,
                world.getUID(),
                exempt
        );
        observers.put(uuid, state);
        observerEntityIds.put(uuid, state.entityId);
        return state;
    }

    public void updateObserver(Player player) {
        refreshObserver(player, configRef.get(), System.currentTimeMillis());
    }

    public void updateEntity(Entity entity) {
        EntityState state = buildEntityState(entity, System.currentTimeMillis());
        if (state != null) {
            entities.put(state.entityId, state);
            currentTickEntities.put(state.entityId, entity);
        }
    }

    private EntityState buildEntityState(Entity entity, long nowMillis) {
        if (entity == null || !entity.isValid()) {
            return null;
        }
        Location loc = entity.getLocation();
        World world = loc.getWorld();
        if (world == null) {
            return null;
        }
        BoundingBox box = entity.getBoundingBox();
        if (box == null) {
            return null;
        }
        boolean isPlayer = entity instanceof Player;
        boolean isLiving = entity instanceof LivingEntity;
        boolean isItem = entity instanceof Item;
        double headY = isLiving ? (loc.getY() + ((LivingEntity) entity).getEyeHeight()) : box.getMaxY();
        Vector vel = entity.getVelocity();
        return new EntityState(
                entity.getEntityId(),
                entity.getUniqueId(),
                entity.getType(),
                box,
                headY,
                vel.getX(),
                vel.getY(),
                vel.getZ(),
                world.getUID(),
                isPlayer,
                isItem,
                isLiving,
                nowMillis
        );
    }

    private static boolean isRelevantEntity(Entity entity) {
        return entity instanceof LivingEntity
                || entity instanceof Item
                || entity instanceof Vehicle
                || entity instanceof ItemFrame
                || entity instanceof ArmorStand;
    }

    private static double resolveReach(Player player, Attribute attr, double fallback) {
        if (attr == null) {
            return fallback;
        }
        AttributeInstance instance = player.getAttribute(attr);
        return instance != null ? Math.max(fallback, instance.getValue()) : fallback;
    }

    private static Attribute lookupAttribute(String... keys) {
        for (String key : keys) {
            try {
                Attribute attr = Registry.ATTRIBUTE.get(NamespacedKey.minecraft(key));
                if (attr != null) {
                    return attr;
                }
            } catch (Throwable ignored) {
                // Bỏ qua nếu server đang chạy phiên bản cũ hơn 1.20.5.
            }
        }
        return null;
    }

    /* ------------------------------------------------------------------ */
    /* Per-observer evaluation                                             */
    /* ------------------------------------------------------------------ */

    private void evaluateObserver(Player observer, CheatConfig cfg, int chunkRadius) {
        UUID observerId = observer.getUniqueId();
        ObserverState observerState = observers.get(observerId);
        if (observerState == null) {
            return;
        }

        ConcurrentHashMap<Integer, Boolean> desiredForObserver =
                desired.computeIfAbsent(observerId, ignored -> new ConcurrentHashMap<>());
        ConcurrentHashMap<Integer, ClientState> stateForObserver =
                clientStates.computeIfAbsent(observerId, ignored -> new ConcurrentHashMap<>());

        double visibleGate = cfg.getAlwaysVisibleDistance();
        double maxDistance = cfg.getAlwaysHiddenDistance();
        double hardHideDistance = maxDistance + cfg.getDistanceHysteresis();
        double visibleGateSq = visibleGate * visibleGate;
        double maxDistanceSq = maxDistance * maxDistance;
        double hardHideSq = hardHideDistance * hardHideDistance;

        int centerCx = ((int) Math.floor(observerState.eyeX)) >> 4;
        int centerCz = ((int) Math.floor(observerState.eyeZ)) >> 4;
        UUID worldId = observerState.worldId;

        candidateBuffer.clear();
        for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
            for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
                List<EntityState> bucket = spatialGrid.get(
                        new OcclusionEngine.ChunkKey(worldId, centerCx + dx, centerCz + dz));
                if (bucket == null) {
                    continue;
                }
                for (EntityState state : bucket) {
                    if (state.entityId == observerState.entityId || !shouldTrack(state, cfg)) {
                        continue;
                    }
                    double dSq = distanceSquared(observerState, state);
                    if (dSq > hardHideSq) {
                        continue;
                    }
                    candidateBuffer.add(state);
                }
            }
        }

        // Giới hạn số entity phi-player theo dõi mỗi observer (ưu tiên Players trước, gần nhất trước).
        int cap = cfg.getMaxTrackedEntitiesPerObserver();
        if (candidateBuffer.size() > cap) {
            candidateBuffer.sort(Comparator
                    .comparing((EntityState s) -> !s.player)
                    .thenComparingDouble(s -> distanceSquared(observerState, s)));
        }

        int processed = 0;
        for (EntityState state : candidateBuffer) {
            if (!state.player && processed >= cap) {
                break;
            }
            processed++;

            double distanceSquared = distanceSquared(observerState, state);
            long key = pairKey(observerState.entityId, state.entityId);

            if (distanceSquared <= visibleGateSq) {
                hiddenStreaks.remove(key);
                desiredForObserver.put(state.entityId, Boolean.TRUE);
                continue;
            }
            if (distanceSquared >= hardHideSq) {
                // [FIX] Đặt FALSE để RehydrationHandler thực sự gọi hideEntity() trước khi thu hồi key.
                hiddenStreaks.remove(key);
                desiredForObserver.put(state.entityId, Boolean.FALSE);
                continue;
            }

            // [UX] Hysteresis khoảng cách: nếu đang bị ẩn và nằm trong [max, max+hysteresis], giữ ẩn.
            Boolean previous = desiredForObserver.get(state.entityId);
            if (distanceSquared >= maxDistanceSq && (previous == null || !previous)) {
                desiredForObserver.put(state.entityId, Boolean.FALSE);
                continue;
            }

            boolean forceImmediate = false;
            if (previous == null) {
                // [SEC-FIX] Mặc định FALSE (fail-closed) thay vì TRUE để bịt lỗ hổng rò rỉ gói SPAWN
                // ban đầu tới cache ESP của client. Raytrace ưu tiên tức thì sẽ mở lại ngay ở tick sau.
                desiredForObserver.put(state.entityId, Boolean.FALSE);
                forceImmediate = true;
            }

            submitTrace(observerState, state, cfg, forceImmediate);
        }

        // [FIX] Đánh dấu FALSE cho các entity từng theo dõi nhưng đã văng ra khỏi tầm / đổi world
        // và CHỈ xóa khỏi map khi RehydrationHandler đã DESTROYED xong (hoặc entity đã chết).
        for (Map.Entry<Integer, Boolean> entry : desiredForObserver.entrySet()) {
            int entityId = entry.getKey();
            EntityState state = entities.get(entityId);
            ClientState clientState = stateForObserver.getOrDefault(entityId, ClientState.UNKNOWN);

            if (state == null || !state.worldId.equals(worldId)) {
                if (clientState == ClientState.DESTROYED || clientState == ClientState.UNKNOWN
                        || (!cfg.isSendExplicitDestroy() && clientState == ClientState.FILTERED)) {
                    desiredForObserver.remove(entityId);
                    stateForObserver.remove(entityId);
                    long key = pairKey(observerState.entityId, entityId);
                    lastTraceTime.remove(key);
                    hiddenStreaks.remove(key);
                } else {
                    entry.setValue(Boolean.FALSE);
                }
                continue;
            }

            double dSq = distanceSquared(observerState, state);
            if (dSq >= hardHideSq) {
                if (clientState == ClientState.DESTROYED || clientState == ClientState.UNKNOWN
                        || (!cfg.isSendExplicitDestroy() && clientState == ClientState.FILTERED)) {
                    // Đã gửi ENTITY_DESTROY (hoặc chưa từng spawn / tắt explicit destroy) — thu hồi an toàn!
                    desiredForObserver.remove(entityId);
                    stateForObserver.remove(entityId);
                    long key = pairKey(observerState.entityId, entityId);
                    lastTraceTime.remove(key);
                    hiddenStreaks.remove(key);
                } else {
                    entry.setValue(Boolean.FALSE);
                }
            }
        }
    }

    /**
     * Đẩy tác vụ raytrace DDA bất đồng bộ vào worker pool.
     */
    private void submitTrace(ObserverState observerState, EntityState state,
                             CheatConfig cfg, boolean forceImmediate) {
        long key = pairKey(observerState.entityId, state.entityId);
        long now = System.nanoTime();

        if (!forceImmediate) {
            // [PERF] Throttle mục tiêu phía sau lưng ở chu kỳ dài hơn để giảm ~35-50% CPU
            // mà vẫn an toàn khi dùng góc nhìn thứ 3 (F5) hoặc quay chuột đột ngột.
            long intervalMillis = isInFrontHemisphere(observerState, state)
                    ? cfg.getMinTraceIntervalMillis()
                    : cfg.getRearTraceIntervalMillis();
            Long last = lastTraceTime.get(key);
            if (last != null && now - last < intervalMillis * 1_000_000L) {
                return;
            }
        }

        if (pendingTraces.putIfAbsent(key, Boolean.TRUE) != null) {
            return;
        }
        lastTraceTime.put(key, now);

        UUID observerId = observerState.uuid;
        int targetId = state.entityId;
        int debounceTicks = cfg.getHideDebounceTicks();
        // Giới hạn ping tối đa tránh cheater dùng fake-lag để nới rộng vùng dự đoán pop-in.
        int clampedPing = Math.min(observerState.pingMs, cfg.getPredictionMaxPingMs());
        double leadTicks = ((clampedPing * 0.5D + 50.0D) / 50.0D) * cfg.getPredictionMultiplier();
        double maxPad = cfg.getPredictionMaxPadding();

        occlusion.submitRefresh(() -> {
            try {
                boolean visible = computeVisibility(observerState, state, leadTicks, maxPad);
                ConcurrentHashMap<Integer, Boolean> desiredForObserver = desired.get(observerId);
                if (desiredForObserver == null) {
                    return;
                }
                if (visible) {
                    // [UX] Chuyển ẨN -> HIỆN luôn diễn ra tức thì (0 tick debounce).
                    hiddenStreaks.remove(key);
                    desiredForObserver.put(targetId, Boolean.TRUE);
                } else {
                    Boolean current = desiredForObserver.get(targetId);
                    if (current == null || !current || debounceTicks <= 0) {
                        hiddenStreaks.remove(key);
                        desiredForObserver.put(targetId, Boolean.FALSE);
                    } else {
                        // [UX] Debounce ngắn khi VISIBLE -> HIDDEN chống nhấp nháy ở góc tường.
                        int streak = hiddenStreaks.merge(key, 1, Integer::sum);
                        if (streak >= debounceTicks) {
                            hiddenStreaks.remove(key);
                            desiredForObserver.put(targetId, Boolean.FALSE);
                        }
                    }
                }
            } finally {
                pendingTraces.remove(key);
            }
        });
    }

    private boolean computeVisibility(ObserverState observer, EntityState target,
                                      double leadTicks, double maxPad) {
        BoundingBoxSampler.Sample sample = BoundingBoxSampler.threadLocalSample();
        sample.setObserver(observer.eyeX, observer.eyeY, observer.eyeZ);
        BoundingBoxSampler.sampleEntity(
                target.minX, target.minY, target.minZ,
                target.maxX, target.maxY, target.maxZ,
                target.headY,
                target.vx, target.vy, target.vz,
                leadTicks, maxPad,
                sample);

        double obsSpeedSq = (observer.vx * observer.vx)
                + (observer.vy * observer.vy)
                + (observer.vz * observer.vz);
        boolean tryPredEye = obsSpeedSq > 0.0025D; // > 0.05 block/tick
        double predEyeX = observer.eyeX;
        double predEyeY = observer.eyeY;
        double predEyeZ = observer.eyeZ;
        if (tryPredEye) {
            double shiftX = clamp(observer.vx * leadTicks, -maxPad, maxPad);
            double shiftY = clamp(observer.vy * leadTicks, -maxPad * 0.5D, maxPad * 0.5D);
            double shiftZ = clamp(observer.vz * leadTicks, -maxPad, maxPad);
            predEyeX += shiftX;
            predEyeY += shiftY;
            predEyeZ += shiftZ;
        }
        return occlusion.traceWithPrediction(
                observer.worldId,
                observer.eyeX, observer.eyeY, observer.eyeZ,
                predEyeX, predEyeY, predEyeZ,
                tryPredEye,
                sample);
    }

    private static boolean isInFrontHemisphere(ObserverState obs, EntityState target) {
        double dx = target.centerX() - obs.eyeX;
        double dy = target.centerY() - obs.eyeY;
        double dz = target.centerZ() - obs.eyeZ;
        double dot = (dx * obs.lookX) + (dy * obs.lookY) + (dz * obs.lookZ);
        double lenSq = (dx * dx) + (dy * dy) + (dz * dz);
        return lenSq < 1.0E-4D || dot >= -0.25D * Math.sqrt(lenSq);
    }

    private static double clamp(double v, double min, double max) {
        return v < min ? min : (Math.min(v, max));
    }

    /* ------------------------------------------------------------------ */
    /* Cleanup & Lifecycle (Memory-leak free)                              */
    /* ------------------------------------------------------------------ */

    public void removeEntity(Entity entity) {
        if (entity != null) {
            removeEntityById(entity.getEntityId());
        }
    }

    public void removeEntityById(int entityId) {
        entities.remove(entityId);
        currentTickEntities.remove(entityId);
        for (ConcurrentHashMap<Integer, Boolean> map : desired.values()) {
            map.remove(entityId);
        }
        for (ConcurrentHashMap<Integer, ClientState> map : clientStates.values()) {
            map.remove(entityId);
        }
    }

    /**
     * [FIX] Chỉ dọn dữ liệu của riêng observer này (không còn gọi clear() xóa toàn server!).
     */
    public void removeObserver(UUID uuid) {
        if (uuid == null) {
            return;
        }
        observers.remove(uuid);
        exemptObservers.remove(uuid);
        desired.remove(uuid);
        clientStates.remove(uuid);

        Integer obsEntityId = observerEntityIds.remove(uuid);
        if (obsEntityId != null) {
            int match = obsEntityId;
            lastTraceTime.keySet().removeIf(k -> ((int) (k >>> 32)) == match);
            pendingTraces.keySet().removeIf(k -> ((int) (k >>> 32)) == match);
            hiddenStreaks.keySet().removeIf(k -> ((int) (k >>> 32)) == match);
        }
    }

    /**
     * Reset trạng thái tầm nhìn của 1 người chơi duy nhất khi đổi world (không ảnh hưởng người khác).
     */
    public void resetObserverForWorldChange(UUID uuid) {
        if (uuid == null) {
            return;
        }
        desired.remove(uuid);
        clientStates.remove(uuid);
        Integer obsEntityId = observerEntityIds.get(uuid);
        if (obsEntityId != null) {
            int match = obsEntityId;
            lastTraceTime.keySet().removeIf(k -> ((int) (k >>> 32)) == match);
            pendingTraces.keySet().removeIf(k -> ((int) (k >>> 32)) == match);
            hiddenStreaks.keySet().removeIf(k -> ((int) (k >>> 32)) == match);
        }
    }

    public void clearEntities() {
        entities.clear();
        currentTickEntities.clear();
        desired.clear();
        lastTraceTime.clear();
        pendingTraces.clear();
        hiddenStreaks.clear();
    }

    /**
     * [MEM-FIX] Thu hồi triệt để các entity đã quá hạn và toàn bộ key rác trong các map phụ.
     */
    public void pruneStaleEntities() {
        long threshold = System.currentTimeMillis() - 10_000L;
        Set<Integer> removedIds = new HashSet<>();
        entities.entrySet().removeIf(entry -> {
            if (entry.getValue().lastSeenMillis < threshold) {
                removedIds.add(entry.getKey());
                return true;
            }
            return false;
        });

        if (!removedIds.isEmpty()) {
            for (ConcurrentHashMap<Integer, Boolean> map : desired.values()) {
                map.keySet().removeAll(removedIds);
            }
            for (ConcurrentHashMap<Integer, ClientState> map : clientStates.values()) {
                map.keySet().removeAll(removedIds);
            }
            lastTraceTime.keySet().removeIf(k -> removedIds.contains((int) (long) k));
            hiddenStreaks.keySet().removeIf(k -> removedIds.contains((int) (long) k));
            pendingTraces.keySet().removeIf(k -> removedIds.contains((int) (long) k));
        }

        // Phòng hờ trường hợp entity bị xóa qua removeEntityById mà chưa sweep lastTraceTime.
        lastTraceTime.keySet().removeIf(k -> !entities.containsKey((int) (long) k));
        hiddenStreaks.keySet().removeIf(k -> !entities.containsKey((int) (long) k));
    }

    /* ------------------------------------------------------------------ */
    /* Netty-safe read APIs                                                */
    /* ------------------------------------------------------------------ */

    public boolean isObserverExempt(UUID observerId) {
        return observerId == null || exemptObservers.contains(observerId);
    }

    public ObserverState getObserverState(UUID observerId) {
        return observerId == null ? null : observers.get(observerId);
    }

    public EntityState findState(int entityId) {
        return entities.get(entityId);
    }

    public boolean shouldTrack(EntityState state) {
        return shouldTrack(state, configRef.get());
    }

    public boolean shouldTrack(EntityState state, CheatConfig cfg) {
        if (state == null) {
            return false;
        }
        if (state.player) {
            return cfg.isHidePlayers();
        }
        if (state.item) {
            return cfg.isHideItems();
        }
        if (state.living) {
            return cfg.isHideMobs();
        }
        return false;
    }

    public Boolean desiredVisibility(UUID observer, int entityId) {
        ConcurrentHashMap<Integer, Boolean> map = desired.get(observer);
        return map == null ? null : map.get(entityId);
    }

    public Map<Integer, Boolean> getDesired(UUID observer) {
        ConcurrentHashMap<Integer, Boolean> map = desired.get(observer);
        return map == null ? Map.of() : map;
    }

    public ClientState getClientState(UUID observer, int entityId) {
        ConcurrentHashMap<Integer, ClientState> states = clientStates.get(observer);
        if (states == null) {
            return ClientState.UNKNOWN;
        }
        ClientState state = states.get(entityId);
        return state == null ? ClientState.UNKNOWN : state;
    }

    public void setClientState(UUID observer, int entityId, ClientState state) {
        clientStates.computeIfAbsent(observer, ignored -> new ConcurrentHashMap<>()).put(entityId, state);
    }

    public void forgetObserverState(UUID observer) {
        if (observer == null) {
            return;
        }
        ConcurrentHashMap<Integer, ClientState> states = clientStates.get(observer);
        if (states != null) {
            states.clear();
        }
    }

    /**
     * [MAIN THREAD ONLY] Tra cứu live Entity O(1) thay cho vòng lặp tuyến tính cũ.
     */
    public Entity getLiveEntity(int entityId) {
        return currentTickEntities.get(entityId);
    }

    public boolean isContainerVisible(Player observer, BlockPosition position) {
        if (observer == null || position == null) {
            return true;
        }
        return isContainerVisible(observer.getUniqueId(), position.getX(), position.getY(), position.getZ());
    }

    /**
     * Netty-safe container visibility check (dùng 7 điểm quanh block, không gọi Bukkit API).
     */
    public boolean isContainerVisible(UUID observerId, int blockX, int blockY, int blockZ) {
        CheatConfig cfg = configRef.get();
        if (!cfg.isHideContainers()) {
            return true;
        }
        ObserverState obs = observers.get(observerId);
        if (obs == null) {
            return true;
        }
        double dx = obs.eyeX - (blockX + 0.5D);
        double dy = obs.eyeY - (blockY + 0.5D);
        double dz = obs.eyeZ - (blockZ + 0.5D);
        double distSq = (dx * dx) + (dy * dy) + (dz * dz);

        double vis = cfg.getAlwaysVisibleDistance();
        if (distSq <= vis * vis) {
            return true;
        }
        double hid = cfg.getAlwaysHiddenDistance();
        if (distSq >= hid * hid) {
            return false;
        }
        return occlusion.isBlockVisible(obs.worldId, obs.eyeX, obs.eyeY, obs.eyeZ, blockX, blockY, blockZ);
    }

    /**
     * [NEW] Netty-safe check cho gói tin âm thanh, particle, world event và block break animation.
     */
    public boolean isPositionVisible(UUID observerId, double x, double y, double z, double alwaysVisibleDist) {
        CheatConfig cfg = configRef.get();
        ObserverState obs = observers.get(observerId);
        if (obs == null) {
            return true;
        }
        double dx = obs.eyeX - x;
        double dy = obs.eyeY - y;
        double dz = obs.eyeZ - z;
        double distSq = (dx * dx) + (dy * dy) + (dz * dz);
        if (distSq <= alwaysVisibleDist * alwaysVisibleDist) {
            return true;
        }
        double hid = cfg.getAlwaysHiddenDistance();
        if (distSq >= hid * hid) {
            return false;
        }
        return occlusion.isRayClear(obs.worldId, obs.eyeX, obs.eyeY, obs.eyeZ, x, y, z,
                (int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z), true);
    }

    /**
     * [FIX] Khoảng cách bình phương giữa observer và entity.
     */
    private static double distanceSquared(ObserverState observer, EntityState target) {
        if (!observer.worldId.equals(target.worldId)) {
            return Double.MAX_VALUE;
        }
        double dx = observer.eyeX - target.centerX();
        double dy = observer.eyeY - target.centerY();
        double dz = observer.eyeZ - target.centerZ();
        return (dx * dx) + (dy * dy) + (dz * dz);
    }

    public double distanceSquared(Player observer, EntityState target) {
        ObserverState obs = observers.get(observer.getUniqueId());
        if (obs == null || target == null) {
            return Double.MAX_VALUE;
        }
        return distanceSquared(obs, target);
    }

    /**
     * [FIX] Đóng gói bijective không va chạm: 32 bit cao = observerEntityId, 32 bit thấp = targetEntityId.
     */
    public static long pairKey(int observerEntityId, int targetEntityId) {
        return (((long) observerEntityId) << 32) | (targetEntityId & 0xFFFFFFFFL);
    }

    public CheatConfig getConfig() {
        return configRef.get();
    }

    public OcclusionEngine getOcclusion() {
        return occlusion;
    }

    public VisibilityCache getCache() {
        return cache;
    }

    public int getTrackedEntityCount() {
        return entities.size();
    }

    public int getObserverCount() {
        return observers.size();
    }

    public void shutdown() {
        occlusion.shutdown();
        entities.clear();
        observers.clear();
        exemptObservers.clear();
        desired.clear();
        clientStates.clear();
        lastTraceTime.clear();
        pendingTraces.clear();
        hiddenStreaks.clear();
        observerEntityIds.clear();
        currentTickEntities.clear();
        spatialGrid.clear();
        roundChunkCache.clear();
        activeChunks.clear();
    }
}

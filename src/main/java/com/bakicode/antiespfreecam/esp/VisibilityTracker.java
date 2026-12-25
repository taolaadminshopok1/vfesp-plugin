package com.bakicode.antiespfreecam.esp;

import com.bakicode.antiespfreecam.config.CheatConfig;
import com.bakicode.antiespfreecam.util.BoundingBoxSampler;
import org.bukkit.Bukkit;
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
import org.bukkit.entity.Pose;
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
 * Thread-safe bridge between the main server thread, async raytrace workers, and Netty IO threads.
 *
 * <p>Strictly enforces the Netty thread boundary: all Bukkit entity/world reads occur on the main
 * server thread inside {@link #tickAll}, producing immutable {@link ObserverState} and
 * {@link EntityState} snapshots for lock-free reading by Netty and raytrace workers.</p>
 */
public final class VisibilityTracker {

    /** Client-side entity visibility state for strict DESTROY / RESPAWN pairing. */
    public enum ClientState {
        UNKNOWN,
        VISIBLE,
        DESTROYED,
        FILTERED
    }

    /** Immutable spatial snapshot of a tracked entity (safe on Netty and async workers). */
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
        public final boolean armorStand;
        public final boolean itemFrame;
        public final boolean chestMinecart;
        public final boolean living;
        public volatile long lastSeenMillis;

        public EntityState(int entityId, UUID uuid, EntityType type,
                           double minX, double minY, double minZ,
                           double maxX, double maxY, double maxZ,
                           double headY, double vx, double vy, double vz,
                           UUID worldId,
                           boolean player, boolean item, boolean armorStand,
                           boolean itemFrame, boolean chestMinecart, boolean living,
                           long nowMillis) {
            this.entityId = entityId;
            this.uuid = uuid;
            this.type = type;
            this.minX = minX;
            this.minY = minY;
            this.minZ = minZ;
            this.maxX = maxX;
            this.maxY = maxY;
            this.maxZ = maxZ;
            this.headY = headY;
            this.vx = vx;
            this.vy = vy;
            this.vz = vz;
            this.worldId = worldId;
            this.player = player;
            this.item = item;
            this.armorStand = armorStand;
            this.itemFrame = itemFrame;
            this.chestMinecart = chestMinecart;
            this.living = living;
            this.lastSeenMillis = nowMillis;
        }

        public boolean isMob() {
            return living && !player && !armorStand;
        }

        public double centerX() { return (minX + maxX) * 0.5D; }
        public double centerY() { return (minY + maxY) * 0.5D; }
        public double centerZ() { return (minZ + maxZ) * 0.5D; }
    }

    /** Immutable observer snapshot shared with Anti-ESP and Anti-Freecam on Netty. */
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
        public final Pose pose;
        public final double blockReach;
        public final double entityReach;
        public final UUID worldId;
        public final boolean exempt;

        public ObserverState(int entityId, UUID uuid, String name,
                             double eyeX, double eyeY, double eyeZ,
                             double lookX, double lookY, double lookZ,
                             double vx, double vy, double vz,
                             int pingMs, GameMode gameMode, Pose pose,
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
            this.pose = pose;
            this.blockReach = blockReach;
            this.entityReach = entityReach;
            this.worldId = worldId;
            this.exempt = exempt;
        }
    }

    private static volatile boolean attributesResolved = false;
    private static Attribute blockReachAttr;
    private static Attribute entityReachAttr;
    private static Attribute scaleAttr;

    private final AtomicReference<CheatConfig> configRef;
    private final OcclusionEngine occlusion;
    private final VisibilityCache cache;
    private final CombatTracker combatTracker;
    private final AdaptiveMsptThrottle msptThrottle;
    private final EntityMetadataCache metadataCache;

    private final ConcurrentHashMap<Integer, EntityState> entities = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, ObserverState> observers = new ConcurrentHashMap<>();
    private final Set<UUID> exemptObservers = ConcurrentHashMap.newKeySet();

    private final ConcurrentHashMap<Long, Boolean> pendingTraces = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Long> lastTraceTime = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Integer> hiddenStreaks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Integer> observerEntityIds = new ConcurrentHashMap<>();

    private final ConcurrentHashMap<UUID, ConcurrentHashMap<Integer, Boolean>> desired =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, ConcurrentHashMap<Integer, ClientState>> clientStates =
            new ConcurrentHashMap<>();

    // Main-thread scratch collections (reused across ticks for minimal GC)
    private final Map<Integer, Entity> currentTickEntities = new HashMap<>();
    private final Map<Long, List<EntityState>> spatialGrid = new HashMap<>();
    private final Map<Long, ChunkSnapshot> roundChunkCache = new HashMap<>();
    private final Set<Long> activeChunks = new HashSet<>();
    private final List<EntityState> candidateBuffer = new ArrayList<>(128);
    private final Map<UUID, List<Player>> playersByWorld = new HashMap<>();

    private volatile long currentServerTick = 0L;

    public VisibilityTracker(AtomicReference<CheatConfig> configRef) {
        this(configRef, new WorldBlockCache(), new CombatTracker(), new AdaptiveMsptThrottle(),
                new EntityMetadataCache());
    }

    public VisibilityTracker(AtomicReference<CheatConfig> configRef,
                             WorldBlockCache blockCache,
                             CombatTracker combatTracker,
                             AdaptiveMsptThrottle msptThrottle,
                             EntityMetadataCache metadataCache) {
        this.configRef = configRef;
        CheatConfig cfg = configRef.get();
        this.cache = new VisibilityCache(cfg.getCacheTtlMillis());
        this.occlusion = new OcclusionEngine(cache, blockCache, cfg.getRaytraceThreads());
        this.combatTracker = combatTracker;
        this.msptThrottle = msptThrottle;
        this.metadataCache = metadataCache;
    }

    /* ------------------------------------------------------------------ */
    /* Main-thread tick pipeline                                           */
    /* ------------------------------------------------------------------ */

    public void tickAll(Collection<? extends Player> onlinePlayers, long serverTick, double currentMspt) {
        this.currentServerTick = serverTick;
        CheatConfig cfg = configRef.get();

        currentTickEntities.clear();
        roundChunkCache.clear();
        playersByWorld.clear();

        if (!cfg.isEspEnabled() && !cfg.isFreecamEnabled()) {
            return;
        }

        occlusion.sampleRaycastRate();
        long nowMillis = System.currentTimeMillis();
        int captureBudget = cfg.getMaxSectionCapturesPerTick();

        // Always refresh observer snapshots every tick so Anti-Freecam eye coordinates stay exact.
        for (Player player : onlinePlayers) {
            ObserverState obs = refreshObserver(player, cfg, nowMillis);
            if (obs == null) {
                continue;
            }
            EntityState selfState = buildEntityState(player, nowMillis);
            if (selfState != null) {
                entities.put(selfState.entityId, selfState);
                currentTickEntities.put(selfState.entityId, player);
            }
            if (cfg.isEspEnabled() && !obs.exempt) {
                playersByWorld.computeIfAbsent(player.getWorld().getUID(), ignored -> new ArrayList<>()).add(player);
            } else if (cfg.isFreecamEnabled() && !obs.exempt && captureBudget > 0) {
                int cx = VoxelDDA.floor(obs.eyeX) >> 4;
                int sy = VoxelDDA.floor(obs.eyeY) >> 4;
                int cz = VoxelDDA.floor(obs.eyeZ) >> 4;
                captureBudget -= occlusion.ensureSectionsForChunk(
                        player.getWorld(), cx, cz, sy - 1, sy + 1, roundChunkCache, captureBudget);
            }
        }

        if (!cfg.isEspEnabled()) {
            return;
        }

        // Evaluate adaptive MSPT throttle (stretches scan interval 2 -> 4 -> 8 ticks above threshold).
        msptThrottle.evaluate(
                currentMspt,
                cfg.isAdaptiveMsptThrottle(),
                cfg.getMsptThreshold(),
                cfg.getMsptCriticalThreshold(),
                cfg.getScanIntervalBaseTicks(),
                cfg.getScanIntervalElevatedTicks(),
                cfg.getScanIntervalCriticalTicks());

        if (!msptThrottle.shouldScanThisTick(serverTick)) {
            return;
        }

        boolean scanNonPlayers = msptThrottle.shouldScanNonPlayers();
        double maxDist = cfg.getAlwaysHiddenDistance() + cfg.getDistanceHysteresis();
        int chunkRadius = Math.max(1, (int) Math.ceil(maxDist / 16.0D));
        int sectionRadiusY = Math.max(1, (int) Math.ceil(maxDist / 16.0D));

        for (Map.Entry<UUID, List<Player>> worldEntry : playersByWorld.entrySet()) {
            List<Player> worldPlayers = worldEntry.getValue();
            if (worldPlayers.isEmpty()) {
                continue;
            }
            World world = worldPlayers.get(0).getWorld();
            spatialGrid.clear();
            activeChunks.clear();
            roundChunkCache.clear();

            for (Player observer : worldPlayers) {
                ObserverState obs = observers.get(observer.getUniqueId());
                if (obs == null) {
                    continue;
                }
                int centerCx = VoxelDDA.floor(obs.eyeX) >> 4;
                int centerCz = VoxelDDA.floor(obs.eyeZ) >> 4;
                int centerSy = VoxelDDA.floor(obs.eyeY) >> 4;

                for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                    int cz = centerCz + dz;
                    for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
                        int cx = centerCx + dx;
                        if (!world.isChunkLoaded(cx, cz)) {
                            continue;
                        }
                        long chunkKey = WorldBlockCache.packChunkKey(cx, cz);
                        if (activeChunks.add(chunkKey) && captureBudget > 0) {
                            captureBudget -= occlusion.ensureSectionsForChunk(
                                    world, cx, cz,
                                    centerSy - sectionRadiusY, centerSy + sectionRadiusY,
                                    roundChunkCache, captureBudget);
                        }
                    }
                }
            }

            // Build per-world chunk spatial grid (single pass per loaded chunk).
            for (Long packedKey : activeChunks) {
                int cx = (int) (packedKey >> 32);
                int cz = (int) (long) packedKey;
                if (!world.isChunkLoaded(cx, cz)) {
                    continue;
                }
                Chunk chunk = world.getChunkAt(cx, cz);
                Entity[] chunkEntities = chunk.getEntities();
                if (chunkEntities.length == 0) {
                    continue;
                }
                List<EntityState> bucket = null;
                for (Entity entity : chunkEntities) {
                    if (entity == null || !entity.isValid() || !isRelevantEntity(entity)) {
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
                    spatialGrid.put(packedKey, bucket);
                }
            }

            for (Player observer : worldPlayers) {
                evaluateObserver(observer, cfg, chunkRadius, serverTick, scanNonPlayers);
            }
        }
    }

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
        Pose pose = player.getPose();
        double scale = resolveScale(player);
        double eyeHeight = VoxelDDA.eyeHeightForPose(pose, scale);

        boolean creative = player.getGameMode() == GameMode.CREATIVE
                || player.getGameMode() == GameMode.SPECTATOR;
        double fallbackReach = creative ? cfg.getCreativeReach() : cfg.getSurvivalReach();
        ensureAttributesResolved();
        double blockReach = resolveReach(player, blockReachAttr, fallbackReach);
        double entityReach = resolveReach(player, entityReachAttr, fallbackReach);

        ObserverState state = new ObserverState(
                player.getEntityId(),
                uuid,
                player.getName(),
                loc.getX(),
                loc.getY() + eyeHeight,
                loc.getZ(),
                look.getX(),
                look.getY(),
                look.getZ(),
                vel.getX(),
                vel.getY(),
                vel.getZ(),
                Math.max(0, player.getPing()),
                player.getGameMode(),
                pose,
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
        EntityType type = entity.getType();
        boolean isPlayer = entity instanceof Player;
        boolean isArmorStand = entity instanceof ArmorStand;
        boolean isItem = entity instanceof Item;
        boolean isItemFrame = entity instanceof ItemFrame
                || type == EntityType.ITEM_FRAME
                || type == EntityType.GLOW_ITEM_FRAME;
        boolean isChestMinecart = type == EntityType.CHEST_MINECART;
        boolean isLiving = entity instanceof LivingEntity;

        double headY;
        if (isPlayer) {
            Player p = (Player) entity;
            headY = loc.getY() + VoxelDDA.eyeHeightForPose(p.getPose(), resolveScale(p));
        } else if (isLiving) {
            headY = loc.getY() + ((LivingEntity) entity).getEyeHeight();
        } else {
            headY = box.getMaxY();
        }

        Vector vel = entity.getVelocity();
        return new EntityState(
                entity.getEntityId(),
                entity.getUniqueId(),
                type,
                box.getMinX(), box.getMinY(), box.getMinZ(),
                box.getMaxX(), box.getMaxY(), box.getMaxZ(),
                headY,
                vel.getX(), vel.getY(), vel.getZ(),
                world.getUID(),
                isPlayer,
                isItem,
                isArmorStand,
                isItemFrame,
                isChestMinecart,
                isLiving,
                nowMillis
        );
    }

    private static boolean isRelevantEntity(Entity entity) {
        EntityType type = entity.getType();
        return entity instanceof LivingEntity
                || entity instanceof Item
                || entity instanceof ItemFrame
                || entity instanceof ArmorStand
                || entity instanceof Vehicle
                || type == EntityType.CHEST_MINECART;
    }

    private static void ensureAttributesResolved() {
        if (attributesResolved) {
            return;
        }
        if (Bukkit.getServer() == null) {
            return;
        }
        blockReachAttr = lookupAttribute("block_interaction_range", "generic.block_interaction_range");
        entityReachAttr = lookupAttribute("entity_interaction_range", "generic.entity_interaction_range");
        scaleAttr = lookupAttribute("scale", "generic.scale");
        attributesResolved = true;
    }

    private static double resolveReach(Player player, Attribute attr, double fallback) {
        if (attr == null) {
            return fallback;
        }
        AttributeInstance instance = player.getAttribute(attr);
        return instance != null ? Math.max(fallback, instance.getValue()) : fallback;
    }

    private static double resolveScale(Player player) {
        ensureAttributesResolved();
        if (scaleAttr == null) {
            return 1.0D;
        }
        AttributeInstance instance = player.getAttribute(scaleAttr);
        return instance != null ? instance.getValue() : 1.0D;
    }

    private static Attribute lookupAttribute(String... keys) {
        for (String key : keys) {
            try {
                Attribute attr = Registry.ATTRIBUTE.get(NamespacedKey.minecraft(key));
                if (attr != null) {
                    return attr;
                }
            } catch (Throwable ignored) {
                // Fallback for older 1.21 minor builds or unit test environments.
            }
        }
        return null;
    }

    /* ------------------------------------------------------------------ */
    /* Per-observer evaluation, min-hide-distance & combat grace           */
    /* ------------------------------------------------------------------ */

    /**
     * Pure exemption predicate testable without a live server.
     *
     * <p>Returns {@code true} when {@code target} MUST remain visible to {@code observer}
     * because it is within {@code min-hide-distance} (default 8 blocks) or because either
     * player is inside the active {@code combat-grace-ticks} window (default 100 ticks / 5s).</p>
     */
    public boolean isExemptFromHiding(ObserverState observer, EntityState target,
                                      CheatConfig cfg, long serverTick) {
        if (observer == null || target == null || cfg == null) {
            return true;
        }
        if (observer.exempt || observer.entityId == target.entityId) {
            return true;
        }
        double distSq = distanceSquared(observer, target);
        double minHide = cfg.getMinHideDistance();
        if (distSq <= minHide * minHide) {
            return true;
        }
        if (target.player && cfg.getCombatGraceTicks() > 0L) {
            long grace = cfg.getCombatGraceTicks();
            if (combatTracker.isInCombat(target.uuid, serverTick, grace)
                    || combatTracker.isInCombat(observer.uuid, serverTick, grace)) {
                return true;
            }
        }
        return false;
    }

    private void evaluateObserver(Player observer, CheatConfig cfg, int chunkRadius,
                                  long serverTick, boolean scanNonPlayers) {
        UUID observerId = observer.getUniqueId();
        ObserverState observerState = observers.get(observerId);
        if (observerState == null) {
            return;
        }

        ConcurrentHashMap<Integer, Boolean> desiredForObserver =
                desired.computeIfAbsent(observerId, ignored -> new ConcurrentHashMap<>());
        ConcurrentHashMap<Integer, ClientState> stateForObserver =
                clientStates.computeIfAbsent(observerId, ignored -> new ConcurrentHashMap<>());

        double maxDistance = cfg.getAlwaysHiddenDistance();
        double hardHideDistance = maxDistance + cfg.getDistanceHysteresis();
        double maxDistanceSq = maxDistance * maxDistance;
        double hardHideSq = hardHideDistance * hardHideDistance;

        int centerCx = VoxelDDA.floor(observerState.eyeX) >> 4;
        int centerCz = VoxelDDA.floor(observerState.eyeZ) >> 4;
        UUID worldId = observerState.worldId;

        candidateBuffer.clear();
        for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
            for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
                List<EntityState> bucket = spatialGrid.get(
                        WorldBlockCache.packChunkKey(centerCx + dx, centerCz + dz));
                if (bucket == null) {
                    continue;
                }
                for (EntityState state : bucket) {
                    if (state.entityId == observerState.entityId || !shouldTrack(state, cfg)) {
                        continue;
                    }
                    if (!state.player && !scanNonPlayers) {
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

        // Prioritize players first, then nearest entities when capped.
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

            long key = pairKey(observerState.entityId, state.entityId);

            // Hard PvP & proximity safety: never hide inside min-hide-distance or combat grace.
            if (isExemptFromHiding(observerState, state, cfg, serverTick)) {
                hiddenStreaks.remove(key);
                desiredForObserver.put(state.entityId, Boolean.TRUE);
                continue;
            }

            double distanceSquared = distanceSquared(observerState, state);
            if (distanceSquared >= hardHideSq) {
                hiddenStreaks.remove(key);
                desiredForObserver.put(state.entityId, Boolean.FALSE);
                continue;
            }

            Boolean previous = desiredForObserver.get(state.entityId);
            if (distanceSquared >= maxDistanceSq && (previous == null || !previous)) {
                desiredForObserver.put(state.entityId, Boolean.FALSE);
                continue;
            }

            boolean forceImmediate = false;
            if (previous == null) {
                desiredForObserver.put(state.entityId, Boolean.FALSE);
                forceImmediate = true;
            }

            submitTrace(observerState, state, cfg, forceImmediate);
        }

        // Clean up entities that moved out of tracking range or changed worlds.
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
            if (dSq >= hardHideSq && !isExemptFromHiding(observerState, state, cfg, serverTick)) {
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
            }
        }
    }

    private void submitTrace(ObserverState observerState, EntityState state,
                             CheatConfig cfg, boolean forceImmediate) {
        long key = pairKey(observerState.entityId, state.entityId);
        long now = System.nanoTime();

        if (!forceImmediate) {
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

        // Velocity peek lead (~150-200ms baseline + clamped latency compensation).
        int clampedPing = Math.min(observerState.pingMs, cfg.getPredictionMaxPingMs());
        double leadMs = Math.min(250.0D, cfg.getPeekLeadMs() + (clampedPing * 0.25D));
        double leadTicks = (leadMs / 50.0D) * cfg.getPredictionMultiplier();
        double maxPad = cfg.getPredictionMaxPadding();

        occlusion.submitRefresh(() -> {
            long startNanos = System.nanoTime();
            try {
                boolean visible = computeVisibility(observerState, state, leadTicks, maxPad);
                ConcurrentHashMap<Integer, Boolean> desiredForObserver = desired.get(observerId);
                if (desiredForObserver == null) {
                    return;
                }
                if (visible) {
                    // HIDDEN -> VISIBLE transitions apply immediately (0 tick debounce).
                    hiddenStreaks.remove(key);
                    desiredForObserver.put(targetId, Boolean.TRUE);
                } else {
                    Boolean current = desiredForObserver.get(targetId);
                    if (current == null || !current || debounceTicks <= 0) {
                        hiddenStreaks.remove(key);
                        desiredForObserver.put(targetId, Boolean.FALSE);
                    } else {
                        int streak = hiddenStreaks.merge(key, 1, Integer::sum);
                        if (streak >= debounceTicks) {
                            hiddenStreaks.remove(key);
                            desiredForObserver.put(targetId, Boolean.FALSE);
                        }
                    }
                }
            } finally {
                occlusion.recordScanDurationNanos(System.nanoTime() - startNanos);
                pendingTraces.remove(key);
            }
        });
    }

    /**
     * Pure raytrace computation usable on worker threads and in unit tests.
     */
    public boolean computeVisibility(ObserverState observer, EntityState target,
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
        boolean tryPredEye = obsSpeedSq > 0.0025D;
        double predEyeX = observer.eyeX;
        double predEyeY = observer.eyeY;
        double predEyeZ = observer.eyeZ;
        if (tryPredEye) {
            predEyeX += clamp(observer.vx * leadTicks, -maxPad, maxPad);
            predEyeY += clamp(observer.vy * leadTicks, -maxPad * 0.5D, maxPad * 0.5D);
            predEyeZ += clamp(observer.vz * leadTicks, -maxPad, maxPad);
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
        return v < min ? min : Math.min(v, max);
    }

    /* ------------------------------------------------------------------ */
    /* Cleanup & lifecycle                                                 */
    /* ------------------------------------------------------------------ */

    public void removeEntity(Entity entity) {
        if (entity != null) {
            removeEntityById(entity.getEntityId());
        }
    }

    public void removeEntityById(int entityId) {
        entities.remove(entityId);
        currentTickEntities.remove(entityId);
        metadataCache.remove(entityId);
        for (ConcurrentHashMap<Integer, Boolean> map : desired.values()) {
            map.remove(entityId);
        }
        for (ConcurrentHashMap<Integer, ClientState> map : clientStates.values()) {
            map.remove(entityId);
        }
    }

    public void removeObserver(UUID uuid) {
        if (uuid == null) {
            return;
        }
        observers.remove(uuid);
        exemptObservers.remove(uuid);
        desired.remove(uuid);
        clientStates.remove(uuid);
        combatTracker.remove(uuid);

        Integer obsEntityId = observerEntityIds.remove(uuid);
        if (obsEntityId != null) {
            int match = obsEntityId;
            lastTraceTime.keySet().removeIf(k -> ((int) (k >>> 32)) == match);
            pendingTraces.keySet().removeIf(k -> ((int) (k >>> 32)) == match);
            hiddenStreaks.keySet().removeIf(k -> ((int) (k >>> 32)) == match);
        }
    }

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
            for (Integer id : removedIds) {
                metadataCache.remove(id);
            }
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

        lastTraceTime.keySet().removeIf(k -> !entities.containsKey((int) (long) k));
        hiddenStreaks.keySet().removeIf(k -> !entities.containsKey((int) (long) k));
        combatTracker.prune(currentServerTick, configRef.get().getCombatGraceTicks());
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

    public boolean shouldTrack(EntityState state, CheatConfig cfg) {
        if (state == null || cfg == null) {
            return false;
        }
        if (state.player) {
            return cfg.isHidePlayers();
        }
        if (state.item) {
            return cfg.isHideItems();
        }
        if (state.armorStand) {
            return cfg.isHideArmorStands();
        }
        if (state.itemFrame) {
            return cfg.isHideItemFrames();
        }
        if (state.chestMinecart) {
            return cfg.isHideChestMinecarts();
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

    public Set<Integer> getHiddenEntityIdsFor(UUID observer) {
        ConcurrentHashMap<Integer, ClientState> states = clientStates.get(observer);
        if (states == null || states.isEmpty()) {
            return Set.of();
        }
        Set<Integer> hidden = new HashSet<>();
        for (Map.Entry<Integer, ClientState> entry : states.entrySet()) {
            if (entry.getValue() == ClientState.DESTROYED) {
                hidden.add(entry.getKey());
            }
        }
        return hidden;
    }

    public int getHiddenEntityPairCount() {
        int count = 0;
        for (ConcurrentHashMap<Integer, ClientState> map : clientStates.values()) {
            for (ClientState state : map.values()) {
                if (state == ClientState.DESTROYED) {
                    count++;
                }
            }
        }
        return count;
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

    /** Main thread only: O(1) lookup of live entity captured during the current tick. */
    public Entity getLiveEntity(int entityId) {
        return currentTickEntities.get(entityId);
    }

    /** Netty-safe container visibility check (7-point block DDA). */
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

        double vis = cfg.getMinHideDistance();
        if (distSq <= vis * vis) {
            return true;
        }
        double hid = cfg.getAlwaysHiddenDistance();
        if (distSq >= hid * hid) {
            return false;
        }
        return occlusion.isBlockVisible(obs.worldId, obs.eyeX, obs.eyeY, obs.eyeZ, blockX, blockY, blockZ);
    }

    /** Netty-safe visibility check for sound, world event, particle, and crack-animation packets. */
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
                VoxelDDA.floor(x), VoxelDDA.floor(y), VoxelDDA.floor(z), true);
    }

    public static double distanceSquared(ObserverState observer, EntityState target) {
        if (!observer.worldId.equals(target.worldId)) {
            return Double.MAX_VALUE;
        }
        double dx = observer.eyeX - target.centerX();
        double dy = observer.eyeY - target.centerY();
        double dz = observer.eyeZ - target.centerZ();
        return (dx * dx) + (dy * dy) + (dz * dz);
    }

    public static long pairKey(int observerEntityId, int targetEntityId) {
        return (((long) observerEntityId) << 32) | (targetEntityId & 0xFFFFFFFFL);
    }

    public CheatConfig getConfig() { return configRef.get(); }
    public OcclusionEngine getOcclusion() { return occlusion; }
    public WorldBlockCache getBlockCache() { return occlusion.getBlockCache(); }
    public VoxelDDA getVoxelDda() { return occlusion.getVoxelDda(); }
    public VisibilityCache getCache() { return cache; }
    public CombatTracker getCombatTracker() { return combatTracker; }
    public AdaptiveMsptThrottle getMsptThrottle() { return msptThrottle; }
    public EntityMetadataCache getMetadataCache() { return metadataCache; }
    public int getTrackedEntityCount() { return entities.size(); }
    public int getObserverCount() { return observers.size(); }
    public long getCurrentServerTick() { return currentServerTick; }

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
        combatTracker.clear();
        metadataCache.clear();
    }
}

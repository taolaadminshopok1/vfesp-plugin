package com.bakicode.antiespfreecam.config;

import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Central, hot-swappable immutable configuration for the Anti-ESP / Anti-Freecam engines.
 *
 * <p>All values are read once at enable / {@code /antiespfreecam reload} into final fields.
 * Netty threads must never call {@link #isExempt(Player)} directly; use the cached UUID set in
 * {@code VisibilityTracker} instead.</p>
 */
public final class CheatConfig {

    /* ------------------------------------------------------------------ */
    /* Anti-ESP                                                            */
    /* ------------------------------------------------------------------ */

    private final boolean espEnabled;
    private final boolean hidePlayers;
    private final boolean hideMobs;
    private final boolean hideItems; // [NEW] Hỗ trợ ẩn Item rơi (Item ESP)
    private final boolean hideContainers;
    private final boolean filterAudioParticles; // [NEW] Chặn rò rỉ âm thanh/world event/particle sau tường
    private final double audioAlwaysVisibleDistance; // [NEW] Khoảng cách gần vẫn cho nghe tiếng bước chân
    private final boolean filterChunkBlockEntities; // [NEW] Scrub NBT nhạy cảm của container trong MAP_CHUNK

    private final double alwaysVisibleDistance;
    private final double alwaysHiddenDistance;
    private final double distanceHysteresis; // [NEW] Vùng trễ khoảng cách chống flicker ở rìa 48m
    private final int hideDebounceTicks; // [NEW] Chờ N lần liên tiếp khuất mới ẩn (0ms khi hiện lại)
    private final int maxSectionCapturesPerTick; // [NEW] Giới hạn số section chụp mới mỗi tick (chống spike TNT)
    private final long snapshotStaleCleanupSeconds; // [NEW] Dọn chunk section không còn truy cập

    private final long cacheTtlMillis;
    private final int raytraceThreads;
    private final long minTraceIntervalMillis;
    private final long rearTraceIntervalMillis; // [NEW] Throttle raytrace mục tiêu phía sau lưng
    private final int predictionMaxPingMs; // [NEW] Giới hạn ping khi dự đoán (chống fake-lag exploit)
    private final double predictionMultiplier; // [NEW] Hệ số bù vận tốc chống pop-in PvP/Elytra/Pearl
    private final double predictionMaxPadding; // [NEW] Giới hạn nới hitbox dự đoán tối đa (blocks)

    private final boolean sendExplicitDestroy;
    private final int maxTrackedEntitiesPerObserver;

    /* ------------------------------------------------------------------ */
    /* Anti-Freecam                                                        */
    /* ------------------------------------------------------------------ */

    private final boolean freecamEnabled;
    private final double survivalReach;
    private final double creativeReach;
    private final double reachTolerance; // [NEW] Bù sai số lag nhỏ cho legitimate reach
    private final boolean cancelThroughWalls;
    private final boolean cancelOutOfReach;
    private final boolean flagOnViolation;
    private final int violationThreshold;
    private final long violationDecaySeconds; // [NEW] Giảm vi phạm theo thời gian
    private final boolean alertStaff;

    /* ------------------------------------------------------------------ */
    /* Exemptions                                                          */
    /* ------------------------------------------------------------------ */

    private final Set<UUID> exemptPlayers;
    private final Set<String> exemptPermissions;
    private final Set<String> blockedWorlds;

    private CheatConfig(Builder b) {
        this.espEnabled = b.espEnabled;
        this.hidePlayers = b.hidePlayers;
        this.hideMobs = b.hideMobs;
        this.hideItems = b.hideItems;
        this.hideContainers = b.hideContainers;
        this.filterAudioParticles = b.filterAudioParticles;
        this.audioAlwaysVisibleDistance = b.audioAlwaysVisibleDistance;
        this.filterChunkBlockEntities = b.filterChunkBlockEntities;

        this.alwaysVisibleDistance = b.alwaysVisibleDistance;
        this.alwaysHiddenDistance = b.alwaysHiddenDistance;
        this.distanceHysteresis = b.distanceHysteresis;
        this.hideDebounceTicks = b.hideDebounceTicks;
        this.maxSectionCapturesPerTick = b.maxSectionCapturesPerTick;
        this.snapshotStaleCleanupSeconds = b.snapshotStaleCleanupSeconds;

        this.cacheTtlMillis = b.cacheTtlMillis;
        this.raytraceThreads = b.raytraceThreads;
        this.minTraceIntervalMillis = b.minTraceIntervalMillis;
        this.rearTraceIntervalMillis = b.rearTraceIntervalMillis;
        this.predictionMaxPingMs = b.predictionMaxPingMs;
        this.predictionMultiplier = b.predictionMultiplier;
        this.predictionMaxPadding = b.predictionMaxPadding;

        this.sendExplicitDestroy = b.sendExplicitDestroy;
        this.maxTrackedEntitiesPerObserver = b.maxTrackedEntitiesPerObserver;

        this.freecamEnabled = b.freecamEnabled;
        this.survivalReach = b.survivalReach;
        this.creativeReach = b.creativeReach;
        this.reachTolerance = b.reachTolerance;
        this.cancelThroughWalls = b.cancelThroughWalls;
        this.cancelOutOfReach = b.cancelOutOfReach;
        this.flagOnViolation = b.flagOnViolation;
        this.violationThreshold = b.violationThreshold;
        this.violationDecaySeconds = b.violationDecaySeconds;
        this.alertStaff = b.alertStaff;

        // [FIX] Bọc unmodifiableSet để đảm bảo tuyệt đối immutable khi chia sẻ giữa nhiều luồng.
        this.exemptPlayers = Collections.unmodifiableSet(new HashSet<>(b.exemptPlayers));
        this.exemptPermissions = Collections.unmodifiableSet(new HashSet<>(b.exemptPermissions));
        this.blockedWorlds = Collections.unmodifiableSet(new HashSet<>(b.blockedWorlds));
    }

    public static CheatConfig load(FileConfiguration cfg) {
        Builder b = new Builder();

        b.espEnabled = cfg.getBoolean("esp.enabled", true);
        b.hidePlayers = cfg.getBoolean("esp.hide-players", true);
        b.hideMobs = cfg.getBoolean("esp.hide-mobs", true);
        b.hideItems = cfg.getBoolean("esp.hide-items", false);
        b.hideContainers = cfg.getBoolean("esp.hide-containers", true);
        b.filterAudioParticles = cfg.getBoolean("esp.filter-audio-particles", true);
        b.audioAlwaysVisibleDistance = Math.max(0.0D, cfg.getDouble("esp.audio-always-visible-distance", 6.0D));
        b.filterChunkBlockEntities = cfg.getBoolean("esp.filter-chunk-block-entities", true);

        b.alwaysVisibleDistance = Math.max(0.5D, cfg.getDouble("esp.always-visible-distance", 3.0D));
        b.alwaysHiddenDistance = Math.max(4.0D, cfg.getDouble("esp.always-hidden-distance", 48.0D));
        b.distanceHysteresis = Math.max(0.0D, cfg.getDouble("esp.distance-hysteresis", 2.0D));
        b.hideDebounceTicks = Math.max(0, Math.min(10, cfg.getInt("esp.hide-debounce-ticks", 2)));
        b.maxSectionCapturesPerTick = Math.max(4, Math.min(512, cfg.getInt("esp.max-section-captures-per-tick", 64)));
        b.snapshotStaleCleanupSeconds = Math.max(5L, cfg.getLong("esp.snapshot-stale-cleanup-seconds", 30L));

        b.cacheTtlMillis = Math.max(1L, cfg.getLong("esp.cache-ttl-millis", 100L));
        b.raytraceThreads = Math.max(1, Math.min(8, cfg.getInt("esp.raytrace-threads", 2)));
        b.minTraceIntervalMillis = Math.max(0L, cfg.getLong("esp.min-trace-interval-millis", 50L));
        b.rearTraceIntervalMillis = Math.max(b.minTraceIntervalMillis,
                cfg.getLong("esp.rear-trace-interval-millis", 150L));
        b.predictionMaxPingMs = Math.max(0, Math.min(400, cfg.getInt("esp.prediction-max-ping-ms", 200)));
        b.predictionMultiplier = Math.max(0.0D, Math.min(2.5D, cfg.getDouble("esp.prediction-multiplier", 1.0D)));
        b.predictionMaxPadding = Math.max(0.0D, Math.min(3.0D, cfg.getDouble("esp.prediction-max-padding", 1.5D)));

        b.sendExplicitDestroy = cfg.getBoolean("esp.send-explicit-destroy", true);
        b.maxTrackedEntitiesPerObserver = Math.max(16, cfg.getInt("esp.max-tracked-entities-per-observer", 512));

        b.freecamEnabled = cfg.getBoolean("freecam.enabled", true);
        b.survivalReach = Math.max(1.0D, cfg.getDouble("freecam.survival-reach", 4.5D));
        b.creativeReach = Math.max(1.0D, cfg.getDouble("freecam.creative-reach", 5.2D));
        b.reachTolerance = Math.max(0.0D, Math.min(1.5D, cfg.getDouble("freecam.reach-tolerance", 0.45D)));
        b.cancelThroughWalls = cfg.getBoolean("freecam.cancel-through-walls", true);
        b.cancelOutOfReach = cfg.getBoolean("freecam.cancel-out-of-reach", true);
        b.flagOnViolation = cfg.getBoolean("freecam.flag-on-violation", true);
        b.violationThreshold = Math.max(1, cfg.getInt("freecam.violation-threshold", 3));
        b.violationDecaySeconds = Math.max(5L, cfg.getLong("freecam.violation-decay-seconds", 30L));
        b.alertStaff = cfg.getBoolean("freecam.alert-staff", true);

        for (String raw : cfg.getStringList("exempt.players")) {
            UUID uuid = parseUuid(raw);
            if (uuid != null) {
                b.exemptPlayers.add(uuid);
            }
        }
        b.exemptPermissions.addAll(cfg.getStringList("exempt.permissions"));
        b.blockedWorlds.addAll(cfg.getStringList("exempt.blocked-worlds"));

        if (b.alwaysHiddenDistance <= b.alwaysVisibleDistance) {
            b.alwaysHiddenDistance = b.alwaysVisibleDistance + 1.0D;
        }
        return new CheatConfig(b);
    }

    private static UUID parseUuid(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        try {
            return UUID.fromString(trimmed);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    public boolean isEspEnabled() {
        return espEnabled;
    }

    public boolean isHidePlayers() {
        return hidePlayers;
    }

    public boolean isHideMobs() {
        return hideMobs;
    }

    public boolean isHideItems() {
        return hideItems;
    }

    public boolean isHideContainers() {
        return hideContainers;
    }

    public boolean isFilterAudioParticles() {
        return filterAudioParticles;
    }

    public double getAudioAlwaysVisibleDistance() {
        return audioAlwaysVisibleDistance;
    }

    public boolean isFilterChunkBlockEntities() {
        return filterChunkBlockEntities;
    }

    public double getAlwaysVisibleDistance() {
        return alwaysVisibleDistance;
    }

    public double getAlwaysHiddenDistance() {
        return alwaysHiddenDistance;
    }

    public double getDistanceHysteresis() {
        return distanceHysteresis;
    }

    public int getHideDebounceTicks() {
        return hideDebounceTicks;
    }

    public int getMaxSectionCapturesPerTick() {
        return maxSectionCapturesPerTick;
    }

    public long getSnapshotStaleCleanupSeconds() {
        return snapshotStaleCleanupSeconds;
    }

    public long getCacheTtlMillis() {
        return cacheTtlMillis;
    }

    public int getRaytraceThreads() {
        return raytraceThreads;
    }

    public long getMinTraceIntervalMillis() {
        return minTraceIntervalMillis;
    }

    public long getRearTraceIntervalMillis() {
        return rearTraceIntervalMillis;
    }

    public int getPredictionMaxPingMs() {
        return predictionMaxPingMs;
    }

    public double getPredictionMultiplier() {
        return predictionMultiplier;
    }

    public double getPredictionMaxPadding() {
        return predictionMaxPadding;
    }

    public boolean isSendExplicitDestroy() {
        return sendExplicitDestroy;
    }

    public int getMaxTrackedEntitiesPerObserver() {
        return maxTrackedEntitiesPerObserver;
    }

    public boolean isFreecamEnabled() {
        return freecamEnabled;
    }

    public double getSurvivalReach() {
        return survivalReach;
    }

    public double getCreativeReach() {
        return creativeReach;
    }

    public double getReachTolerance() {
        return reachTolerance;
    }

    public boolean isCancelThroughWalls() {
        return cancelThroughWalls;
    }

    public boolean isCancelOutOfReach() {
        return cancelOutOfReach;
    }

    public boolean isFlagOnViolation() {
        return flagOnViolation;
    }

    public int getViolationThreshold() {
        return violationThreshold;
    }

    public long getViolationDecaySeconds() {
        return violationDecaySeconds;
    }

    public boolean isAlertStaff() {
        return alertStaff;
    }

    public boolean isWorldBlocked(String worldName) {
        return worldName != null && blockedWorlds.contains(worldName);
    }

    /**
     * [THREAD-SAFETY] Chỉ được phép gọi trên Main Thread (hoặc Region Thread của Folia).
     * Các luồng Netty phải dùng {@code VisibilityTracker#isObserverExempt(UUID)}.
     */
    public boolean isExempt(Player player) {
        if (player == null) {
            return true;
        }
        if (exemptPlayers.contains(player.getUniqueId())) {
            return true;
        }
        for (String permission : exemptPermissions) {
            if (player.hasPermission(permission)) {
                return true;
            }
        }
        return player.getWorld() != null && blockedWorlds.contains(player.getWorld().getName());
    }

    private static final class Builder {
        private boolean espEnabled = true;
        private boolean hidePlayers = true;
        private boolean hideMobs = true;
        private boolean hideItems = false;
        private boolean hideContainers = true;
        private boolean filterAudioParticles = true;
        private double audioAlwaysVisibleDistance = 6.0D;
        private boolean filterChunkBlockEntities = true;

        private double alwaysVisibleDistance = 3.0D;
        private double alwaysHiddenDistance = 48.0D;
        private double distanceHysteresis = 2.0D;
        private int hideDebounceTicks = 2;
        private int maxSectionCapturesPerTick = 64;
        private long snapshotStaleCleanupSeconds = 30L;

        private long cacheTtlMillis = 100L;
        private int raytraceThreads = 2;
        private long minTraceIntervalMillis = 50L;
        private long rearTraceIntervalMillis = 150L;
        private int predictionMaxPingMs = 200;
        private double predictionMultiplier = 1.0D;
        private double predictionMaxPadding = 1.5D;

        private boolean sendExplicitDestroy = true;
        private int maxTrackedEntitiesPerObserver = 512;

        private boolean freecamEnabled = true;
        private double survivalReach = 4.5D;
        private double creativeReach = 5.2D;
        private double reachTolerance = 0.45D;
        private boolean cancelThroughWalls = true;
        private boolean cancelOutOfReach = true;
        private boolean flagOnViolation = true;
        private int violationThreshold = 3;
        private long violationDecaySeconds = 30L;
        private boolean alertStaff = true;

        private final Set<UUID> exemptPlayers = new HashSet<>();
        private final Set<String> exemptPermissions = new HashSet<>();
        private final Set<String> blockedWorlds = new HashSet<>();
    }
}

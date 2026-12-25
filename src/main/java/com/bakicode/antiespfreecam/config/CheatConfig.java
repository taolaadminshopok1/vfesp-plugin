package com.bakicode.antiespfreecam.config;

import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Immutable, hot-swappable v2.0.0 configuration for AntiESPFreecam.
 *
 * <p>All values are loaded once into final fields and published through an
 * {@code AtomicReference<CheatConfig>} so reloads and {@code /vfesp toggle <world>} apply
 * atomically across main, async worker, and Netty threads.</p>
 */
public final class CheatConfig {

    /* General */
    private final String language;

    /* Anti-ESP */
    private final boolean espEnabled;
    private final boolean hidePlayers;
    private final boolean hideMobs;
    private final boolean hideItems;
    private final boolean hideArmorStands;
    private final boolean hideItemFrames;
    private final boolean hideChestMinecarts;
    private final boolean hideContainers;
    private final boolean filterAudioParticles;
    private final double audioAlwaysVisibleDistance;
    private final boolean filterChunkBlockEntities;

    private final double minHideDistance;
    private final double alwaysHiddenDistance;
    private final double distanceHysteresis;
    private final long combatGraceTicks;
    private final int hideDebounceTicks;
    private final int maxSectionCapturesPerTick;
    private final long snapshotStaleCleanupSeconds;

    private final long cacheTtlMillis;
    private final int raytraceThreads;
    private final long minTraceIntervalMillis;
    private final long rearTraceIntervalMillis;
    private final int peekLeadMs;
    private final int predictionMaxPingMs;
    private final double predictionMultiplier;
    private final double predictionMaxPadding;

    private final boolean sendExplicitDestroy;
    private final int maxTrackedEntitiesPerObserver;

    /* Metadata Anti-ESP (opt-in) */
    private final boolean metadataSpoofEnabled;
    private final boolean metadataSpoofPlayersOnly;
    private final boolean spoofHealth;
    private final float spoofHealthValue;
    private final boolean spoofPotionParticles;
    private final boolean spoofArmorEnchantGlint;
    private final boolean spoofArmorDurability;

    /* Adaptive MSPT Throttle */
    private final boolean adaptiveMsptThrottle;
    private final double msptThreshold;
    private final double msptCriticalThreshold;
    private final int scanIntervalBaseTicks;
    private final int scanIntervalElevatedTicks;
    private final int scanIntervalCriticalTicks;

    /* Anti-Freecam */
    private final boolean freecamEnabled;
    private final double survivalReach;
    private final double creativeReach;
    private final double reachTolerance;
    private final boolean cancelThroughWalls;
    private final boolean cancelOutOfReach;
    private final boolean flagOnViolation;
    private final int violationThreshold;
    private final long violationDecaySeconds;
    private final boolean alertStaff;
    private final long alertCooldownMillis;
    private final boolean kickEnabled;
    private final int kickVlThreshold;

    /* Exemptions */
    private final Set<UUID> exemptPlayers;
    private final Set<String> exemptPermissions;
    private final Set<String> blockedWorlds;

    private CheatConfig(Builder b) {
        this.language = normalizeLanguage(b.language);

        this.espEnabled = b.espEnabled;
        this.hidePlayers = b.hidePlayers;
        this.hideMobs = b.hideMobs;
        this.hideItems = b.hideItems;
        this.hideArmorStands = b.hideArmorStands;
        this.hideItemFrames = b.hideItemFrames;
        this.hideChestMinecarts = b.hideChestMinecarts;
        this.hideContainers = b.hideContainers;
        this.filterAudioParticles = b.filterAudioParticles;
        this.audioAlwaysVisibleDistance = b.audioAlwaysVisibleDistance;
        this.filterChunkBlockEntities = b.filterChunkBlockEntities;

        this.minHideDistance = b.minHideDistance;
        this.alwaysHiddenDistance = Math.max(b.minHideDistance + 1.0D, b.alwaysHiddenDistance);
        this.distanceHysteresis = b.distanceHysteresis;
        this.combatGraceTicks = b.combatGraceTicks;
        this.hideDebounceTicks = b.hideDebounceTicks;
        this.maxSectionCapturesPerTick = b.maxSectionCapturesPerTick;
        this.snapshotStaleCleanupSeconds = b.snapshotStaleCleanupSeconds;

        this.cacheTtlMillis = b.cacheTtlMillis;
        this.raytraceThreads = b.raytraceThreads;
        this.minTraceIntervalMillis = b.minTraceIntervalMillis;
        this.rearTraceIntervalMillis = Math.max(b.minTraceIntervalMillis, b.rearTraceIntervalMillis);
        this.peekLeadMs = b.peekLeadMs;
        this.predictionMaxPingMs = b.predictionMaxPingMs;
        this.predictionMultiplier = b.predictionMultiplier;
        this.predictionMaxPadding = b.predictionMaxPadding;

        this.sendExplicitDestroy = b.sendExplicitDestroy;
        this.maxTrackedEntitiesPerObserver = b.maxTrackedEntitiesPerObserver;

        this.metadataSpoofEnabled = b.metadataSpoofEnabled;
        this.metadataSpoofPlayersOnly = b.metadataSpoofPlayersOnly;
        this.spoofHealth = b.spoofHealth;
        this.spoofHealthValue = b.spoofHealthValue;
        this.spoofPotionParticles = b.spoofPotionParticles;
        this.spoofArmorEnchantGlint = b.spoofArmorEnchantGlint;
        this.spoofArmorDurability = b.spoofArmorDurability;

        this.adaptiveMsptThrottle = b.adaptiveMsptThrottle;
        this.msptThreshold = b.msptThreshold;
        this.msptCriticalThreshold = Math.max(b.msptThreshold + 1.0D, b.msptCriticalThreshold);
        this.scanIntervalBaseTicks = Math.max(1, b.scanIntervalBaseTicks);
        this.scanIntervalElevatedTicks = Math.max(this.scanIntervalBaseTicks, b.scanIntervalElevatedTicks);
        this.scanIntervalCriticalTicks = Math.max(this.scanIntervalElevatedTicks, b.scanIntervalCriticalTicks);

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
        this.alertCooldownMillis = b.alertCooldownMillis;
        this.kickEnabled = b.kickEnabled;
        this.kickVlThreshold = Math.max(1, b.kickVlThreshold);

        this.exemptPlayers = Collections.unmodifiableSet(new HashSet<>(b.exemptPlayers));
        this.exemptPermissions = Collections.unmodifiableSet(new HashSet<>(b.exemptPermissions));
        this.blockedWorlds = Collections.unmodifiableSet(new HashSet<>(b.blockedWorlds));
    }

    public static Builder builder() {
        return new Builder();
    }

    public static CheatConfig defaults() {
        return new Builder().build();
    }

    public static CheatConfig load(FileConfiguration cfg) {
        Builder b = new Builder();

        b.language = cfg.getString("language", "en");

        b.espEnabled = cfg.getBoolean("esp.enabled", true);
        b.hidePlayers = cfg.getBoolean("esp.hide-players", true);
        b.hideMobs = cfg.getBoolean("esp.hide-mobs", true);
        b.hideItems = cfg.getBoolean("esp.hide-items", false);
        b.hideArmorStands = cfg.getBoolean("esp.hide-armor-stands", true);
        b.hideItemFrames = cfg.getBoolean("esp.hide-item-frames", true);
        b.hideChestMinecarts = cfg.getBoolean("esp.hide-chest-minecarts", true);
        b.hideContainers = cfg.getBoolean("esp.hide-containers", true);
        b.filterAudioParticles = cfg.getBoolean("esp.filter-audio-particles", true);
        b.audioAlwaysVisibleDistance = Math.max(0.0D, cfg.getDouble("esp.audio-always-visible-distance", 6.0D));
        b.filterChunkBlockEntities = cfg.getBoolean("esp.filter-chunk-block-entities", true);

        double rawMinHide = cfg.contains("esp.min-hide-distance")
                ? cfg.getDouble("esp.min-hide-distance", 8.0D)
                : cfg.getDouble("esp.always-visible-distance", 8.0D);
        b.minHideDistance = Math.max(0.5D, rawMinHide);
        b.alwaysHiddenDistance = Math.max(4.0D, cfg.getDouble("esp.always-hidden-distance", 48.0D));
        b.distanceHysteresis = Math.max(0.0D, cfg.getDouble("esp.distance-hysteresis", 2.0D));
        b.combatGraceTicks = Math.max(0L, cfg.getLong("esp.combat-grace-ticks", 100L));
        b.hideDebounceTicks = Math.max(0, Math.min(10, cfg.getInt("esp.hide-debounce-ticks", 2)));
        b.maxSectionCapturesPerTick = Math.max(4, Math.min(512, cfg.getInt("esp.max-section-captures-per-tick", 64)));
        b.snapshotStaleCleanupSeconds = Math.max(5L, cfg.getLong("esp.snapshot-stale-cleanup-seconds", 30L));

        b.cacheTtlMillis = Math.max(1L, cfg.getLong("esp.cache-ttl-millis", 100L));
        b.raytraceThreads = Math.max(1, Math.min(8, cfg.getInt("esp.raytrace-threads", 2)));
        b.minTraceIntervalMillis = Math.max(0L, cfg.getLong("esp.min-trace-interval-millis", 50L));
        b.rearTraceIntervalMillis = Math.max(b.minTraceIntervalMillis,
                cfg.getLong("esp.rear-trace-interval-millis", 150L));
        b.peekLeadMs = Math.max(0, Math.min(300, cfg.getInt("esp.peek-lead-ms", 175)));
        b.predictionMaxPingMs = Math.max(0, Math.min(400, cfg.getInt("esp.prediction-max-ping-ms", 200)));
        b.predictionMultiplier = Math.max(0.0D, Math.min(2.5D, cfg.getDouble("esp.prediction-multiplier", 1.0D)));
        b.predictionMaxPadding = Math.max(0.0D, Math.min(3.0D, cfg.getDouble("esp.prediction-max-padding", 1.5D)));

        b.sendExplicitDestroy = cfg.getBoolean("esp.send-explicit-destroy", true);
        b.maxTrackedEntitiesPerObserver = Math.max(16, cfg.getInt("esp.max-tracked-entities-per-observer", 512));

        b.metadataSpoofEnabled = cfg.getBoolean("esp.metadata-spoof.enabled", false);
        b.metadataSpoofPlayersOnly = cfg.getBoolean("esp.metadata-spoof.players-only", true);
        b.spoofHealth = cfg.getBoolean("esp.metadata-spoof.spoof-health", true);
        b.spoofHealthValue = (float) Math.max(1.0D, cfg.getDouble("esp.metadata-spoof.spoof-health-value", 20.0D));
        b.spoofPotionParticles = cfg.getBoolean("esp.metadata-spoof.spoof-potion-particles", true);
        b.spoofArmorEnchantGlint = cfg.getBoolean("esp.metadata-spoof.spoof-armor-enchant-glint", false);
        b.spoofArmorDurability = cfg.getBoolean("esp.metadata-spoof.spoof-armor-durability", false);

        b.adaptiveMsptThrottle = cfg.getBoolean("performance.adaptive-mspt-throttle", true);
        b.msptThreshold = Math.max(10.0D, cfg.getDouble("performance.mspt-threshold", 42.0D));
        b.msptCriticalThreshold = Math.max(b.msptThreshold + 1.0D,
                cfg.getDouble("performance.mspt-critical-threshold", 48.0D));
        b.scanIntervalBaseTicks = Math.max(1, cfg.getInt("performance.scan-interval-base-ticks", 2));
        b.scanIntervalElevatedTicks = Math.max(b.scanIntervalBaseTicks,
                cfg.getInt("performance.scan-interval-elevated-ticks", 4));
        b.scanIntervalCriticalTicks = Math.max(b.scanIntervalElevatedTicks,
                cfg.getInt("performance.scan-interval-critical-ticks", 8));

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
        b.alertCooldownMillis = Math.max(250L, cfg.getLong("freecam.alert-cooldown-millis", 2000L));
        b.kickEnabled = cfg.getBoolean("freecam.kick-enabled", false);
        b.kickVlThreshold = Math.max(1, cfg.getInt("freecam.kick-vl-threshold", 10));

        for (String raw : cfg.getStringList("exempt.players")) {
            UUID uuid = parseUuid(raw);
            if (uuid != null) {
                b.exemptPlayers.add(uuid);
            }
        }
        List<String> perms = cfg.getStringList("exempt.permissions");
        if (perms.isEmpty()) {
            b.exemptPermissions.add("vfesp.bypass");
            b.exemptPermissions.add("antiespfreecam.bypass");
        } else {
            b.exemptPermissions.addAll(perms);
        }
        b.blockedWorlds.addAll(cfg.getStringList("exempt.blocked-worlds"));

        return b.build();
    }

    /**
     * Returns a new immutable copy with {@code worldName} toggled in {@code exempt.blocked-worlds}.
     */
    public CheatConfig withWorldToggled(String worldName) {
        if (worldName == null || worldName.isBlank()) {
            return this;
        }
        Builder b = toBuilder();
        if (b.blockedWorlds.contains(worldName)) {
            b.blockedWorlds.remove(worldName);
        } else {
            b.blockedWorlds.add(worldName);
        }
        return b.build();
    }

    public Builder toBuilder() {
        Builder b = new Builder();
        b.language = this.language;
        b.espEnabled = this.espEnabled;
        b.hidePlayers = this.hidePlayers;
        b.hideMobs = this.hideMobs;
        b.hideItems = this.hideItems;
        b.hideArmorStands = this.hideArmorStands;
        b.hideItemFrames = this.hideItemFrames;
        b.hideChestMinecarts = this.hideChestMinecarts;
        b.hideContainers = this.hideContainers;
        b.filterAudioParticles = this.filterAudioParticles;
        b.audioAlwaysVisibleDistance = this.audioAlwaysVisibleDistance;
        b.filterChunkBlockEntities = this.filterChunkBlockEntities;
        b.minHideDistance = this.minHideDistance;
        b.alwaysHiddenDistance = this.alwaysHiddenDistance;
        b.distanceHysteresis = this.distanceHysteresis;
        b.combatGraceTicks = this.combatGraceTicks;
        b.hideDebounceTicks = this.hideDebounceTicks;
        b.maxSectionCapturesPerTick = this.maxSectionCapturesPerTick;
        b.snapshotStaleCleanupSeconds = this.snapshotStaleCleanupSeconds;
        b.cacheTtlMillis = this.cacheTtlMillis;
        b.raytraceThreads = this.raytraceThreads;
        b.minTraceIntervalMillis = this.minTraceIntervalMillis;
        b.rearTraceIntervalMillis = this.rearTraceIntervalMillis;
        b.peekLeadMs = this.peekLeadMs;
        b.predictionMaxPingMs = this.predictionMaxPingMs;
        b.predictionMultiplier = this.predictionMultiplier;
        b.predictionMaxPadding = this.predictionMaxPadding;
        b.sendExplicitDestroy = this.sendExplicitDestroy;
        b.maxTrackedEntitiesPerObserver = this.maxTrackedEntitiesPerObserver;
        b.metadataSpoofEnabled = this.metadataSpoofEnabled;
        b.metadataSpoofPlayersOnly = this.metadataSpoofPlayersOnly;
        b.spoofHealth = this.spoofHealth;
        b.spoofHealthValue = this.spoofHealthValue;
        b.spoofPotionParticles = this.spoofPotionParticles;
        b.spoofArmorEnchantGlint = this.spoofArmorEnchantGlint;
        b.spoofArmorDurability = this.spoofArmorDurability;
        b.adaptiveMsptThrottle = this.adaptiveMsptThrottle;
        b.msptThreshold = this.msptThreshold;
        b.msptCriticalThreshold = this.msptCriticalThreshold;
        b.scanIntervalBaseTicks = this.scanIntervalBaseTicks;
        b.scanIntervalElevatedTicks = this.scanIntervalElevatedTicks;
        b.scanIntervalCriticalTicks = this.scanIntervalCriticalTicks;
        b.freecamEnabled = this.freecamEnabled;
        b.survivalReach = this.survivalReach;
        b.creativeReach = this.creativeReach;
        b.reachTolerance = this.reachTolerance;
        b.cancelThroughWalls = this.cancelThroughWalls;
        b.cancelOutOfReach = this.cancelOutOfReach;
        b.flagOnViolation = this.flagOnViolation;
        b.violationThreshold = this.violationThreshold;
        b.violationDecaySeconds = this.violationDecaySeconds;
        b.alertStaff = this.alertStaff;
        b.alertCooldownMillis = this.alertCooldownMillis;
        b.kickEnabled = this.kickEnabled;
        b.kickVlThreshold = this.kickVlThreshold;
        b.exemptPlayers.addAll(this.exemptPlayers);
        b.exemptPermissions.addAll(this.exemptPermissions);
        b.blockedWorlds.addAll(this.blockedWorlds);
        return b;
    }

    private static String normalizeLanguage(String lang) {
        if (lang == null) {
            return "en";
        }
        String lower = lang.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("vi") ? "vi" : "en";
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

    public String getLanguage() { return language; }

    public boolean isEspEnabled() { return espEnabled; }
    public boolean isHidePlayers() { return hidePlayers; }
    public boolean isHideMobs() { return hideMobs; }
    public boolean isHideItems() { return hideItems; }
    public boolean isHideArmorStands() { return hideArmorStands; }
    public boolean isHideItemFrames() { return hideItemFrames; }
    public boolean isHideChestMinecarts() { return hideChestMinecarts; }
    public boolean isHideContainers() { return hideContainers; }
    public boolean isFilterAudioParticles() { return filterAudioParticles; }
    public double getAudioAlwaysVisibleDistance() { return audioAlwaysVisibleDistance; }
    public boolean isFilterChunkBlockEntities() { return filterChunkBlockEntities; }

    public double getMinHideDistance() { return minHideDistance; }
    public double getAlwaysVisibleDistance() { return minHideDistance; }
    public double getAlwaysHiddenDistance() { return alwaysHiddenDistance; }
    public double getDistanceHysteresis() { return distanceHysteresis; }
    public long getCombatGraceTicks() { return combatGraceTicks; }
    public int getHideDebounceTicks() { return hideDebounceTicks; }
    public int getMaxSectionCapturesPerTick() { return maxSectionCapturesPerTick; }
    public long getSnapshotStaleCleanupSeconds() { return snapshotStaleCleanupSeconds; }

    public long getCacheTtlMillis() { return cacheTtlMillis; }
    public int getRaytraceThreads() { return raytraceThreads; }
    public long getMinTraceIntervalMillis() { return minTraceIntervalMillis; }
    public long getRearTraceIntervalMillis() { return rearTraceIntervalMillis; }
    public int getPeekLeadMs() { return peekLeadMs; }
    public int getPredictionMaxPingMs() { return predictionMaxPingMs; }
    public double getPredictionMultiplier() { return predictionMultiplier; }
    public double getPredictionMaxPadding() { return predictionMaxPadding; }

    public boolean isSendExplicitDestroy() { return sendExplicitDestroy; }
    public int getMaxTrackedEntitiesPerObserver() { return maxTrackedEntitiesPerObserver; }

    public boolean isMetadataSpoofEnabled() { return metadataSpoofEnabled; }
    public boolean isMetadataSpoofPlayersOnly() { return metadataSpoofPlayersOnly; }
    public boolean isSpoofHealth() { return spoofHealth; }
    public float getSpoofHealthValue() { return spoofHealthValue; }
    public boolean isSpoofPotionParticles() { return spoofPotionParticles; }
    public boolean isSpoofArmorEnchantGlint() { return spoofArmorEnchantGlint; }
    public boolean isSpoofArmorDurability() { return spoofArmorDurability; }

    public boolean isAdaptiveMsptThrottle() { return adaptiveMsptThrottle; }
    public double getMsptThreshold() { return msptThreshold; }
    public double getMsptCriticalThreshold() { return msptCriticalThreshold; }
    public int getScanIntervalBaseTicks() { return scanIntervalBaseTicks; }
    public int getScanIntervalElevatedTicks() { return scanIntervalElevatedTicks; }
    public int getScanIntervalCriticalTicks() { return scanIntervalCriticalTicks; }

    public boolean isFreecamEnabled() { return freecamEnabled; }
    public double getSurvivalReach() { return survivalReach; }
    public double getCreativeReach() { return creativeReach; }
    public double getReachTolerance() { return reachTolerance; }
    public boolean isCancelThroughWalls() { return cancelThroughWalls; }
    public boolean isCancelOutOfReach() { return cancelOutOfReach; }
    public boolean isFlagOnViolation() { return flagOnViolation; }
    public int getViolationThreshold() { return violationThreshold; }
    public long getViolationDecaySeconds() { return violationDecaySeconds; }
    public boolean isAlertStaff() { return alertStaff; }
    public long getAlertCooldownMillis() { return alertCooldownMillis; }
    public boolean isKickEnabled() { return kickEnabled; }
    public int getKickVlThreshold() { return kickVlThreshold; }

    public Set<String> getBlockedWorlds() { return blockedWorlds; }
    public List<String> getBlockedWorldList() { return new ArrayList<>(blockedWorlds); }

    public boolean isWorldBlocked(String worldName) {
        return worldName != null && blockedWorlds.contains(worldName);
    }

    /**
     * Main-thread-only player exemption check. Netty threads must query
     * {@code VisibilityTracker#isObserverExempt(UUID)}.
     */
    public boolean isExempt(Player player) {
        if (player == null) {
            return true;
        }
        if (exemptPlayers.contains(player.getUniqueId())) {
            return true;
        }
        if (player.hasPermission("vfesp.bypass")) {
            return true;
        }
        for (String permission : exemptPermissions) {
            if (player.hasPermission(permission)) {
                return true;
            }
        }
        return player.getWorld() != null && blockedWorlds.contains(player.getWorld().getName());
    }

    public static final class Builder {
        private String language = "en";

        private boolean espEnabled = true;
        private boolean hidePlayers = true;
        private boolean hideMobs = true;
        private boolean hideItems = false;
        private boolean hideArmorStands = true;
        private boolean hideItemFrames = true;
        private boolean hideChestMinecarts = true;
        private boolean hideContainers = true;
        private boolean filterAudioParticles = true;
        private double audioAlwaysVisibleDistance = 6.0D;
        private boolean filterChunkBlockEntities = true;

        private double minHideDistance = 8.0D;
        private double alwaysHiddenDistance = 48.0D;
        private double distanceHysteresis = 2.0D;
        private long combatGraceTicks = 100L;
        private int hideDebounceTicks = 2;
        private int maxSectionCapturesPerTick = 64;
        private long snapshotStaleCleanupSeconds = 30L;

        private long cacheTtlMillis = 100L;
        private int raytraceThreads = 2;
        private long minTraceIntervalMillis = 50L;
        private long rearTraceIntervalMillis = 150L;
        private int peekLeadMs = 175;
        private int predictionMaxPingMs = 200;
        private double predictionMultiplier = 1.0D;
        private double predictionMaxPadding = 1.5D;

        private boolean sendExplicitDestroy = true;
        private int maxTrackedEntitiesPerObserver = 512;

        private boolean metadataSpoofEnabled = false;
        private boolean metadataSpoofPlayersOnly = true;
        private boolean spoofHealth = true;
        private float spoofHealthValue = 20.0F;
        private boolean spoofPotionParticles = true;
        private boolean spoofArmorEnchantGlint = false;
        private boolean spoofArmorDurability = false;

        private boolean adaptiveMsptThrottle = true;
        private double msptThreshold = 42.0D;
        private double msptCriticalThreshold = 48.0D;
        private int scanIntervalBaseTicks = 2;
        private int scanIntervalElevatedTicks = 4;
        private int scanIntervalCriticalTicks = 8;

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
        private long alertCooldownMillis = 2000L;
        private boolean kickEnabled = false;
        private int kickVlThreshold = 10;

        private final Set<UUID> exemptPlayers = new HashSet<>();
        private final Set<String> exemptPermissions = new HashSet<>();
        private final Set<String> blockedWorlds = new HashSet<>();

        public Builder language(String v) { this.language = v; return this; }
        public Builder espEnabled(boolean v) { this.espEnabled = v; return this; }
        public Builder hidePlayers(boolean v) { this.hidePlayers = v; return this; }
        public Builder hideMobs(boolean v) { this.hideMobs = v; return this; }
        public Builder hideItems(boolean v) { this.hideItems = v; return this; }
        public Builder hideArmorStands(boolean v) { this.hideArmorStands = v; return this; }
        public Builder hideItemFrames(boolean v) { this.hideItemFrames = v; return this; }
        public Builder hideChestMinecarts(boolean v) { this.hideChestMinecarts = v; return this; }
        public Builder hideContainers(boolean v) { this.hideContainers = v; return this; }
        public Builder minHideDistance(double v) { this.minHideDistance = v; return this; }
        public Builder alwaysHiddenDistance(double v) { this.alwaysHiddenDistance = v; return this; }
        public Builder combatGraceTicks(long v) { this.combatGraceTicks = v; return this; }
        public Builder peekLeadMs(int v) { this.peekLeadMs = v; return this; }
        public Builder metadataSpoofEnabled(boolean v) { this.metadataSpoofEnabled = v; return this; }
        public Builder metadataSpoofPlayersOnly(boolean v) { this.metadataSpoofPlayersOnly = v; return this; }
        public Builder spoofHealth(boolean v) { this.spoofHealth = v; return this; }
        public Builder spoofHealthValue(float v) { this.spoofHealthValue = v; return this; }
        public Builder spoofPotionParticles(boolean v) { this.spoofPotionParticles = v; return this; }
        public Builder spoofArmorEnchantGlint(boolean v) { this.spoofArmorEnchantGlint = v; return this; }
        public Builder spoofArmorDurability(boolean v) { this.spoofArmorDurability = v; return this; }
        public Builder adaptiveMsptThrottle(boolean v) { this.adaptiveMsptThrottle = v; return this; }
        public Builder msptThreshold(double v) { this.msptThreshold = v; return this; }
        public Builder msptCriticalThreshold(double v) { this.msptCriticalThreshold = v; return this; }
        public Builder freecamEnabled(boolean v) { this.freecamEnabled = v; return this; }
        public Builder survivalReach(double v) { this.survivalReach = v; return this; }
        public Builder creativeReach(double v) { this.creativeReach = v; return this; }
        public Builder reachTolerance(double v) { this.reachTolerance = v; return this; }
        public Builder cancelThroughWalls(boolean v) { this.cancelThroughWalls = v; return this; }
        public Builder cancelOutOfReach(boolean v) { this.cancelOutOfReach = v; return this; }
        public Builder flagOnViolation(boolean v) { this.flagOnViolation = v; return this; }
        public Builder violationThreshold(int v) { this.violationThreshold = v; return this; }
        public Builder violationDecaySeconds(long v) { this.violationDecaySeconds = v; return this; }
        public Builder alertStaff(boolean v) { this.alertStaff = v; return this; }
        public Builder alertCooldownMillis(long v) { this.alertCooldownMillis = v; return this; }
        public Builder kickEnabled(boolean v) { this.kickEnabled = v; return this; }
        public Builder kickVlThreshold(int v) { this.kickVlThreshold = v; return this; }
        public Builder blockWorld(String world) { if (world != null) this.blockedWorlds.add(world); return this; }

        public CheatConfig build() {
            return new CheatConfig(this);
        }
    }
}

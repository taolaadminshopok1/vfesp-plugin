package com.bakicode.antiespfreecam.freecam;

import com.bakicode.antiespfreecam.config.CheatConfig;
import com.bakicode.antiespfreecam.esp.VisibilityTracker;

import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Netty-safe server-authoritative reach validator for Anti-Freecam using cached Minecraft 1.21
 * {@code BLOCK_INTERACTION_RANGE} and {@code ENTITY_INTERACTION_RANGE} attributes.
 */
public final class FreecamReachCheck {

    private final AtomicReference<CheatConfig> configRef;
    private final FreecamAlertManager alertManager;

    public FreecamReachCheck(AtomicReference<CheatConfig> configRef, FreecamAlertManager alertManager) {
        this.configRef = configRef;
        this.alertManager = alertManager;
    }

    public boolean checkBlock(VisibilityTracker.ObserverState observer, int blockX, int blockY, int blockZ) {
        CheatConfig cfg = configRef.get();
        if (!cfg.isFreecamEnabled() || observer == null || observer.exempt) {
            return true;
        }

        double distance = distanceToAabb(
                observer.eyeX, observer.eyeY, observer.eyeZ,
                blockX, blockY, blockZ,
                blockX + 1.0D, blockY + 1.0D, blockZ + 1.0D);
        double maxReach = observer.blockReach + cfg.getReachTolerance();

        if (distance <= maxReach) {
            return true;
        }
        String detail = String.format(Locale.ROOT, "dist=%.2f > max=%.2f", distance, maxReach);
        alertManager.recordViolation(observer.uuid, observer.name, "Freecam Reach (block)", detail, cfg);
        return !cfg.isCancelOutOfReach();
    }

    public boolean checkEntity(VisibilityTracker.ObserverState observer, VisibilityTracker.EntityState target) {
        CheatConfig cfg = configRef.get();
        if (!cfg.isFreecamEnabled() || observer == null || target == null || observer.exempt) {
            return true;
        }
        if (!observer.worldId.equals(target.worldId)) {
            alertManager.recordViolation(observer.uuid, observer.name, "Freecam Reach (cross-world)", "world mismatch", cfg);
            return !cfg.isCancelOutOfReach();
        }

        double distance = distanceToAabb(
                observer.eyeX, observer.eyeY, observer.eyeZ,
                target.minX, target.minY, target.minZ,
                target.maxX, target.maxY, target.maxZ);
        double maxReach = observer.entityReach + cfg.getReachTolerance();

        if (distance <= maxReach) {
            return true;
        }
        String detail = String.format(Locale.ROOT, "dist=%.2f > max=%.2f", distance, maxReach);
        alertManager.recordViolation(observer.uuid, observer.name, "Freecam Reach (entity)", detail, cfg);
        return !cfg.isCancelOutOfReach();
    }

    public static double distanceToAabb(double x, double y, double z,
                                        double minX, double minY, double minZ,
                                        double maxX, double maxY, double maxZ) {
        double dx = Math.max(Math.max(minX - x, 0.0D), x - maxX);
        double dy = Math.max(Math.max(minY - y, 0.0D), y - maxY);
        double dz = Math.max(Math.max(minZ - z, 0.0D), z - maxZ);
        return Math.sqrt((dx * dx) + (dy * dy) + (dz * dz));
    }

    public int getViolationCount(UUID uuid) {
        return alertManager.getViolationCount(uuid);
    }

    public void clearViolations(UUID uuid) {
        alertManager.clear(uuid);
    }

    public void pruneStale() {
        alertManager.pruneStale();
    }
}

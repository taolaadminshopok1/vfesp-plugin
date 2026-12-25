package com.bakicode.antiespfreecam.freecam;

import com.bakicode.antiespfreecam.config.CheatConfig;
import com.bakicode.antiespfreecam.esp.OcclusionEngine;
import com.bakicode.antiespfreecam.esp.VisibilityTracker;
import com.bakicode.antiespfreecam.esp.VoxelDDA;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Netty-safe Freecam wall-phasing validator using cached {@link VoxelDDA} occlusion.
 *
 * <p>Validates container opens (chest/barrel/shulker/furnace/button/lever), block breaks,
 * block placements, and entity interactions strictly from the authoritative server-side
 * player eye position without touching Bukkit world APIs.</p>
 */
public final class FreecamLineOfSightCheck {

    private final AtomicReference<CheatConfig> configRef;
    private final VoxelDDA voxelDda;
    private final FreecamAlertManager alertManager;

    public FreecamLineOfSightCheck(AtomicReference<CheatConfig> configRef,
                                   OcclusionEngine occlusion,
                                   FreecamAlertManager alertManager) {
        this(configRef, occlusion.getVoxelDda(), alertManager);
    }

    public FreecamLineOfSightCheck(AtomicReference<CheatConfig> configRef,
                                   VoxelDDA voxelDda,
                                   FreecamAlertManager alertManager) {
        this.configRef = configRef;
        this.voxelDda = voxelDda;
        this.alertManager = alertManager;
    }

    public boolean checkBlock(VisibilityTracker.ObserverState observer, int blockX, int blockY, int blockZ) {
        CheatConfig cfg = configRef.get();
        if (!cfg.isFreecamEnabled() || !cfg.isCancelThroughWalls() || observer == null || observer.exempt) {
            return true;
        }
        if (voxelDda.isBlockVisible(observer.worldId, observer.eyeX, observer.eyeY, observer.eyeZ,
                blockX, blockY, blockZ)) {
            return true;
        }
        String detail = "block=" + blockX + "," + blockY + "," + blockZ;
        alertManager.recordViolation(observer.uuid, observer.name, "Freecam Wall-Interact (block)", detail, cfg);
        return false;
    }

    public boolean checkEntity(VisibilityTracker.ObserverState observer, VisibilityTracker.EntityState target) {
        CheatConfig cfg = configRef.get();
        if (!cfg.isFreecamEnabled() || !cfg.isCancelThroughWalls()
                || observer == null || target == null || observer.exempt) {
            return true;
        }
        if (!observer.worldId.equals(target.worldId)) {
            alertManager.recordViolation(observer.uuid, observer.name, "Freecam Wall-Interact (cross-world)",
                    "world mismatch", cfg);
            return false;
        }

        double ex = observer.eyeX;
        double ey = observer.eyeY;
        double ez = observer.eyeZ;
        double cx = target.centerX();
        double cy = target.centerY();
        double cz = target.centerZ();

        double nearX = clamp(ex, target.minX, target.maxX);
        double nearY = clamp(ey, target.minY, target.maxY);
        double nearZ = clamp(ez, target.minZ, target.maxZ);

        if (rayClear(observer.worldId, ex, ey, ez, nearX, nearY, nearZ)
                || rayClear(observer.worldId, ex, ey, ez, cx, cy, cz)
                || rayClear(observer.worldId, ex, ey, ez, cx, target.headY, cz)
                || rayClear(observer.worldId, ex, ey, ez, cx, target.minY + 0.1D, cz)) {
            return true;
        }

        String detail = "entityId=" + target.entityId;
        alertManager.recordViolation(observer.uuid, observer.name, "Freecam Wall-Interact (entity)", detail, cfg);
        return false;
    }

    private boolean rayClear(UUID worldId, double fx, double fy, double fz,
                             double tx, double ty, double tz) {
        return voxelDda.isRayClear(worldId, fx, fy, fz, tx, ty, tz,
                VoxelDDA.floor(tx), VoxelDDA.floor(ty), VoxelDDA.floor(tz), true);
    }

    private static double clamp(double val, double min, double max) {
        return val < min ? min : Math.min(val, max);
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

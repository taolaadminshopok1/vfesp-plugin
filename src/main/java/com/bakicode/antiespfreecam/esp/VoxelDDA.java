package com.bakicode.antiespfreecam.esp;

import com.bakicode.antiespfreecam.util.BoundingBoxSampler;
import org.bukkit.entity.Pose;

import java.util.UUID;
import java.util.concurrent.atomic.LongAdder;

/**
 * Zero-GC multi-point Amanatides-Woo 3D voxel DDA raytracer operating strictly against
 * {@link WorldBlockCache}.
 *
 * <p>Supports exact Minecraft 1.21 player pose eye heights, multi-point AABB occlusion
 * (corners + center + eye/feet + silhouette shoulders), and wall-safe velocity peek lead
 * (~150-200ms) so legitimate corner peeks never suffer visible pop-in.</p>
 */
public final class VoxelDDA {

    /** Exact Minecraft 1.21 eye heights by entity pose (unscaled). */
    public static final double EYE_HEIGHT_STANDING = 1.62D;
    public static final double EYE_HEIGHT_SNEAKING = 1.27D;
    public static final double EYE_HEIGHT_SWIMMING = 0.40D;
    public static final double EYE_HEIGHT_SLEEPING = 0.20D;

    private final WorldBlockCache blockCache;
    private final LongAdder raycastCounter = new LongAdder();

    public VoxelDDA(WorldBlockCache blockCache) {
        this.blockCache = blockCache;
    }

    /**
     * Returns the exact Minecraft 1.21 eye height for the given {@link Pose}.
     */
    public static double eyeHeightForPose(Pose pose) {
        if (pose == null) {
            return EYE_HEIGHT_STANDING;
        }
        return switch (pose) {
            case SNEAKING -> EYE_HEIGHT_SNEAKING;
            case SWIMMING, FALL_FLYING, SPIN_ATTACK -> EYE_HEIGHT_SWIMMING;
            case SLEEPING -> EYE_HEIGHT_SLEEPING;
            default -> EYE_HEIGHT_STANDING;
        };
    }

    /**
     * Returns the exact Minecraft 1.21 eye height scaled by the entity's {@code SCALE} attribute.
     */
    public static double eyeHeightForPose(Pose pose, double scale) {
        double safeScale = (Double.isFinite(scale) && scale > 0.0D) ? scale : 1.0D;
        return eyeHeightForPose(pose) * safeScale;
    }

    /**
     * Multi-point raytrace from the observer eye to the target AABB sample points, with optional
     * velocity-based peek lead on both observer and target (anti-pop-in).
     *
     * <p>Predicted eye/target coordinates are only evaluated if the segment from the real position
     * to the predicted position is unobstructed, preventing cheaters from sprinting into a solid
     * wall to see through it.</p>
     */
    public boolean traceEntity(UUID worldId,
                               double eyeX, double eyeY, double eyeZ,
                               double predEyeX, double predEyeY, double predEyeZ,
                               boolean tryPredictedEye,
                               BoundingBoxSampler.Sample sample) {
        if (worldId == null || sample == null) {
            return true;
        }
        WorldBlockCache.WorldTable worldTable = blockCache.getWorldTable(worldId);
        if (worldTable == null) {
            return true;
        }

        int count = sample.count();
        for (int i = 0; i < count; i++) {
            if (isRayClear(worldTable, eyeX, eyeY, eyeZ,
                    sample.x(i), sample.y(i), sample.z(i),
                    Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, true)) {
                return true;
            }
        }

        // Target velocity peek-lead: if target is moving out from cover into open space,
        // verify path from current target head to predicted head is clear (no wall clipping).
        if (sample.hasPredictedShift()) {
            double ptX = sample.baseCenterX() + sample.predictedShiftX();
            double ptY = sample.baseHeadY() + sample.predictedShiftY();
            double ptZ = sample.baseCenterZ() + sample.predictedShiftZ();
            if (worldTable.getOpacity(floor(ptX), floor(ptY), floor(ptZ), WorldBlockCache.TRANSPARENT)
                    != WorldBlockCache.OPAQUE
                    && isRayClear(worldTable,
                            sample.baseCenterX(), sample.baseHeadY(), sample.baseCenterZ(),
                            ptX, ptY, ptZ,
                            Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, false)) {
                if (isRayClear(worldTable, eyeX, eyeY, eyeZ, ptX, ptY, ptZ,
                        Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, true)) {
                    return true;
                }
            }
        }

        // Observer velocity peek-lead: only allow if path from real eye to predicted eye is clear.
        if (tryPredictedEye) {
            boolean predInSolid = worldTable.getOpacity(
                    floor(predEyeX), floor(predEyeY), floor(predEyeZ), WorldBlockCache.TRANSPARENT)
                    == WorldBlockCache.OPAQUE;
            if (!predInSolid && isRayClear(worldTable, eyeX, eyeY, eyeZ, predEyeX, predEyeY, predEyeZ,
                    Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, false)) {
                int limit = Math.min(count, 5);
                for (int i = 0; i < limit; i++) {
                    if (isRayClear(worldTable, predEyeX, predEyeY, predEyeZ,
                            sample.x(i), sample.y(i), sample.z(i),
                            Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, true)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Checks 7 sample points (center + 6 inset faces) on a block for container/Freecam visibility.
     */
    public boolean isBlockVisible(UUID worldId, double eyeX, double eyeY, double eyeZ,
                                  int blockX, int blockY, int blockZ) {
        WorldBlockCache.WorldTable worldTable = blockCache.getWorldTable(worldId);
        if (worldTable == null) {
            return true;
        }
        BoundingBoxSampler.Sample sample = BoundingBoxSampler.threadLocalSample();
        sample.setObserver(eyeX, eyeY, eyeZ);
        int count = BoundingBoxSampler.sampleBlock(blockX, blockY, blockZ, sample);
        for (int i = 0; i < count; i++) {
            if (isRayClear(worldTable, eyeX, eyeY, eyeZ,
                    sample.x(i), sample.y(i), sample.z(i),
                    blockX, blockY, blockZ, true)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Convenience single-ray occlusion check by world UUID.
     */
    public boolean isRayClear(UUID worldId,
                              double fromX, double fromY, double fromZ,
                              double toX, double toY, double toZ,
                              int ignoreX, int ignoreY, int ignoreZ,
                              boolean failOpenOnMissing) {
        WorldBlockCache.WorldTable worldTable = blockCache.getWorldTable(worldId);
        if (worldTable == null) {
            return failOpenOnMissing;
        }
        return isRayClear(worldTable, fromX, fromY, fromZ, toX, toY, toZ,
                ignoreX, ignoreY, ignoreZ, failOpenOnMissing);
    }

    /**
     * Zero-allocation Amanatides-Woo 3D voxel DDA traversal directly over {@link WorldBlockCache.WorldTable}.
     */
    public boolean isRayClear(WorldBlockCache.WorldTable worldTable,
                              double fromX, double fromY, double fromZ,
                              double toX, double toY, double toZ,
                              int ignoreX, int ignoreY, int ignoreZ,
                              boolean failOpenOnMissing) {
        raycastCounter.increment();

        double dirX = toX - fromX;
        double dirY = toY - fromY;
        double dirZ = toZ - fromZ;

        double lenSq = (dirX * dirX) + (dirY * dirY) + (dirZ * dirZ);
        if (lenSq < 1.0E-8D) {
            return true;
        }

        int blockX = floor(fromX);
        int blockY = floor(fromY);
        int blockZ = floor(fromZ);
        int targetX = floor(toX);
        int targetY = floor(toY);
        int targetZ = floor(toZ);

        int stepX;
        double deltaX;
        double maxX;
        if (dirX > 0.0D) {
            stepX = 1;
            deltaX = 1.0D / dirX;
            maxX = ((blockX + 1) - fromX) * deltaX;
        } else if (dirX < 0.0D) {
            stepX = -1;
            deltaX = -1.0D / dirX;
            maxX = (fromX - blockX) * deltaX;
        } else {
            stepX = 0;
            deltaX = Double.POSITIVE_INFINITY;
            maxX = Double.POSITIVE_INFINITY;
        }

        int stepY;
        double deltaY;
        double maxY;
        if (dirY > 0.0D) {
            stepY = 1;
            deltaY = 1.0D / dirY;
            maxY = ((blockY + 1) - fromY) * deltaY;
        } else if (dirY < 0.0D) {
            stepY = -1;
            deltaY = -1.0D / dirY;
            maxY = (fromY - blockY) * deltaY;
        } else {
            stepY = 0;
            deltaY = Double.POSITIVE_INFINITY;
            maxY = Double.POSITIVE_INFINITY;
        }

        int stepZ;
        double deltaZ;
        double maxZ;
        if (dirZ > 0.0D) {
            stepZ = 1;
            deltaZ = 1.0D / dirZ;
            maxZ = ((blockZ + 1) - fromZ) * deltaZ;
        } else if (dirZ < 0.0D) {
            stepZ = -1;
            deltaZ = -1.0D / dirZ;
            maxZ = (fromZ - blockZ) * deltaZ;
        } else {
            stepZ = 0;
            deltaZ = Double.POSITIVE_INFINITY;
            maxZ = Double.POSITIVE_INFINITY;
        }

        int maxSteps = Math.abs(targetX - blockX)
                + Math.abs(targetY - blockY)
                + Math.abs(targetZ - blockZ) + 4;
        double travelled = 0.0D;

        int cachedCx = Integer.MIN_VALUE;
        int cachedCz = Integer.MIN_VALUE;
        int cachedSy = Integer.MIN_VALUE;
        WorldBlockCache.ChunkColumn cachedColumn = null;
        WorldBlockCache.BlockSection cachedSection = null;
        boolean hasColumn = false;
        boolean hasSection = false;

        for (int step = 0; step < maxSteps; step++) {
            if (blockX == targetX && blockY == targetY && blockZ == targetZ) {
                return true;
            }

            if (blockX != ignoreX || blockY != ignoreY || blockZ != ignoreZ) {
                int cx = blockX >> 4;
                int sy = blockY >> 4;
                int cz = blockZ >> 4;
                if (!hasColumn || cx != cachedCx || cz != cachedCz) {
                    cachedCx = cx;
                    cachedCz = cz;
                    cachedColumn = worldTable.getColumn(cx, cz);
                    hasColumn = true;
                    hasSection = false;
                }
                if (!hasSection || sy != cachedSy) {
                    cachedSy = sy;
                    cachedSection = (cachedColumn == null) ? null : cachedColumn.getSection(sy);
                    hasSection = true;
                }
                if (cachedSection == null) {
                    if (!failOpenOnMissing) {
                        return false;
                    }
                } else if (cachedSection.isOpaque(blockX & 15, blockY & 15, blockZ & 15)) {
                    return false;
                }
            }

            if (maxX < maxY && maxX < maxZ) {
                blockX += stepX;
                travelled = maxX;
                maxX += deltaX;
            } else if (maxY < maxZ) {
                blockY += stepY;
                travelled = maxY;
                maxY += deltaY;
            } else {
                blockZ += stepZ;
                travelled = maxZ;
                maxZ += deltaZ;
            }

            if (travelled >= 1.0D) {
                return true;
            }
        }
        return true;
    }

    public long getTotalRaycasts() {
        return raycastCounter.sum();
    }

    public WorldBlockCache getBlockCache() {
        return blockCache;
    }

    public static int floor(double value) {
        int casted = (int) value;
        return (value < casted) ? casted - 1 : casted;
    }
}

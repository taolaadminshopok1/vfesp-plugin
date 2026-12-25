package com.bakicode.antiespfreecam.esp;

import com.bakicode.antiespfreecam.util.BoundingBoxSampler;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.World;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * Coordinates {@link WorldBlockCache}, {@link VoxelDDA}, the async raytrace worker pool,
 * and zero-contention raycast/latency telemetry.
 */
public final class OcclusionEngine {

    public static final byte TRANSPARENT = WorldBlockCache.TRANSPARENT;
    public static final byte OPAQUE = WorldBlockCache.OPAQUE;

    private final VisibilityCache cache;
    private final WorldBlockCache blockCache;
    private final VoxelDDA voxelDda;
    private final ExecutorService workers;
    private final AtomicInteger workerCounter = new AtomicInteger();

    // Rolling latency and raycast-rate telemetry (lock-free)
    private final LongAdder scanCount = new LongAdder();
    private final LongAdder totalScanNanos = new LongAdder();
    private final AtomicLong lastRateSampleNanos = new AtomicLong(System.nanoTime());
    private final AtomicLong lastRateRaycasts = new AtomicLong(0L);
    private volatile double raycastsPerSecond = 0.0D;

    public OcclusionEngine(VisibilityCache cache, int threadCount) {
        this(cache, new WorldBlockCache(), threadCount);
    }

    public OcclusionEngine(VisibilityCache cache, WorldBlockCache blockCache, int threadCount) {
        this.cache = cache;
        this.blockCache = blockCache;
        this.voxelDda = new VoxelDDA(blockCache);
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "VFESP-Raytrace-" + workerCounter.incrementAndGet());
            thread.setDaemon(true);
            thread.setPriority(Thread.MIN_PRIORITY);
            return thread;
        };
        this.workers = Executors.newFixedThreadPool(Math.max(1, threadCount), factory);
    }

    /* ------------------------------------------------------------------ */
    /* Block cache delegation (Main Thread)                                */
    /* ------------------------------------------------------------------ */

    public void updateBlock(UUID worldId, int blockX, int blockY, int blockZ, byte opacity) {
        if (!blockCache.updateBlock(worldId, blockX, blockY, blockZ, opacity)) {
            blockCache.markBlockDirty(worldId, blockX, blockY, blockZ);
        }
    }

    public void markBlockDirty(UUID worldId, int blockX, int blockY, int blockZ) {
        blockCache.markBlockDirty(worldId, blockX, blockY, blockZ);
    }

    public void markSectionDirty(UUID worldId, int chunkX, int sectionY, int chunkZ) {
        blockCache.markSectionDirty(worldId, chunkX, sectionY, chunkZ);
    }

    public void unloadChunk(UUID worldId, int chunkX, int chunkZ) {
        blockCache.evictChunk(worldId, chunkX, chunkZ);
    }

    public void unloadWorld(UUID worldId) {
        blockCache.evictWorld(worldId);
    }

    public int pruneStaleSections(long maxAgeMillis) {
        return blockCache.pruneStaleSections(maxAgeMillis);
    }

    public void clearSnapshots() {
        blockCache.clear();
    }

    public int ensureSectionsForChunk(World world, int chunkX, int chunkZ,
                                      int minSectionY, int maxSectionY,
                                      Map<Long, ChunkSnapshot> roundChunkCache,
                                      int remainingBudget) {
        return blockCache.ensureSectionsForChunk(
                world, chunkX, chunkZ, minSectionY, maxSectionY, roundChunkCache, remainingBudget);
    }

    /* ------------------------------------------------------------------ */
    /* Raytracing (Thread-safe, zero-GC)                                   */
    /* ------------------------------------------------------------------ */

    public boolean traceWithPrediction(UUID worldId,
                                       double eyeX, double eyeY, double eyeZ,
                                       double predEyeX, double predEyeY, double predEyeZ,
                                       boolean tryPredictedEye,
                                       BoundingBoxSampler.Sample sample) {
        return voxelDda.traceEntity(worldId, eyeX, eyeY, eyeZ,
                predEyeX, predEyeY, predEyeZ, tryPredictedEye, sample);
    }

    public boolean isBlockVisible(UUID worldId, double eyeX, double eyeY, double eyeZ,
                                  int blockX, int blockY, int blockZ) {
        return voxelDda.isBlockVisible(worldId, eyeX, eyeY, eyeZ, blockX, blockY, blockZ);
    }

    public boolean isRayClear(UUID worldId,
                              double fromX, double fromY, double fromZ,
                              double toX, double toY, double toZ,
                              int ignoreX, int ignoreY, int ignoreZ,
                              boolean failOpenOnMissing) {
        return voxelDda.isRayClear(worldId, fromX, fromY, fromZ, toX, toY, toZ,
                ignoreX, ignoreY, ignoreZ, failOpenOnMissing);
    }

    public boolean isOpaqueAt(UUID worldId, int blockX, int blockY, int blockZ, boolean defaultIfMissing) {
        return blockCache.isOpaque(worldId, blockX, blockY, blockZ, defaultIfMissing);
    }

    public static boolean isAlwaysOccluding(Material material) {
        return BlockOpacityClassifier.isAlwaysOccluding(material);
    }

    /* ------------------------------------------------------------------ */
    /* Worker dispatch & telemetry                                         */
    /* ------------------------------------------------------------------ */

    public void submitRefresh(Runnable task) {
        if (task == null || workers.isShutdown()) {
            return;
        }
        try {
            workers.execute(task);
        } catch (RejectedExecutionException ignored) {
            // Shutting down.
        }
    }

    public void recordScanDurationNanos(long elapsedNanos) {
        if (elapsedNanos >= 0L) {
            scanCount.increment();
            totalScanNanos.add(elapsedNanos);
        }
    }

    /**
     * Refreshes the sliding raycasts-per-second gauge (called periodically on the main thread).
     */
    public void sampleRaycastRate() {
        long now = System.nanoTime();
        long prevTime = lastRateSampleNanos.get();
        long dt = now - prevTime;
        if (dt < 1_000_000_000L) {
            return;
        }
        if (lastRateSampleNanos.compareAndSet(prevTime, now)) {
            long totalRays = voxelDda.getTotalRaycasts();
            long prevRays = lastRateRaycasts.getAndSet(totalRays);
            long delta = Math.max(0L, totalRays - prevRays);
            raycastsPerSecond = (delta * 1_000_000_000.0D) / dt;
        }
    }

    public double getRaycastsPerSecond() {
        sampleRaycastRate();
        return raycastsPerSecond;
    }

    public long getTotalRaycasts() {
        return voxelDda.getTotalRaycasts();
    }

    public double getAverageScanLatencyMicros() {
        long count = scanCount.sum();
        if (count <= 0L) {
            return 0.0D;
        }
        return (totalScanNanos.sum() / (double) count) / 1_000.0D;
    }

    public long getTotalScans() {
        return scanCount.sum();
    }

    public void resetTelemetry() {
        scanCount.reset();
        totalScanNanos.reset();
    }

    public void shutdown() {
        workers.shutdown();
        try {
            if (!workers.awaitTermination(2L, TimeUnit.SECONDS)) {
                workers.shutdownNow();
            }
        } catch (InterruptedException e) {
            workers.shutdownNow();
            Thread.currentThread().interrupt();
        }
        blockCache.clear();
    }

    public VisibilityCache getCache() {
        return cache;
    }

    public WorldBlockCache getBlockCache() {
        return blockCache;
    }

    public VoxelDDA getVoxelDda() {
        return voxelDda;
    }

    public int getCachedSectionCount() {
        return blockCache.getCachedSectionCount();
    }

    public int getCachedChunkCount() {
        return blockCache.getCachedChunkCount();
    }

    public int getDirtySectionCount() {
        return blockCache.getDirtySectionCount();
    }
}

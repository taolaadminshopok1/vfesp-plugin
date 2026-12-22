package com.bakicode.antiespfreecam.esp;

import com.bakicode.antiespfreecam.util.BoundingBoxSampler;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Openable;
import org.bukkit.block.data.type.Slab;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * [PERF / SEC / UX] Shared sparse 16x16x16 chunk-section occlusion engine using bitsets and
 * fixed Amanatides-Woo 3D DDA traversal.
 *
 * <p>Cải tiến cốt lõi so với bản gốc:</p>
 * <ul>
 *   <li>Loại bỏ hoàn toàn bản sao {@code 49x49x33} byte[] cho từng người chơi mỗi tick (gây
 *       316MB/s rác GC ở 200 người chơi VÀ để lọt 100% tầm nhìn từ 24m..48m!).</li>
 *   <li>Chuyển sang cache chia sẻ {@code SectionSnapshot} (16x16x16 = {@code long[64]} chỉ 512
 *       byte, hoặc singleton 0 byte cho section toàn không khí / toàn đặc), phủ trọn 48m–80m+.</li>
 *   <li>Cập nhật theo sự kiện (dirty section invalidation) thay vì chụp lại toàn bộ mỗi tick.</li>
 *   <li>Clamp Y theo {@code [world.getMinHeight(), world.getMaxHeight() - 1]} chống crash ở bedrock.</li>
 *   <li>Dùng {@link Material#isOccluding()} + kiểm tra {@code BlockData} cho double slab và cửa
 *       gỗ đặc đóng (sửa lỗi ẩn nhầm sau GLASS, IRON_BARS, BARRIER, COPPER_GRATE, ICE...).</li>
 *   <li>Sửa 2 lỗi toán học DDA: {@code 0.0 * Double.MAX_VALUE = NaN} và {@code travelled > rayLength}.</li>
 * </ul>
 */
public final class OcclusionEngine {

    /** Phân loại độ che khuất (giữ tương thích các hằng public cũ). */
    public static final byte TRANSPARENT = 0;
    public static final byte OPAQUE = 1;
    public static final byte SEMI_TRANSPARENT = 2;

    /** Cache phân loại material tĩnh (chỉ check 1 lần duy nhất mỗi loại block). */
    private static final ConcurrentHashMap<Material, Boolean> OCCLUDING_CACHE = new ConcurrentHashMap<>();

    /** Tập các cửa gỗ đặc không có ô kính nhìn xuyên qua (tương thích 1.20.2 - 1.21.4). */
    private static final Set<String> SOLID_WINDOWLESS_DOORS = Set.of(
            "SPRUCE_DOOR",
            "DARK_OAK_DOOR",
            "CRIMSON_DOOR",
            "WARPED_DOOR",
            "PALE_OAK_DOOR"
    );

    /** Tập các khối đặc về mặt logic nhưng vẫn nhìn xuyên được trong client vanilla. */
    private static final Set<String> FORCED_TRANSPARENT_NAMES = Set.of(
            "GLASS",
            "TINTED_GLASS",
            "BARRIER",
            "ICE",
            "FROSTED_ICE",
            "SLIME_BLOCK",
            "HONEY_BLOCK",
            "SPAWNER",
            "TRIAL_SPAWNER",
            "VAULT",
            "BEACON",
            "MANGROVE_ROOTS",
            "POWDER_SNOW",
            "SCAFFOLDING",
            "LIGHT"
    );

    private final VisibilityCache cache;
    private final ExecutorService workers;
    private final AtomicInteger workerCounter = new AtomicInteger();

    /** Cache section chia sẻ giữa mọi người chơi (key = world + chunkX + sectionY + chunkZ). */
    private final ConcurrentHashMap<SectionKey, SectionSnapshot> sections = new ConcurrentHashMap<>();

    /** Các section bị đánh dấu bẩn bởi sự kiện block break/place/explode/piston/fluid. */
    private final Set<SectionKey> dirtySections = ConcurrentHashMap.newKeySet();

    public OcclusionEngine(VisibilityCache cache, int threadCount) {
        this.cache = cache;
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "AntiESP-Raytrace-" + workerCounter.incrementAndGet());
            thread.setDaemon(true);
            thread.setPriority(Thread.MIN_PRIORITY);
            return thread;
        };
        this.workers = Executors.newFixedThreadPool(Math.max(1, threadCount), factory);
    }

    /* ------------------------------------------------------------------ */
    /* Event-driven dirty invalidation (Main / Region thread)              */
    /* ------------------------------------------------------------------ */

    /**
     * [PERF] Đánh dấu 1 block thay đổi (kèm xử lý cửa 2 block / double slab).
     */
    public void markBlockDirty(UUID worldId, int blockX, int blockY, int blockZ) {
        if (worldId == null) {
            return;
        }
        int cx = blockX >> 4;
        int sy = blockY >> 4;
        int cz = blockZ >> 4;
        markSectionDirty(worldId, cx, sy, cz);

        // Nếu block nằm ở rìa dọc của section, đánh dấu luôn section liền kề (cửa cao 2 block).
        int localY = blockY & 15;
        if (localY == 0) {
            markSectionDirty(worldId, cx, sy - 1, cz);
        } else if (localY == 15) {
            markSectionDirty(worldId, cx, sy + 1, cz);
        }
    }

    public void markSectionDirty(UUID worldId, int chunkX, int sectionY, int chunkZ) {
        SectionKey key = new SectionKey(worldId, chunkX, sectionY, chunkZ);
        if (sections.containsKey(key)) {
            dirtySections.add(key);
        }
    }

    public void markChunkDirty(UUID worldId, int chunkX, int chunkZ) {
        if (worldId == null) {
            return;
        }
        for (SectionKey key : sections.keySet()) {
            if (key.chunkX == chunkX && key.chunkZ == chunkZ && key.worldId.equals(worldId)) {
                dirtySections.add(key);
            }
        }
    }

    /**
     * [MEM-FIX] Giải phóng section ngay khi chunk unload để tránh phình RAM theo thời gian.
     */
    public void unloadChunk(UUID worldId, int chunkX, int chunkZ) {
        if (worldId == null) {
            return;
        }
        sections.keySet().removeIf(k -> k.chunkX == chunkX && k.chunkZ == chunkZ && k.worldId.equals(worldId));
        dirtySections.removeIf(k -> k.chunkX == chunkX && k.chunkZ == chunkZ && k.worldId.equals(worldId));
    }

    /**
     * [MEM-FIX] Giải phóng toàn bộ section của 1 world khi world unload (không ảnh hưởng world khác).
     */
    public void unloadWorld(UUID worldId) {
        if (worldId == null) {
            return;
        }
        sections.keySet().removeIf(k -> k.worldId.equals(worldId));
        dirtySections.removeIf(k -> k.worldId.equals(worldId));
    }

    /**
     * Dọn các section lâu không có người chơi tiếp cận.
     */
    public int pruneStaleSections(long maxAgeMillis) {
        long cutoff = System.currentTimeMillis() - maxAgeMillis;
        AtomicInteger removed = new AtomicInteger();
        sections.entrySet().removeIf(entry -> {
            if (entry.getValue().lastAccessMillis < cutoff) {
                dirtySections.remove(entry.getKey());
                removed.incrementAndGet();
                return true;
            }
            return false;
        });
        return removed.get();
    }

    public void clearSnapshots() {
        sections.clear();
        dirtySections.clear();
    }

    /**
     * Giữ tương thích với lời gọi cũ (giờ snapshot được chia sẻ & cập nhật theo sự kiện).
     */
    public void beginCaptureRound() {
        // Không xóa toàn bộ cache mỗi tick nữa!
    }

    /**
     * [PERF] Chỉ chụp các chunk section bị thiếu hoặc bị dirty quanh người chơi, có trần
     * {@code budget} để vụ nổ TNT hàng loạt không làm giật TPS.
     *
     * <p><b>Must be called from the main server thread.</b></p>
     */
    public int ensureSectionsForChunk(World world, int chunkX, int chunkZ,
                                      int minSectionY, int maxSectionY,
                                      Map<ChunkKey, ChunkSnapshot> roundChunkCache,
                                      int remainingBudget) {
        if (world == null || remainingBudget <= 0) {
            return 0;
        }
        UUID worldId = world.getUID();
        int worldMinSection = world.getMinHeight() >> 4;
        int worldMaxSection = (world.getMaxHeight() - 1) >> 4;
        int clampedMin = Math.max(worldMinSection, minSectionY);
        int clampedMax = Math.min(worldMaxSection, maxSectionY);
        if (clampedMin > clampedMax) {
            return 0;
        }

        long now = System.currentTimeMillis();
        int captured = 0;
        ChunkSnapshot chunkSnapshot = null;
        boolean triedChunkLoad = false;

        for (int sy = clampedMin; sy <= clampedMax; sy++) {
            SectionKey key = new SectionKey(worldId, chunkX, sy, chunkZ);
            SectionSnapshot existing = sections.get(key);
            boolean dirty = dirtySections.contains(key);

            if (existing != null && !dirty) {
                existing.lastAccessMillis = now;
                continue;
            }
            if (captured >= remainingBudget) {
                break;
            }

            if (!triedChunkLoad) {
                triedChunkLoad = true;
                ChunkKey ck = new ChunkKey(worldId, chunkX, chunkZ);
                chunkSnapshot = roundChunkCache.get(ck);
                if (chunkSnapshot == null) {
                    if (!world.isChunkLoaded(chunkX, chunkZ)) {
                        return captured;
                    }
                    Chunk chunk = world.getChunkAt(chunkX, chunkZ);
                    // includeMaxblocky = false, includeBiome = false: chỉ đọc block data.
                    chunkSnapshot = chunk.getChunkSnapshot(false, false, false);
                    roundChunkCache.put(ck, chunkSnapshot);
                }
            }
            if (chunkSnapshot == null) {
                return captured;
            }

            SectionSnapshot built = captureSection(chunkSnapshot, sy, worldMinSection, now);
            sections.put(key, built);
            dirtySections.remove(key);
            captured++;
        }
        return captured;
    }

    /**
     * Chụp 1 section 16x16x16 thành bitset 512 byte (hoặc singleton 0 byte nếu đồng nhất).
     */
    private static SectionSnapshot captureSection(ChunkSnapshot chunkSnapshot, int sectionY,
                                                  int worldMinSection, long now) {
        int sectionIndex = sectionY - worldMinSection;
        // [PERF] Bỏ qua tức thì các section hoàn toàn rỗng (bầu trời / hang rỗng).
        if (sectionIndex >= 0 && chunkSnapshot.isSectionEmpty(sectionIndex)) {
            return SectionSnapshot.uniform(false, now);
        }

        int baseY = sectionY << 4;
        long[] words = null;
        int opaqueCount = 0;

        for (int ly = 0; ly < 16; ly++) {
            int worldY = baseY + ly;
            int yShift = ly << 8;
            for (int lz = 0; lz < 16; lz++) {
                int yzShift = yShift | (lz << 4);
                for (int lx = 0; lx < 16; lx++) {
                    Material material = chunkSnapshot.getBlockType(lx, worldY, lz);
                    if (!isBlockOpaque(chunkSnapshot, material, lx, worldY, lz)) {
                        continue;
                    }
                    opaqueCount++;
                    if (words == null) {
                        words = new long[64];
                    }
                    int bitIndex = yzShift | lx;
                    words[bitIndex >>> 6] |= (1L << (bitIndex & 63));
                }
            }
        }

        if (opaqueCount == 0) {
            return SectionSnapshot.uniform(false, now);
        }
        if (opaqueCount == 4096) {
            return SectionSnapshot.uniform(true, now);
        }
        return new SectionSnapshot(words, false, now);
    }

    /* ------------------------------------------------------------------ */
    /* Raytracing (Thread-safe, zero allocation)                           */
    /* ------------------------------------------------------------------ */

    /**
     * Kiểm tra mục tiêu có nhìn thấy từ vị trí mắt hiện tại hoặc mắt dự đoán khi đang strafe/peek.
     *
     * @return {@code true} nếu ít nhất 1 tia thông thoáng tới bounding box mục tiêu
     */
    public boolean traceWithPrediction(UUID worldId,
                                       double eyeX, double eyeY, double eyeZ,
                                       double predEyeX, double predEyeY, double predEyeZ,
                                       boolean tryPredictedEye,
                                       BoundingBoxSampler.Sample sample) {
        if (worldId == null || sample == null) {
            return true;
        }
        int count = sample.count();
        for (int i = 0; i < count; i++) {
            if (isRayClear(worldId, eyeX, eyeY, eyeZ, sample.x(i), sample.y(i), sample.z(i),
                    Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, true)) {
                return true;
            }
        }

        // [UX] Chống pop-in khi observer đang lao nhanh ra góc tường (chỉ thử mắt dự đoán nếu
        // vị trí đó KHÔNG nằm bên trong khối đặc — chống exploit xem xuyên tường qua vận tốc giả).
        if (tryPredictedEye) {
            if (!isOpaqueAt(worldId, floor(predEyeX), floor(predEyeY), floor(predEyeZ), false)) {
                // Chỉ bắn 4 tia ưu tiên nhất từ mắt dự đoán để tiết kiệm CPU.
                int limit = Math.min(count, 4);
                for (int i = 0; i < limit; i++) {
                    if (isRayClear(worldId, predEyeX, predEyeY, predEyeZ,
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
     * Truy vấn visibility cho 1 điểm hoặc container (tự lấy mẫu 7 điểm quanh block).
     */
    public boolean isBlockVisible(UUID worldId, double eyeX, double eyeY, double eyeZ,
                                  int blockX, int blockY, int blockZ) {
        BoundingBoxSampler.Sample sample = BoundingBoxSampler.threadLocalSample();
        sample.setObserver(eyeX, eyeY, eyeZ);
        int count = BoundingBoxSampler.sampleBlock(blockX, blockY, blockZ, sample);
        for (int i = 0; i < count; i++) {
            if (isRayClear(worldId, eyeX, eyeY, eyeZ, sample.x(i), sample.y(i), sample.z(i),
                    blockX, blockY, blockZ, true)) {
                return true;
            }
        }
        return false;
    }

    /**
     * [FIX] Amanatides-Woo 3D DDA Raytracer chuẩn xác, không NaN, không sai đơn vị {@code travelled}.
     *
     * @param ignoreX,ignoreY,ignoreZ tọa độ block đích cần bỏ qua (hoặc {@code Integer.MIN_VALUE})
     * @param failOpenOnMissing nếu section chưa kịp chụp snapshot, trả {@code true} (không ẩn nhầm)
     */
    public boolean isRayClear(UUID worldId,
                              double fromX, double fromY, double fromZ,
                              double toX, double toY, double toZ,
                              int ignoreX, int ignoreY, int ignoreZ,
                              boolean failOpenOnMissing) {
        double dirX = toX - fromX;
        double dirY = toY - fromY;
        double dirZ = toZ - fromZ;

        double lengthSquared = (dirX * dirX) + (dirY * dirY) + (dirZ * dirZ);
        if (lengthSquared < 1.0E-8D) {
            return true;
        }

        int blockX = floor(fromX);
        int blockY = floor(fromY);
        int blockZ = floor(fromZ);
        int targetX = floor(toX);
        int targetY = floor(toY);
        int targetZ = floor(toZ);

        // [FIX] Xử lý dir == 0 tường minh bằng POSITIVE_INFINITY để tránh 0.0 * Double.MAX_VALUE = NaN.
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

        // [FIX] Giới hạn bước theo đúng khoảng cách Manhattan + biên an toàn.
        int maxSteps = Math.abs(targetX - blockX) + Math.abs(targetY - blockY) + Math.abs(targetZ - blockZ) + 4;
        double travelled = 0.0D;

        // Cache section cuối cùng trong cùng 1 tia để tránh tra ConcurrentHashMap lặp 16 lần/section.
        int cachedCx = Integer.MIN_VALUE;
        int cachedSy = Integer.MIN_VALUE;
        int cachedCz = Integer.MIN_VALUE;
        SectionSnapshot cachedSection = null;
        boolean hasCachedLookup = false;

        for (int step = 0; step < maxSteps; step++) {
            if (blockX == targetX && blockY == targetY && blockZ == targetZ) {
                return true;
            }

            if (blockX != ignoreX || blockY != ignoreY || blockZ != ignoreZ) {
                int cx = blockX >> 4;
                int sy = blockY >> 4;
                int cz = blockZ >> 4;
                if (!hasCachedLookup || cx != cachedCx || sy != cachedSy || cz != cachedCz) {
                    cachedCx = cx;
                    cachedSy = sy;
                    cachedCz = cz;
                    cachedSection = sections.get(new SectionKey(worldId, cx, sy, cz));
                    hasCachedLookup = true;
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

            // [FIX] Tham số t (travelled) được chuẩn hóa trong [0.0, 1.0], KHÔNG phải [0, rayLength]!
            if (travelled >= 1.0D) {
                return true;
            }
        }
        return true;
    }

    /**
     * Kiểm tra trực tiếp 1 voxel từ cache snapshot (an toàn gọi từ Netty/worker thread).
     */
    public boolean isOpaqueAt(UUID worldId, int blockX, int blockY, int blockZ, boolean defaultIfMissing) {
        SectionSnapshot section = sections.get(new SectionKey(worldId, blockX >> 4, blockY >> 4, blockZ >> 4));
        if (section == null) {
            return defaultIfMissing;
        }
        return section.isOpaque(blockX & 15, blockY & 15, blockZ & 15);
    }

    private static int floor(double value) {
        int casted = (int) value;
        return (value < casted) ? casted - 1 : casted;
    }

    /* ------------------------------------------------------------------ */
    /* Opacity classification                                              */
    /* ------------------------------------------------------------------ */

    /**
     * [FIX] Phân loại chính xác độ che khuất có xét {@code BlockData} cho double slab và cửa đặc.
     */
    private static boolean isBlockOpaque(ChunkSnapshot chunkSnapshot, Material material,
                                         int localX, int worldY, int localZ) {
        if (material == null || material.isAir()) {
            return false;
        }
        String name = material.name();
        if (name.endsWith("_SLAB")) {
            BlockData data = chunkSnapshot.getBlockData(localX, worldY, localZ);
            return (data instanceof Slab slab) && slab.getType() == Slab.Type.DOUBLE;
        }
        if (SOLID_WINDOWLESS_DOORS.contains(name)) {
            BlockData data = chunkSnapshot.getBlockData(localX, worldY, localZ);
            return (data instanceof Openable openable) && !openable.isOpen();
        }
        return isAlwaysOccluding(material);
    }

    /**
     * [FIX] Dùng {@link Material#isOccluding()} làm nguồn sự thật duy nhất (thay cho endsWith lỗi
     * thời bỏ sót GLASS, IRON_BARS, BARRIER, COPPER_GRATE, ICE, HONEY_BLOCK, SLIME_BLOCK...).
     */
    public static boolean isAlwaysOccluding(Material material) {
        if (material == null || material.isAir()) {
            return false;
        }
        Boolean cached = OCCLUDING_CACHE.get(material);
        if (cached != null) {
            return cached;
        }
        boolean opaque = computeAlwaysOccluding(material);
        OCCLUDING_CACHE.put(material, opaque);
        return opaque;
    }

    private static boolean computeAlwaysOccluding(Material material) {
        if (!material.isOccluding()) {
            return false;
        }
        String name = material.name();
        if (FORCED_TRANSPARENT_NAMES.contains(name)) {
            return false;
        }
        return !name.endsWith("_GLASS")
                && !name.endsWith("_GLASS_PANE")
                && !name.contains("LEAVES");
    }

    /** Giữ tương thích phương thức cũ. */
    static byte classify(Material material) {
        return isAlwaysOccluding(material) ? OPAQUE : TRANSPARENT;
    }

    /* ------------------------------------------------------------------ */
    /* Lifecycle & stats                                                   */
    /* ------------------------------------------------------------------ */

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
        clearSnapshots();
    }

    public void submitRefresh(Runnable task) {
        if (task == null || workers.isShutdown()) {
            return;
        }
        try {
            workers.execute(task);
        } catch (RejectedExecutionException ignored) {
            // Đang tắt plugin.
        }
    }

    public VisibilityCache getCache() {
        return cache;
    }

    public int getCachedSectionCount() {
        return sections.size();
    }

    public int getDirtySectionCount() {
        return dirtySections.size();
    }

    /* ------------------------------------------------------------------ */
    /* Internal snapshot & key types                                       */
    /* ------------------------------------------------------------------ */

    /** Bitset bất biến 16x16x16 (512 byte khi không đồng nhất, 0 byte khi uniform). */
    private static final class SectionSnapshot {
        private final long[] opaqueBits;
        private final boolean uniformOpaque;
        volatile long lastAccessMillis;

        SectionSnapshot(long[] opaqueBits, boolean uniformOpaque, long now) {
            this.opaqueBits = opaqueBits;
            this.uniformOpaque = uniformOpaque;
            this.lastAccessMillis = now;
        }

        static SectionSnapshot uniform(boolean opaque, long now) {
            return new SectionSnapshot(null, opaque, now);
        }

        boolean isOpaque(int lx, int ly, int lz) {
            if (opaqueBits == null) {
                return uniformOpaque;
            }
            int bitIndex = (ly << 8) | (lz << 4) | lx;
            return (opaqueBits[bitIndex >>> 6] & (1L << (bitIndex & 63))) != 0L;
        }
    }

    public static final class ChunkKey {
        public final UUID worldId;
        public final int chunkX;
        public final int chunkZ;
        private final int hash;

        public ChunkKey(UUID worldId, int chunkX, int chunkZ) {
            this.worldId = worldId;
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            this.hash = (31 * (31 * worldId.hashCode() + chunkX)) + chunkZ;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof ChunkKey key)) {
                return false;
            }
            return chunkX == key.chunkX && chunkZ == key.chunkZ && worldId.equals(key.worldId);
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }

    private static final class SectionKey {
        final UUID worldId;
        final int chunkX;
        final int sectionY;
        final int chunkZ;
        private final int hash;

        SectionKey(UUID worldId, int chunkX, int sectionY, int chunkZ) {
            this.worldId = worldId;
            this.chunkX = chunkX;
            this.sectionY = sectionY;
            this.chunkZ = chunkZ;
            int h = worldId.hashCode();
            h = (31 * h) + chunkX;
            h = (31 * h) + sectionY;
            h = (31 * h) + chunkZ;
            this.hash = h;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof SectionKey key)) {
                return false;
            }
            return chunkX == key.chunkX
                    && sectionY == key.sectionY
                    && chunkZ == key.chunkZ
                    && worldId.equals(key.worldId);
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }
}

package com.bakicode.antiespfreecam.esp;

import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.World;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe, zero-GC per-section {@code byte[4096]} block opacity cache with {@link VarHandle}
 * acquire/release visibility.
 *
 * <p>Populated and mutated strictly on the main server thread (chunk capture, block mutation
 * events, chunk/world unloads). Read lock-free with zero allocations from async raytrace worker
 * threads and Netty IO threads — never touching Bukkit {@link World}, {@link Chunk}, or
 * {@code Block} instances off the main thread.</p>
 */
public final class WorldBlockCache {

    public static final byte TRANSPARENT = BlockOpacityClassifier.TRANSPARENT;
    public static final byte OPAQUE = BlockOpacityClassifier.OPAQUE;
    public static final byte MISSING = -1;

    private static final int SECTION_VOLUME = 4096;
    private static final int DEFAULT_MIN_SECTION_Y = -4;   // Y = -64
    private static final int DEFAULT_MAX_SECTION_Y = 23;   // Y = 383 (covers overworld/nether/end + custom)

    private static final long KEY_EMPTY = Long.MIN_VALUE;
    private static final long KEY_TOMBSTONE = Long.MIN_VALUE + 1L;

    private static final VarHandle BYTE_ARRAY_HANDLE = MethodHandles.arrayElementVarHandle(byte[].class);
    private static final VarHandle LONG_ARRAY_HANDLE = MethodHandles.arrayElementVarHandle(long[].class);
    private static final VarHandle SECTION_ARRAY_HANDLE = MethodHandles.arrayElementVarHandle(BlockSection[].class);
    private static final VarHandle COLUMN_ARRAY_HANDLE = MethodHandles.arrayElementVarHandle(ChunkColumn[].class);

    private static final VarHandle SECTION_BLOCKS_HANDLE;
    private static final VarHandle SECTION_UNIFORM_HANDLE;
    private static final VarHandle SECTION_ACCESS_HANDLE;
    private static final VarHandle WORLD_TABLE_HANDLE;

    static {
        try {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            SECTION_BLOCKS_HANDLE = lookup.findVarHandle(BlockSection.class, "blocks", byte[].class);
            SECTION_UNIFORM_HANDLE = lookup.findVarHandle(BlockSection.class, "uniformOpacity", byte.class);
            SECTION_ACCESS_HANDLE = lookup.findVarHandle(BlockSection.class, "lastAccessMillis", long.class);
            WORLD_TABLE_HANDLE = lookup.findVarHandle(WorldTable.class, "table", ChunkTable.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private final ConcurrentHashMap<UUID, WorldTable> worlds = new ConcurrentHashMap<>();

    /* ------------------------------------------------------------------ */
    /* Key packing helpers                                                 */
    /* ------------------------------------------------------------------ */

    public static long packChunkKey(int chunkX, int chunkZ) {
        return (((long) chunkX) << 32) | (chunkZ & 0xFFFFFFFFL);
    }

    public static int sectionIndex(int localX, int localY, int localZ) {
        return ((localY & 15) << 8) | ((localZ & 15) << 4) | (localX & 15);
    }

    private static int mixChunkKey(long key) {
        long h = key * 0x9E3779B97F4A7C15L;
        return (int) (h ^ (h >>> 32));
    }

    /* ------------------------------------------------------------------ */
    /* Wait-free, zero-GC reader APIs (Netty / async workers)              */
    /* ------------------------------------------------------------------ */

    /**
     * Resolves the world's lock-free lookup handle once per raytrace.
     */
    public WorldTable getWorldTable(UUID worldId) {
        return worldId == null ? null : worlds.get(worldId);
    }

    /**
     * Reads cached block opacity with acquire semantics. Returns {@code missingDefault} when
     * the section has not been captured yet.
     */
    public byte getOpacity(UUID worldId, int blockX, int blockY, int blockZ, byte missingDefault) {
        WorldTable worldTable = getWorldTable(worldId);
        if (worldTable == null) {
            return missingDefault;
        }
        return worldTable.getOpacity(blockX, blockY, blockZ, missingDefault);
    }

    /**
     * Returns whether the given block coordinate is opaque in the snapshot cache.
     */
    public boolean isOpaque(UUID worldId, int blockX, int blockY, int blockZ, boolean defaultIfMissing) {
        byte value = getOpacity(worldId, blockX, blockY, blockZ, MISSING);
        if (value == MISSING) {
            return defaultIfMissing;
        }
        return value == OPAQUE;
    }

    /**
     * Returns the {@link BlockSection} for the given section coordinates, or {@code null} if absent.
     */
    public BlockSection getSection(UUID worldId, int chunkX, int sectionY, int chunkZ) {
        WorldTable worldTable = getWorldTable(worldId);
        if (worldTable == null) {
            return null;
        }
        return worldTable.getSection(chunkX, sectionY, chunkZ);
    }

    /* ------------------------------------------------------------------ */
    /* Main-thread mutation, capture, invalidation, and eviction APIs      */
    /* ------------------------------------------------------------------ */

    /**
     * Stores a full {@code byte[4096]} snapshot for a 16x16x16 section with release visibility.
     */
    public void putSection(UUID worldId, int chunkX, int sectionY, int chunkZ, byte[] blocks4096) {
        if (worldId == null || blocks4096 == null || blocks4096.length != SECTION_VOLUME) {
            throw new IllegalArgumentException("Section data must be a non-null byte[4096]");
        }
        byte[] copy = Arrays.copyOf(blocks4096, SECTION_VOLUME);
        WorldTable wt = getOrCreateWorld(worldId, DEFAULT_MIN_SECTION_Y, DEFAULT_MAX_SECTION_Y);
        wt.putSection(chunkX, sectionY, chunkZ, new BlockSection(copy, TRANSPARENT, System.currentTimeMillis()));
    }

    /**
     * Stores a uniform (all-transparent or all-opaque) section with zero array allocation.
     */
    public void putUniformSection(UUID worldId, int chunkX, int sectionY, int chunkZ, byte opacity) {
        if (worldId == null) {
            return;
        }
        WorldTable wt = getOrCreateWorld(worldId, DEFAULT_MIN_SECTION_Y, DEFAULT_MAX_SECTION_Y);
        wt.putSection(chunkX, sectionY, chunkZ, new BlockSection(null, opacity, System.currentTimeMillis()));
    }

    /**
     * Performs an O(1) in-place block opacity update with {@link VarHandle#setRelease} visibility.
     *
     * <p>If the target section is already cached as a {@code byte[4096]}, the single byte is
     * written directly with release semantics. If the section is uniform and the new value differs,
     * it is promoted to a {@code byte[4096]} and published with release semantics.</p>
     *
     * @return {@code true} if the section was cached and updated in place; {@code false} if uncached
     */
    public boolean updateBlock(UUID worldId, int blockX, int blockY, int blockZ, byte opacity) {
        WorldTable wt = getWorldTable(worldId);
        if (wt == null) {
            return false;
        }
        return wt.updateBlock(blockX, blockY, blockZ, opacity);
    }

    /**
     * Marks the section containing {@code (blockX, blockY, blockZ)} dirty for re-capture
     * (plus vertical neighbor sections at section boundaries to cover 2-block doors).
     */
    public void markBlockDirty(UUID worldId, int blockX, int blockY, int blockZ) {
        WorldTable wt = getWorldTable(worldId);
        if (wt == null) {
            return;
        }
        int cx = blockX >> 4;
        int sy = blockY >> 4;
        int cz = blockZ >> 4;
        wt.markSectionDirty(cx, sy, cz);

        int localY = blockY & 15;
        if (localY == 0) {
            wt.markSectionDirty(cx, sy - 1, cz);
        } else if (localY == 15) {
            wt.markSectionDirty(cx, sy + 1, cz);
        }
    }

    public void markSectionDirty(UUID worldId, int chunkX, int sectionY, int chunkZ) {
        WorldTable wt = getWorldTable(worldId);
        if (wt != null) {
            wt.markSectionDirty(chunkX, sectionY, chunkZ);
        }
    }

    /**
     * Evicts every cached section for an unloaded chunk (called on {@code ChunkUnloadEvent}).
     */
    public void evictChunk(UUID worldId, int chunkX, int chunkZ) {
        WorldTable wt = getWorldTable(worldId);
        if (wt != null) {
            wt.evictChunk(chunkX, chunkZ);
        }
    }

    /**
     * Evicts the entire world table (called on {@code WorldUnloadEvent}).
     */
    public void evictWorld(UUID worldId) {
        if (worldId != null) {
            worlds.remove(worldId);
        }
    }

    /**
     * Captures missing or dirty 16x16x16 sections for a loaded chunk up to {@code remainingBudget}.
     *
     * <p><b>Must be called strictly on the main server thread.</b></p>
     */
    public int ensureSectionsForChunk(World world, int chunkX, int chunkZ,
                                      int minSectionY, int maxSectionY,
                                      Map<Long, ChunkSnapshot> roundChunkCache,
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

        WorldTable wt = getOrCreateWorld(worldId, worldMinSection, worldMaxSection);
        long chunkKey = packChunkKey(chunkX, chunkZ);
        long now = System.currentTimeMillis();
        int captured = 0;
        ChunkSnapshot chunkSnapshot = null;
        boolean triedChunkLoad = false;

        for (int sy = clampedMin; sy <= clampedMax; sy++) {
            BlockSection existing = wt.getSection(chunkX, sy, chunkZ);
            boolean dirty = wt.isSectionDirty(chunkX, sy, chunkZ);
            if (existing != null && !dirty) {
                existing.touch(now);
                continue;
            }
            if (captured >= remainingBudget) {
                break;
            }

            if (!triedChunkLoad) {
                triedChunkLoad = true;
                chunkSnapshot = roundChunkCache.get(chunkKey);
                if (chunkSnapshot == null) {
                    if (!world.isChunkLoaded(chunkX, chunkZ)) {
                        return captured;
                    }
                    Chunk chunk = world.getChunkAt(chunkX, chunkZ);
                    chunkSnapshot = chunk.getChunkSnapshot(false, false, false);
                    roundChunkCache.put(chunkKey, chunkSnapshot);
                }
            }
            if (chunkSnapshot == null) {
                return captured;
            }

            BlockSection capturedSection = captureSection(chunkSnapshot, sy, worldMinSection, now);
            wt.putSection(chunkX, sy, chunkZ, capturedSection);
            wt.clearSectionDirty(chunkX, sy, chunkZ);
            captured++;
        }
        return captured;
    }

    private static BlockSection captureSection(ChunkSnapshot snapshot, int sectionY,
                                               int worldMinSection, long now) {
        int sectionIdx = sectionY - worldMinSection;
        if (sectionIdx >= 0 && snapshot.isSectionEmpty(sectionIdx)) {
            return new BlockSection(null, TRANSPARENT, now);
        }

        int baseY = sectionY << 4;
        byte[] blocks = null;
        int opaqueCount = 0;

        for (int ly = 0; ly < 16; ly++) {
            int worldY = baseY + ly;
            int yOffset = ly << 8;
            for (int lz = 0; lz < 16; lz++) {
                int yzOffset = yOffset | (lz << 4);
                for (int lx = 0; lx < 16; lx++) {
                    Material material = snapshot.getBlockType(lx, worldY, lz);
                    byte opacity = BlockOpacityClassifier.classify(snapshot, material, lx, worldY, lz);
                    if (opacity == OPAQUE) {
                        opaqueCount++;
                        if (blocks == null) {
                            blocks = new byte[SECTION_VOLUME];
                        }
                        blocks[yzOffset | lx] = OPAQUE;
                    }
                }
            }
        }

        if (opaqueCount == 0) {
            return new BlockSection(null, TRANSPARENT, now);
        }
        if (opaqueCount == SECTION_VOLUME) {
            return new BlockSection(null, OPAQUE, now);
        }
        return new BlockSection(blocks, TRANSPARENT, now);
    }

    /**
     * Prunes sections that have not been touched within {@code maxAgeMillis}.
     */
    public int pruneStaleSections(long maxAgeMillis) {
        long cutoff = System.currentTimeMillis() - Math.max(0L, maxAgeMillis);
        int removed = 0;
        for (WorldTable wt : worlds.values()) {
            removed += wt.pruneStale(cutoff);
        }
        return removed;
    }

    public int getCachedSectionCount() {
        int total = 0;
        for (WorldTable wt : worlds.values()) {
            total += wt.getCachedSectionCount();
        }
        return total;
    }

    public int getDirtySectionCount() {
        int total = 0;
        for (WorldTable wt : worlds.values()) {
            total += wt.getDirtySectionCount();
        }
        return total;
    }

    public int getCachedChunkCount() {
        int total = 0;
        for (WorldTable wt : worlds.values()) {
            total += wt.getCachedChunkCount();
        }
        return total;
    }

    public boolean hasSection(UUID worldId, int chunkX, int sectionY, int chunkZ) {
        return getSection(worldId, chunkX, sectionY, chunkZ) != null;
    }

    public boolean isSectionDirty(UUID worldId, int chunkX, int sectionY, int chunkZ) {
        WorldTable wt = getWorldTable(worldId);
        return wt != null && wt.isSectionDirty(chunkX, sectionY, chunkZ);
    }

    public void clear() {
        worlds.clear();
    }

    private WorldTable getOrCreateWorld(UUID worldId, int minSectionY, int maxSectionY) {
        WorldTable existing = worlds.get(worldId);
        if (existing != null) {
            return existing;
        }
        WorldTable created = new WorldTable(minSectionY, maxSectionY);
        WorldTable prev = worlds.putIfAbsent(worldId, created);
        return prev != null ? prev : created;
    }

    /* ------------------------------------------------------------------ */
    /* Per-world lock-free primitive ChunkColumn table                     */
    /* ------------------------------------------------------------------ */

    public static final class WorldTable {

        private final Object writeLock = new Object();
        private final int minSectionY;
        private final int maxSectionY;
        private final Set<Long> dirtySections = ConcurrentHashMap.newKeySet();

        @SuppressWarnings("unused") // Accessed via WORLD_TABLE_HANDLE
        private ChunkTable table;

        private int liveChunks;
        private int usedSlots;

        WorldTable(int minSectionY, int maxSectionY) {
            this.minSectionY = Math.min(minSectionY, DEFAULT_MIN_SECTION_Y);
            this.maxSectionY = Math.max(maxSectionY, DEFAULT_MAX_SECTION_Y);
            WORLD_TABLE_HANDLE.setRelease(this, new ChunkTable(64));
        }

        public BlockSection getSection(int chunkX, int sectionY, int chunkZ) {
            ChunkColumn column = getColumn(chunkX, chunkZ);
            return column == null ? null : column.getSection(sectionY);
        }

        public byte getOpacity(int blockX, int blockY, int blockZ, byte missingDefault) {
            BlockSection section = getSection(blockX >> 4, blockY >> 4, blockZ >> 4);
            if (section == null) {
                return missingDefault;
            }
            return section.getOpacity(blockX & 15, blockY & 15, blockZ & 15);
        }

        public ChunkColumn getColumn(int chunkX, int chunkZ) {
            long key = packChunkKey(chunkX, chunkZ);
            if (key == KEY_EMPTY || key == KEY_TOMBSTONE) {
                return null;
            }
            ChunkTable current = (ChunkTable) WORLD_TABLE_HANDLE.getAcquire(this);
            int mask = current.mask;
            int slot = mixChunkKey(key) & mask;
            while (true) {
                long k = (long) LONG_ARRAY_HANDLE.getAcquire(current.keys, slot);
                if (k == KEY_EMPTY) {
                    return null;
                }
                if (k == key) {
                    return (ChunkColumn) COLUMN_ARRAY_HANDLE.getAcquire(current.columns, slot);
                }
                slot = (slot + 1) & mask;
            }
        }

        void putSection(int chunkX, int sectionY, int chunkZ, BlockSection section) {
            synchronized (writeLock) {
                ChunkColumn column = getOrCreateColumnLocked(chunkX, chunkZ, sectionY);
                if (column == null) {
                    return;
                }
                if (!column.covers(sectionY)) {
                    column = column.expandToCover(sectionY);
                    putColumnLocked(packChunkKey(chunkX, chunkZ), column);
                }
                column.setSection(sectionY, section);
                dirtySections.remove(packDirtyKey(chunkX, sectionY, chunkZ));
            }
        }

        boolean updateBlock(int blockX, int blockY, int blockZ, byte opacity) {
            int cx = blockX >> 4;
            int sy = blockY >> 4;
            int cz = blockZ >> 4;
            synchronized (writeLock) {
                ChunkColumn column = getColumn(cx, cz);
                if (column == null) {
                    return false;
                }
                BlockSection section = column.getSection(sy);
                if (section == null) {
                    return false;
                }
                section.setOpacity(blockX & 15, blockY & 15, blockZ & 15, opacity, System.currentTimeMillis());
                return true;
            }
        }

        void markSectionDirty(int chunkX, int sectionY, int chunkZ) {
            BlockSection section = getSection(chunkX, sectionY, chunkZ);
            if (section != null) {
                dirtySections.add(packDirtyKey(chunkX, sectionY, chunkZ));
            }
        }

        boolean isSectionDirty(int chunkX, int sectionY, int chunkZ) {
            return dirtySections.contains(packDirtyKey(chunkX, sectionY, chunkZ));
        }

        void clearSectionDirty(int chunkX, int sectionY, int chunkZ) {
            dirtySections.remove(packDirtyKey(chunkX, sectionY, chunkZ));
        }

        void evictChunk(int chunkX, int chunkZ) {
            long key = packChunkKey(chunkX, chunkZ);
            if (key == KEY_EMPTY || key == KEY_TOMBSTONE) {
                return;
            }
            synchronized (writeLock) {
                ChunkTable current = (ChunkTable) WORLD_TABLE_HANDLE.getAcquire(this);
                int mask = current.mask;
                int slot = mixChunkKey(key) & mask;
                while (true) {
                    long k = (long) LONG_ARRAY_HANDLE.getAcquire(current.keys, slot);
                    if (k == KEY_EMPTY) {
                        return;
                    }
                    if (k == key) {
                        ChunkColumn removed = (ChunkColumn) COLUMN_ARRAY_HANDLE.getAcquire(current.columns, slot);
                        COLUMN_ARRAY_HANDLE.setRelease(current.columns, slot, null);
                        LONG_ARRAY_HANDLE.setRelease(current.keys, slot, KEY_TOMBSTONE);
                        liveChunks = Math.max(0, liveChunks - 1);
                        if (removed != null) {
                            clearDirtyForColumn(chunkX, chunkZ, removed);
                        }
                        maybeCompactLocked(current);
                        return;
                    }
                    slot = (slot + 1) & mask;
                }
            }
        }

        int pruneStale(long cutoffMillis) {
            int removedSections = 0;
            synchronized (writeLock) {
                ChunkTable current = (ChunkTable) WORLD_TABLE_HANDLE.getAcquire(this);
                for (int i = 0; i < current.keys.length; i++) {
                    long k = current.keys[i];
                    if (k == KEY_EMPTY || k == KEY_TOMBSTONE) {
                        continue;
                    }
                    ChunkColumn col = current.columns[i];
                    if (col == null) {
                        continue;
                    }
                    int cx = (int) (k >> 32);
                    int cz = (int) k;
                    int pruned = col.pruneStale(cutoffMillis, dirtySections, cx, cz);
                    removedSections += pruned;
                    if (col.isEmpty()) {
                        COLUMN_ARRAY_HANDLE.setRelease(current.columns, i, null);
                        LONG_ARRAY_HANDLE.setRelease(current.keys, i, KEY_TOMBSTONE);
                        liveChunks = Math.max(0, liveChunks - 1);
                    }
                }
                maybeCompactLocked(current);
            }
            return removedSections;
        }

        int getCachedSectionCount() {
            ChunkTable current = (ChunkTable) WORLD_TABLE_HANDLE.getAcquire(this);
            int count = 0;
            for (int i = 0; i < current.columns.length; i++) {
                ChunkColumn col = (ChunkColumn) COLUMN_ARRAY_HANDLE.getAcquire(current.columns, i);
                if (col != null) {
                    count += col.countPresentSections();
                }
            }
            return count;
        }

        int getCachedChunkCount() {
            synchronized (writeLock) {
                return liveChunks;
            }
        }

        int getDirtySectionCount() {
            return dirtySections.size();
        }

        private ChunkColumn getOrCreateColumnLocked(int chunkX, int chunkZ, int sectionY) {
            long key = packChunkKey(chunkX, chunkZ);
            if (key == KEY_EMPTY || key == KEY_TOMBSTONE) {
                return null;
            }
            ChunkColumn existing = getColumn(chunkX, chunkZ);
            if (existing != null) {
                return existing;
            }
            int minSy = Math.min(minSectionY, sectionY);
            int maxSy = Math.max(maxSectionY, sectionY);
            ChunkColumn created = new ChunkColumn(minSy, maxSy);
            putColumnLocked(key, created);
            return created;
        }

        private void putColumnLocked(long key, ChunkColumn column) {
            ChunkTable current = (ChunkTable) WORLD_TABLE_HANDLE.getAcquire(this);
            int mask = current.mask;
            int slot = mixChunkKey(key) & mask;
            while (true) {
                long k = current.keys[slot];
                if (k == key) {
                    COLUMN_ARRAY_HANDLE.setRelease(current.columns, slot, column);
                    return;
                }
                if (k == KEY_EMPTY) {
                    break;
                }
                slot = (slot + 1) & mask;
            }

            if ((usedSlots + 1) * 10 >= current.keys.length * 6) {
                int targetCap = current.keys.length;
                if ((liveChunks + 1) * 10 >= targetCap * 5) {
                    targetCap <<= 1;
                }
                rebuildTableLocked(current, targetCap, key, column);
                return;
            }

            // Publish value before key with release semantics so readers acquiring key always observe column.
            COLUMN_ARRAY_HANDLE.setRelease(current.columns, slot, column);
            LONG_ARRAY_HANDLE.setRelease(current.keys, slot, key);
            liveChunks++;
            usedSlots++;
        }

        private void maybeCompactLocked(ChunkTable current) {
            int tombstones = usedSlots - liveChunks;
            if (tombstones > 32 && tombstones * 2 >= current.keys.length) {
                int targetCap = Math.max(64, Integer.highestOneBit(Math.max(32, liveChunks * 3)) << 1);
                rebuildTableLocked(current, targetCap, KEY_EMPTY, null);
            }
        }

        private void rebuildTableLocked(ChunkTable oldTable, int newCapacity, long extraKey, ChunkColumn extraCol) {
            ChunkTable next = new ChunkTable(newCapacity);
            int mask = next.mask;
            int live = 0;

            for (int i = 0; i < oldTable.keys.length; i++) {
                long k = oldTable.keys[i];
                if (k == KEY_EMPTY || k == KEY_TOMBSTONE) {
                    continue;
                }
                ChunkColumn col = oldTable.columns[i];
                if (col == null) {
                    continue;
                }
                insertPlain(next, mask, k, col);
                live++;
            }
            if (extraKey != KEY_EMPTY && extraCol != null) {
                insertPlain(next, mask, extraKey, extraCol);
                live++;
            }

            liveChunks = live;
            usedSlots = live;
            WORLD_TABLE_HANDLE.setRelease(this, next);
        }

        private static void insertPlain(ChunkTable target, int mask, long key, ChunkColumn col) {
            int slot = mixChunkKey(key) & mask;
            while (target.keys[slot] != KEY_EMPTY) {
                slot = (slot + 1) & mask;
            }
            target.keys[slot] = key;
            target.columns[slot] = col;
        }

        private void clearDirtyForColumn(int chunkX, int chunkZ, ChunkColumn column) {
            int maxSy = column.minSectionY + column.sections.length - 1;
            for (int sy = column.minSectionY; sy <= maxSy; sy++) {
                dirtySections.remove(packDirtyKey(chunkX, sy, chunkZ));
            }
        }

        private static long packDirtyKey(int chunkX, int sectionY, int chunkZ) {
            // 24 bits chunkX, 16 bits sectionY, 24 bits chunkZ (covers +/- 8.3M chunks = +/- 134M blocks)
            return (((long) (chunkX & 0xFFFFFF)) << 40)
                    | (((long) (sectionY & 0xFFFF)) << 24)
                    | (chunkZ & 0xFFFFFFL);
        }
    }

    private static final class ChunkTable {
        final long[] keys;
        final ChunkColumn[] columns;
        final int mask;

        ChunkTable(int capacity) {
            int cap = Integer.highestOneBit(Math.max(16, capacity - 1)) << 1;
            this.keys = new long[cap];
            Arrays.fill(this.keys, KEY_EMPTY);
            this.columns = new ChunkColumn[cap];
            this.mask = cap - 1;
        }
    }

    /**
     * Vertical column of 16x16x16 {@link BlockSection} entries for one chunk.
     */
    public static final class ChunkColumn {
        final int minSectionY;
        final BlockSection[] sections;

        ChunkColumn(int minSectionY, int maxSectionY) {
            this.minSectionY = minSectionY;
            this.sections = new BlockSection[Math.max(1, maxSectionY - minSectionY + 1)];
        }

        private ChunkColumn(int minSectionY, BlockSection[] sections) {
            this.minSectionY = minSectionY;
            this.sections = sections;
        }

        boolean covers(int sectionY) {
            int idx = sectionY - minSectionY;
            return idx >= 0 && idx < sections.length;
        }

        public BlockSection getSection(int sectionY) {
            int idx = sectionY - minSectionY;
            if (idx < 0 || idx >= sections.length) {
                return null;
            }
            return (BlockSection) SECTION_ARRAY_HANDLE.getAcquire(sections, idx);
        }

        void setSection(int sectionY, BlockSection section) {
            int idx = sectionY - minSectionY;
            if (idx >= 0 && idx < sections.length) {
                SECTION_ARRAY_HANDLE.setRelease(sections, idx, section);
            }
        }

        ChunkColumn expandToCover(int sectionY) {
            int newMin = Math.min(minSectionY, sectionY);
            int newMax = Math.max(minSectionY + sections.length - 1, sectionY);
            BlockSection[] next = new BlockSection[newMax - newMin + 1];
            System.arraycopy(sections, 0, next, minSectionY - newMin, sections.length);
            return new ChunkColumn(newMin, next);
        }

        int pruneStale(long cutoffMillis, Set<Long> dirtySections, int cx, int cz) {
            int removed = 0;
            for (int i = 0; i < sections.length; i++) {
                BlockSection sec = sections[i];
                if (sec != null && sec.lastAccessMillis() < cutoffMillis) {
                    SECTION_ARRAY_HANDLE.setRelease(sections, i, null);
                    dirtySections.remove(WorldTable.packDirtyKey(cx, minSectionY + i, cz));
                    removed++;
                }
            }
            return removed;
        }

        boolean isEmpty() {
            for (BlockSection sec : sections) {
                if (sec != null) {
                    return false;
                }
            }
            return true;
        }

        int countPresentSections() {
            int count = 0;
            for (int i = 0; i < sections.length; i++) {
                if (SECTION_ARRAY_HANDLE.getAcquire(sections, i) != null) {
                    count++;
                }
            }
            return count;
        }
    }

    /**
     * Single 16x16x16 chunk section backed by {@code byte[4096]} (or uniform sentinel when all
     * blocks share the same opacity), published and read with {@link VarHandle} acquire/release.
     */
    public static final class BlockSection {
        @SuppressWarnings("unused") // Accessed via SECTION_BLOCKS_HANDLE
        private byte[] blocks;

        @SuppressWarnings("unused") // Accessed via SECTION_UNIFORM_HANDLE
        private byte uniformOpacity;

        @SuppressWarnings("unused") // Accessed via SECTION_ACCESS_HANDLE
        private long lastAccessMillis;

        BlockSection(byte[] blocks, byte uniformOpacity, long nowMillis) {
            SECTION_UNIFORM_HANDLE.setRelease(this, uniformOpacity);
            SECTION_BLOCKS_HANDLE.setRelease(this, blocks);
            SECTION_ACCESS_HANDLE.setRelease(this, nowMillis);
        }

        /**
         * Reads block opacity at section-local coordinates {@code (lx, ly, lz)} in {@code [0, 15]}
         * with acquire visibility and zero allocation.
         */
        public byte getOpacity(int lx, int ly, int lz) {
            byte[] data = (byte[]) SECTION_BLOCKS_HANDLE.getAcquire(this);
            if (data == null) {
                return (byte) SECTION_UNIFORM_HANDLE.getAcquire(this);
            }
            return (byte) BYTE_ARRAY_HANDLE.getAcquire(data, ((ly & 15) << 8) | ((lz & 15) << 4) | (lx & 15));
        }

        public boolean isOpaque(int lx, int ly, int lz) {
            return getOpacity(lx, ly, lz) == OPAQUE;
        }

        /**
         * Updates a single voxel in place with release visibility (caller holds write lock).
         */
        void setOpacity(int lx, int ly, int lz, byte opacity, long nowMillis) {
            int idx = ((ly & 15) << 8) | ((lz & 15) << 4) | (lx & 15);
            byte[] data = (byte[]) SECTION_BLOCKS_HANDLE.getAcquire(this);
            if (data == null) {
                byte currentUniform = (byte) SECTION_UNIFORM_HANDLE.getAcquire(this);
                if (currentUniform == opacity) {
                    touch(nowMillis);
                    return;
                }
                byte[] promoted = new byte[SECTION_VOLUME];
                if (currentUniform != 0) {
                    Arrays.fill(promoted, currentUniform);
                }
                promoted[idx] = opacity;
                SECTION_BLOCKS_HANDLE.setRelease(this, promoted);
            } else {
                BYTE_ARRAY_HANDLE.setRelease(data, idx, opacity);
            }
            touch(nowMillis);
        }

        void touch(long nowMillis) {
            SECTION_ACCESS_HANDLE.setRelease(this, nowMillis);
        }

        long lastAccessMillis() {
            return (long) SECTION_ACCESS_HANDLE.getAcquire(this);
        }

        /** Visible for testing: returns whether this section has materialized a {@code byte[4096]} array. */
        public boolean isMaterialized() {
            return SECTION_BLOCKS_HANDLE.getAcquire(this) != null;
        }
    }
}

package com.bakicode.antiespfreecam.esp;

import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

final class WorldBlockCacheTest {

    @Test
    void byteArraySectionPutUpdateAndVarHandleVisibility() {
        WorldBlockCache cache = new WorldBlockCache();
        UUID world = UUID.randomUUID();

        byte[] section = new byte[4096];
        section[WorldBlockCache.sectionIndex(3, 4, 5)] = WorldBlockCache.OPAQUE;
        cache.putSection(world, 0, 4, 0, section);

        assertTrue(cache.isOpaque(world, 3, 68, 5, false));
        assertFalse(cache.isOpaque(world, 4, 68, 5, false));

        // In-place O(1) VarHandle release write (e.g. BlockBreakEvent)
        assertTrue(cache.updateBlock(world, 3, 68, 5, WorldBlockCache.TRANSPARENT));
        assertFalse(cache.isOpaque(world, 3, 68, 5, false));

        // In-place O(1) VarHandle release write (e.g. BlockPlaceEvent)
        assertTrue(cache.updateBlock(world, 4, 68, 5, WorldBlockCache.OPAQUE));
        assertTrue(cache.isOpaque(world, 4, 68, 5, false));
    }

    @Test
    void uniformSectionPromotesToByte4096OnMutation() {
        WorldBlockCache cache = new WorldBlockCache();
        UUID world = UUID.randomUUID();

        cache.putUniformSection(world, 1, 4, 2, WorldBlockCache.TRANSPARENT);
        WorldBlockCache.BlockSection sec = cache.getSection(world, 1, 4, 2);
        assertNotNull(sec);
        assertFalse(sec.isMaterialized());
        assertFalse(cache.isOpaque(world, 16 + 2, 64 + 3, 32 + 4, false));

        // Mutating one block promotes uniform section to byte[4096]
        assertTrue(cache.updateBlock(world, 16 + 2, 64 + 3, 32 + 4, WorldBlockCache.OPAQUE));
        assertTrue(sec.isMaterialized());
        assertTrue(cache.isOpaque(world, 16 + 2, 64 + 3, 32 + 4, false));
        assertFalse(cache.isOpaque(world, 16 + 3, 64 + 3, 32 + 4, false));
    }

    @Test
    void dirtyInvalidationMarksBoundarySectionsForTwoBlockDoors() {
        WorldBlockCache cache = new WorldBlockCache();
        UUID world = UUID.randomUUID();

        cache.putUniformSection(world, 0, 3, 0, WorldBlockCache.TRANSPARENT);
        cache.putUniformSection(world, 0, 4, 0, WorldBlockCache.TRANSPARENT);
        cache.putUniformSection(world, 0, 5, 0, WorldBlockCache.TRANSPARENT);

        // Y=64 has localY=0 -> marks section 4 and section 3 dirty
        cache.markBlockDirty(world, 5, 64, 5);
        assertTrue(cache.isSectionDirty(world, 0, 4, 0));
        assertTrue(cache.isSectionDirty(world, 0, 3, 0));
        assertFalse(cache.isSectionDirty(world, 0, 5, 0));

        // Y=79 has localY=15 -> marks section 4 and section 5 dirty
        cache.markBlockDirty(world, 5, 79, 5);
        assertTrue(cache.isSectionDirty(world, 0, 5, 0));
        assertEquals(3, cache.getDirtySectionCount());
    }

    @Test
    void chunkUnloadAndWorldUnloadEvictProperly() {
        WorldBlockCache cache = new WorldBlockCache();
        UUID worldA = UUID.randomUUID();
        UUID worldB = UUID.randomUUID();

        cache.putUniformSection(worldA, 2, 4, 3, WorldBlockCache.OPAQUE);
        cache.putUniformSection(worldA, 3, 4, 3, WorldBlockCache.OPAQUE);
        cache.putUniformSection(worldB, 2, 4, 3, WorldBlockCache.OPAQUE);
        cache.markBlockDirty(worldA, 35, 66, 50);

        assertEquals(3, cache.getCachedSectionCount());
        assertEquals(1, cache.getDirtySectionCount());

        // ChunkUnloadEvent evicts only (2, 3) in worldA and its dirty entry
        cache.evictChunk(worldA, 2, 3);
        assertFalse(cache.hasSection(worldA, 2, 4, 3));
        assertTrue(cache.hasSection(worldA, 3, 4, 3));
        assertTrue(cache.hasSection(worldB, 2, 4, 3));
        assertEquals(0, cache.getDirtySectionCount());
        assertEquals(WorldBlockCache.MISSING, cache.getOpacity(worldA, 35, 66, 50, WorldBlockCache.MISSING));

        // WorldUnloadEvent evicts worldA without affecting worldB
        cache.evictWorld(worldA);
        assertFalse(cache.hasSection(worldA, 3, 4, 3));
        assertTrue(cache.hasSection(worldB, 2, 4, 3));
        assertEquals(1, cache.getCachedSectionCount());
    }

    @Test
    void tableResizeAndConcurrentVarHandleReadWriteSafety() throws Exception {
        WorldBlockCache cache = new WorldBlockCache();
        UUID world = UUID.randomUUID();

        // Populate enough chunks to force multiple primitive ChunkTable resizes and compactions
        for (int cx = -10; cx <= 10; cx++) {
            for (int cz = -5; cz <= 5; cz++) {
                cache.putUniformSection(world, cx, 4, cz, WorldBlockCache.TRANSPARENT);
            }
        }
        assertEquals(21 * 11, cache.getCachedChunkCount());

        // Evict half the chunks to exercise tombstones + compaction
        for (int cx = -10; cx < 0; cx++) {
            for (int cz = -5; cz <= 5; cz++) {
                cache.evictChunk(world, cx, cz);
            }
        }
        assertEquals(11 * 11, cache.getCachedChunkCount());
        assertFalse(cache.hasSection(world, -5, 4, 0));
        assertTrue(cache.hasSection(world, 5, 4, 0));

        // Concurrent reader threads reading lock-free while main writer flips voxel states
        AtomicBoolean failed = new AtomicBoolean(false);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            Future<?> writer = pool.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < 4000; i++) {
                        byte op = (i & 1) == 0 ? WorldBlockCache.OPAQUE : WorldBlockCache.TRANSPARENT;
                        cache.updateBlock(world, 5 * 16 + (i & 15), 64 + ((i >>> 4) & 15), (i >>> 8) & 15, op);
                        if ((i & 255) == 0) {
                            cache.putUniformSection(world, 50 + (i >>> 8), 4, 0, WorldBlockCache.OPAQUE);
                        }
                    }
                } catch (Throwable t) {
                    failed.set(true);
                }
            });

            Future<?>[] readers = new Future<?>[3];
            for (int r = 0; r < readers.length; r++) {
                readers[r] = pool.submit(() -> {
                    try {
                        start.await();
                        for (int i = 0; i < 10000; i++) {
                            byte v = cache.getOpacity(world, 5 * 16 + (i & 15), 64 + ((i >>> 4) & 15), (i >>> 8) & 15, WorldBlockCache.MISSING);
                            if (v != WorldBlockCache.TRANSPARENT && v != WorldBlockCache.OPAQUE) {
                                failed.set(true);
                                break;
                            }
                        }
                    } catch (Throwable t) {
                        failed.set(true);
                    }
                });
            }

            start.countDown();
            writer.get(5, TimeUnit.SECONDS);
            for (Future<?> reader : readers) {
                reader.get(5, TimeUnit.SECONDS);
            }
            assertFalse(failed.get(), "Concurrent lock-free reads observed invalid state");
        } finally {
            pool.shutdownNow();
        }
    }
}

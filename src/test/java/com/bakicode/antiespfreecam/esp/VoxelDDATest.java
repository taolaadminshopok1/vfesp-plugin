package com.bakicode.antiespfreecam.esp;

import com.bakicode.antiespfreecam.util.BoundingBoxSampler;
import org.bukkit.Material;
import org.bukkit.block.data.Openable;
import org.bukkit.block.data.type.Slab;
import org.bukkit.entity.Pose;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class VoxelDDATest {

    private static WorldBlockCache createOpenWorld(UUID worldId, int minCx, int maxCx, int minCz, int maxCz) {
        WorldBlockCache cache = new WorldBlockCache();
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                cache.putUniformSection(worldId, cx, 4, cz, WorldBlockCache.TRANSPARENT);
            }
        }
        return cache;
    }

    @Test
    void exact121PoseEyeHeightsAndScaling() {
        assertEquals(1.62D, VoxelDDA.eyeHeightForPose(Pose.STANDING), 1.0E-6D);
        assertEquals(1.27D, VoxelDDA.eyeHeightForPose(Pose.SNEAKING), 1.0E-6D);
        assertEquals(0.40D, VoxelDDA.eyeHeightForPose(Pose.SWIMMING), 1.0E-6D);
        assertEquals(0.40D, VoxelDDA.eyeHeightForPose(Pose.FALL_FLYING), 1.0E-6D);
        assertEquals(0.40D, VoxelDDA.eyeHeightForPose(Pose.SPIN_ATTACK), 1.0E-6D);
        assertEquals(0.81D, VoxelDDA.eyeHeightForPose(Pose.STANDING, 0.5D), 1.0E-6D);
        assertEquals(2.54D, VoxelDDA.eyeHeightForPose(Pose.SNEAKING, 2.0D), 1.0E-6D);
    }

    @Test
    void transparentBlocksAreNotOccluding() {
        assertTrue(BlockOpacityClassifier.isTransparentMaterialName("GLASS"));
        assertTrue(BlockOpacityClassifier.isTransparentMaterialName("TINTED_GLASS"));
        assertTrue(BlockOpacityClassifier.isTransparentMaterialName("WHITE_STAINED_GLASS"));
        assertTrue(BlockOpacityClassifier.isTransparentMaterialName("GLASS_PANE"));
        assertTrue(BlockOpacityClassifier.isTransparentMaterialName("WATER"));
        assertTrue(BlockOpacityClassifier.isTransparentMaterialName("LAVA"));
        assertTrue(BlockOpacityClassifier.isTransparentMaterialName("OAK_SLAB"));
        assertTrue(BlockOpacityClassifier.isTransparentMaterialName("STONE_STAIRS"));
        assertTrue(BlockOpacityClassifier.isTransparentMaterialName("OAK_FENCE"));
        assertTrue(BlockOpacityClassifier.isTransparentMaterialName("OAK_FENCE_GATE"));
        assertTrue(BlockOpacityClassifier.isTransparentMaterialName("COBBLESTONE_WALL"));
        assertTrue(BlockOpacityClassifier.isTransparentMaterialName("OAK_LEAVES"));
        assertTrue(BlockOpacityClassifier.isTransparentMaterialName("COPPER_GRATE"));
        assertTrue(BlockOpacityClassifier.isTransparentMaterialName("IRON_BARS"));

        assertFalse(BlockOpacityClassifier.isTransparentMaterialName("STONE"));
        assertFalse(BlockOpacityClassifier.isTransparentMaterialName("OBSIDIAN"));
        assertFalse(BlockOpacityClassifier.isTransparentMaterialName("DEEPSLATE"));

        // Verify Material-level classification for glass, water, lava, slabs, stairs, fences
        assertEquals(WorldBlockCache.TRANSPARENT, BlockOpacityClassifier.classifyMaterial(Material.GLASS));
        assertEquals(WorldBlockCache.TRANSPARENT, BlockOpacityClassifier.classifyMaterial(Material.WATER));
        assertEquals(WorldBlockCache.TRANSPARENT, BlockOpacityClassifier.classifyMaterial(Material.LAVA));
        assertEquals(WorldBlockCache.TRANSPARENT, BlockOpacityClassifier.classifyMaterial(Material.OAK_SLAB));
        assertEquals(WorldBlockCache.TRANSPARENT, BlockOpacityClassifier.classifyMaterial(Material.OAK_STAIRS));
        assertEquals(WorldBlockCache.TRANSPARENT, BlockOpacityClassifier.classifyMaterial(Material.OAK_FENCE));
        assertEquals(WorldBlockCache.OPAQUE, BlockOpacityClassifier.classifyMaterial(Material.STONE));

        // Single slab is transparent; double slab is opaque
        Slab singleSlab = Mockito.mock(Slab.class);
        Mockito.when(singleSlab.getType()).thenReturn(Slab.Type.BOTTOM);
        assertEquals(WorldBlockCache.TRANSPARENT,
                BlockOpacityClassifier.classifyWithBlockData(Material.OAK_SLAB, singleSlab));

        Slab doubleSlab = Mockito.mock(Slab.class);
        Mockito.when(doubleSlab.getType()).thenReturn(Slab.Type.DOUBLE);
        assertEquals(WorldBlockCache.OPAQUE,
                BlockOpacityClassifier.classifyWithBlockData(Material.OAK_SLAB, doubleSlab));

        // Open solid door is transparent; closed solid door is opaque
        Openable openDoor = Mockito.mock(Openable.class);
        Mockito.when(openDoor.isOpen()).thenReturn(true);
        assertEquals(WorldBlockCache.TRANSPARENT,
                BlockOpacityClassifier.classifyWithBlockData(Material.SPRUCE_DOOR, openDoor));

        Openable closedDoor = Mockito.mock(Openable.class);
        Mockito.when(closedDoor.isOpen()).thenReturn(false);
        assertEquals(WorldBlockCache.OPAQUE,
                BlockOpacityClassifier.classifyWithBlockData(Material.SPRUCE_DOOR, closedDoor));
    }

    @Test
    void multiPointDdaOccludesBehindSolidWallAndAllowsTransparentWindowAndCornerPeek() {
        UUID world = UUID.randomUUID();
        WorldBlockCache cache = createOpenWorld(world, -1, 2, -1, 2);
        VoxelDDA dda = new VoxelDDA(cache);

        // Build solid 5x4 stone wall at X = 5, Y = 64..67, Z = 0..4
        for (int y = 64; y <= 67; y++) {
            for (int z = 0; z <= 4; z++) {
                cache.updateBlock(world, 5, y, z, WorldBlockCache.OPAQUE);
            }
        }

        // Target player centered at (10.5, 64.0..65.8, 2.5) behind the wall
        BoundingBoxSampler.Sample sample = BoundingBoxSampler.threadLocalSample();
        sample.setObserver(1.5D, 64.0D + VoxelDDA.EYE_HEIGHT_STANDING, 2.5D);
        BoundingBoxSampler.sampleEntity(10.2D, 64.0D, 2.2D, 10.8D, 65.8D, 2.8D,
                64.0D + VoxelDDA.EYE_HEIGHT_STANDING, 0, 0, 0, 3.5D, 1.5D, sample);

        assertFalse(dda.traceEntity(world, 1.5D, 65.62D, 2.5D, 1.5D, 65.62D, 2.5D, false, sample),
                "Target completely behind opaque wall must be occluded");

        // Replace one block at eye height with glass (transparent) -> immediately visible
        cache.updateBlock(world, 5, 65, 2, BlockOpacityClassifier.classifyMaterial(Material.GLASS));
        assertTrue(dda.traceEntity(world, 1.5D, 65.62D, 2.5D, 1.5D, 65.62D, 2.5D, false, sample),
                "Target behind glass window must be visible");

        // Close window again, then shift target so just one AABB corner pokes past Z=4 wall edge
        cache.updateBlock(world, 5, 65, 2, WorldBlockCache.OPAQUE);
        sample.setObserver(1.5D, 65.62D, 4.9D);
        BoundingBoxSampler.sampleEntity(10.2D, 64.0D, 4.7D, 10.8D, 65.8D, 5.3D,
                65.62D, 0, 0, 0, 3.5D, 1.5D, sample);
        assertTrue(dda.traceEntity(world, 1.5D, 65.62D, 4.9D, 1.5D, 65.62D, 4.9D, false, sample),
                "Target peeking AABB corner past wall edge must be visible");
    }

    @Test
    void velocityPeekLeadPreventsPopInWithoutAllowingWallPhaseExploit() {
        UUID world = UUID.randomUUID();
        WorldBlockCache cache = createOpenWorld(world, -1, 2, -1, 2);
        VoxelDDA dda = new VoxelDDA(cache);

        // Build corner wall along X = 5 for Z = -3..4, Y = 64..67 (open air at Z >= 5)
        for (int y = 64; y <= 67; y++) {
            for (int z = -3; z <= 4; z++) {
                cache.updateBlock(world, 5, y, z, WorldBlockCache.OPAQUE);
            }
        }

        // Observer stands at X=3.5, Z=4.4 (still occluded from target at X=10.5, Z=6.0? Check Z line:
        // line from (3.5, 4.4) to (10.5, 4.2) hits X=5 at Z=4.34 -> opaque!).
        // Place target at (10.5, 64.0..65.8, 3.5) and observer at (4.2, 65.62, 4.4) behind wall at X=5, Z=4.
        double obsX = 4.2D;
        double obsY = 65.62D;
        double obsZ = 4.4D;
        // Put extra wall at X=5, Z=5? No, open air is at Z>=5! Put target at X=10.5, Z=5.5?
        // Wait: line from (4.2, 4.4) to (10.5, 5.5) crosses X=5 at t=0.8/6.3=0.127, Z=4.4+0.127*1.1=4.54 -> inside Z=4 wall!
        // When observer strafes +Z at vz=0.25 blocks/tick for 3.5 ticks (175ms), predEyeZ = 4.4 + 0.875 = 5.275 (open air!).
        // From (4.2, 5.275) to (10.5, 5.5), Z stays >= 5.275 -> completely clear of wall at Z<=4!
        BoundingBoxSampler.Sample sample = BoundingBoxSampler.threadLocalSample();
        sample.setObserver(obsX, obsY, obsZ);
        BoundingBoxSampler.sampleEntity(10.2D, 64.0D, 5.2D, 10.8D, 65.8D, 5.8D,
                65.62D, 0, 0, 0, 3.5D, 1.5D, sample);

        // Without velocity peek lead -> still occluded behind the corner
        assertFalse(dda.traceEntity(world, obsX, obsY, obsZ, obsX, obsY, obsZ, false, sample),
                "Stationary observer behind corner should remain occluded");

        // With 175ms (3.5 ticks) strafe velocity peek lead (+0.25 b/tick in +Z -> predZ = 5.275) -> visible early!
        double predZ = obsZ + (0.25D * 3.5D);
        assertTrue(dda.traceEntity(world, obsX, obsY, obsZ, obsX, obsY, predZ, true, sample),
                "Strafing observer with 175ms velocity peek lead should reveal target before pop-in");

        // Security test: cheater sprints +X directly THROUGH the solid wall at X=5 (predX = 5.7)
        // Must NOT allow seeing target on the other side!
        double exploitPredX = 5.7D;
        assertFalse(dda.traceEntity(world, obsX, obsY, obsZ, exploitPredX, obsY, obsZ, true, sample),
                "Velocity peek lead must never tunnel through an opaque wall");
    }

    @Test
    void axisAlignedRaysAvoidNaN() {
        UUID world = UUID.randomUUID();
        WorldBlockCache cache = createOpenWorld(world, -1, 2, -1, 2);
        VoxelDDA dda = new VoxelDDA(cache);

        // Pure X axis ray (dirY == 0, dirZ == 0)
        assertTrue(dda.isRayClear(world, 0.5D, 65.5D, 0.5D, 12.5D, 65.5D, 0.5D,
                Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, true));

        cache.updateBlock(world, 6, 65, 0, WorldBlockCache.OPAQUE);
        assertFalse(dda.isRayClear(world, 0.5D, 65.5D, 0.5D, 12.5D, 65.5D, 0.5D,
                Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, true));
    }
}

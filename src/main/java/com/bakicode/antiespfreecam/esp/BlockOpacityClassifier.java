package com.bakicode.antiespfreecam.esp;

import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Openable;
import org.bukkit.block.data.type.Slab;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Classifies Minecraft blocks into transparent or opaque for occlusion raytracing.
 *
 * <p>Glass, water, lava, single slabs, stairs, fences, walls, gates, leaves, grates,
 * bars, ice, and all non-occluding blocks are treated as transparent so legitimate
 * line-of-sight peeks are never falsely occluded.</p>
 */
public final class BlockOpacityClassifier {

    public static final byte TRANSPARENT = 0;
    public static final byte OPAQUE = 1;

    private static final ConcurrentHashMap<Material, Boolean> MATERIAL_OPAQUE_CACHE = new ConcurrentHashMap<>();

    private static final Set<String> SOLID_WINDOWLESS_DOORS = Set.of(
            "SPRUCE_DOOR",
            "DARK_OAK_DOOR",
            "CRIMSON_DOOR",
            "WARPED_DOOR",
            "PALE_OAK_DOOR"
    );

    private static final Set<String> FORCED_TRANSPARENT_NAMES = Set.of(
            "AIR",
            "CAVE_AIR",
            "VOID_AIR",
            "WATER",
            "LAVA",
            "GLASS",
            "TINTED_GLASS",
            "GLASS_PANE",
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
            "LIGHT",
            "IRON_BARS",
            "CHAIN",
            "COBWEB"
    );

    private BlockOpacityClassifier() {
        throw new AssertionError("Utility class");
    }

    /**
     * Classifies a live Bukkit block (main thread only).
     */
    public static byte classify(Block block) {
        if (block == null) {
            return TRANSPARENT;
        }
        Material material = block.getType();
        if (isAirSafe(material)) {
            return TRANSPARENT;
        }
        String name = material.name();
        if (needsBlockDataCheck(name)) {
            return classifyWithBlockData(material, block.getBlockData());
        }
        return isAlwaysOccluding(material) ? OPAQUE : TRANSPARENT;
    }

    /**
     * Classifies a block inside an immutable {@link ChunkSnapshot} (main thread capture).
     */
    public static byte classify(ChunkSnapshot snapshot, Material material, int localX, int worldY, int localZ) {
        if (material == null || isAirSafe(material)) {
            return TRANSPARENT;
        }
        String name = material.name();
        if (needsBlockDataCheck(name)) {
            return classifyWithBlockData(material, snapshot.getBlockData(localX, worldY, localZ));
        }
        return isAlwaysOccluding(material) ? OPAQUE : TRANSPARENT;
    }

    /**
     * Classifies using explicit {@link Material} and {@link BlockData}.
     */
    public static byte classifyWithBlockData(Material material, BlockData data) {
        if (material == null || isAirSafe(material)) {
            return TRANSPARENT;
        }
        String name = material.name();
        if (name.endsWith("_SLAB")) {
            return (data instanceof Slab slab && slab.getType() == Slab.Type.DOUBLE) ? OPAQUE : TRANSPARENT;
        }
        if (SOLID_WINDOWLESS_DOORS.contains(name)) {
            return (data instanceof Openable openable && !openable.isOpen()) ? OPAQUE : TRANSPARENT;
        }
        return isAlwaysOccluding(material) ? OPAQUE : TRANSPARENT;
    }

    /**
     * Classifies solely by {@link Material} (single slabs, stairs, fences, glass, water, lava -> transparent).
     */
    public static byte classifyMaterial(Material material) {
        return isAlwaysOccluding(material) ? OPAQUE : TRANSPARENT;
    }

    /**
     * Pure string-based classification usable in unit tests without a running Bukkit registry.
     */
    public static boolean isTransparentMaterialName(String materialName) {
        if (materialName == null || materialName.isEmpty()) {
            return true;
        }
        if (FORCED_TRANSPARENT_NAMES.contains(materialName)) {
            return true;
        }
        return materialName.endsWith("_AIR")
                || materialName.endsWith("_GLASS")
                || materialName.endsWith("_GLASS_PANE")
                || materialName.endsWith("_SLAB")
                || materialName.endsWith("_STAIRS")
                || materialName.endsWith("_FENCE")
                || materialName.endsWith("_FENCE_GATE")
                || materialName.endsWith("_WALL")
                || materialName.endsWith("_TRAPDOOR")
                || materialName.endsWith("_GRATE")
                || materialName.endsWith("_CARPET")
                || materialName.endsWith("_BUTTON")
                || materialName.endsWith("_PRESSURE_PLATE")
                || materialName.endsWith("_SIGN")
                || materialName.endsWith("_BANNER")
                || materialName.endsWith("_BED")
                || materialName.endsWith("_DOOR")
                || materialName.contains("LEAVES");
    }

    public static boolean isAlwaysOccluding(Material material) {
        if (material == null) {
            return false;
        }
        Boolean cached = MATERIAL_OPAQUE_CACHE.get(material);
        if (cached != null) {
            return cached;
        }
        boolean opaque = computeAlwaysOccluding(material);
        MATERIAL_OPAQUE_CACHE.put(material, opaque);
        return opaque;
    }

    private static boolean needsBlockDataCheck(String name) {
        return name.endsWith("_SLAB") || SOLID_WINDOWLESS_DOORS.contains(name);
    }

    private static boolean isAirSafe(Material material) {
        if (material == null) {
            return true;
        }
        String name = material.name();
        if ("AIR".equals(name) || name.endsWith("_AIR")) {
            return true;
        }
        try {
            return material.isAir();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean computeAlwaysOccluding(Material material) {
        String name = material.name();
        if (isTransparentMaterialName(name)) {
            return false;
        }
        try {
            return material.isOccluding();
        } catch (Throwable ignored) {
            // Standalone unit test environment without booted Paper RegistryAccess.
            return true;
        }
    }
}

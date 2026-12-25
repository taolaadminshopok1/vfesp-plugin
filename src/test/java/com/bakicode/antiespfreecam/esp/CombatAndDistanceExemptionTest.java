package com.bakicode.antiespfreecam.esp;

import com.bakicode.antiespfreecam.config.CheatConfig;
import org.bukkit.GameMode;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Pose;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

final class CombatAndDistanceExemptionTest {

    private static VisibilityTracker.ObserverState observer(UUID id, UUID world, double x, double y, double z) {
        return new VisibilityTracker.ObserverState(
                1, id, "Observer", x, y, z, 1, 0, 0, 0, 0, 0,
                30, GameMode.SURVIVAL, Pose.STANDING, 4.5D, 3.0D, world, false);
    }

    private static VisibilityTracker.EntityState playerTarget(int entityId, UUID id, UUID world,
                                                              double x, double y, double z) {
        return new VisibilityTracker.EntityState(
                entityId, id, EntityType.PLAYER,
                x - 0.3D, y, z - 0.3D, x + 0.3D, y + 1.8D, z + 0.3D,
                y + 1.62D, 0, 0, 0, world,
                true, false, false, false, false, true, System.currentTimeMillis());
    }

    private static VisibilityTracker.EntityState mobTarget(int entityId, UUID id, UUID world,
                                                           double x, double y, double z) {
        return new VisibilityTracker.EntityState(
                entityId, id, EntityType.ZOMBIE,
                x - 0.3D, y, z - 0.3D, x + 0.3D, y + 1.95D, z + 0.3D,
                y + 1.74D, 0, 0, 0, world,
                false, false, false, false, false, true, System.currentTimeMillis());
    }

    @Test
    void minHideDistanceDefault8BlocksExemptsNearbyTargets() {
        CheatConfig cfg = CheatConfig.defaults();
        assertEquals(8.0D, cfg.getMinHideDistance(), 1.0E-6D);

        VisibilityTracker tracker = new VisibilityTracker(new AtomicReference<>(cfg));
        try {
            UUID world = UUID.randomUUID();
            VisibilityTracker.ObserverState obs = observer(UUID.randomUUID(), world, 0.0D, 65.62D, 0.0D);

            // At 7.5 blocks (< 8.0 min-hide-distance) -> ALWAYS exempt from hiding
            VisibilityTracker.EntityState nearPlayer = playerTarget(2, UUID.randomUUID(), world, 7.5D, 64.7D, 0.0D);
            assertTrue(tracker.isExemptFromHiding(obs, nearPlayer, cfg, 1000L));

            // At 12.0 blocks (> 8.0 min-hide-distance, not in combat) -> eligible for culling
            VisibilityTracker.EntityState farPlayer = playerTarget(3, UUID.randomUUID(), world, 12.0D, 64.7D, 0.0D);
            assertFalse(tracker.isExemptFromHiding(obs, farPlayer, cfg, 1000L));
        } finally {
            tracker.shutdown();
        }
    }

    @Test
    void combatGraceDefault100TicksNeverHidesCombatantPlayers() {
        CheatConfig cfg = CheatConfig.defaults();
        assertEquals(100L, cfg.getCombatGraceTicks());

        VisibilityTracker tracker = new VisibilityTracker(new AtomicReference<>(cfg));
        try {
            UUID world = UUID.randomUUID();
            UUID obsUuid = UUID.randomUUID();
            UUID targetUuid = UUID.randomUUID();

            VisibilityTracker.ObserverState obs = observer(obsUuid, world, 0.0D, 65.62D, 0.0D);
            VisibilityTracker.EntityState farPlayer = playerTarget(2, targetUuid, world, 20.0D, 64.0D, 0.0D);
            VisibilityTracker.EntityState farMob = mobTarget(3, UUID.randomUUID(), world, 20.0D, 64.0D, 0.0D);

            // Before combat -> not exempt
            assertFalse(tracker.isExemptFromHiding(obs, farPlayer, cfg, 500L));

            // PvP hit recorded at tick 500
            tracker.getCombatTracker().recordPairCombat(obsUuid, targetUuid, 500L);

            // Inside 100-tick grace window (ticks 500, 550, 600) -> NEVER hide player
            assertTrue(tracker.isExemptFromHiding(obs, farPlayer, cfg, 500L));
            assertTrue(tracker.isExemptFromHiding(obs, farPlayer, cfg, 550L));
            assertTrue(tracker.isExemptFromHiding(obs, farPlayer, cfg, 600L));

            // Non-player mobs are NOT exempted by player combat grace
            assertFalse(tracker.isExemptFromHiding(obs, farMob, cfg, 550L));

            // After 100 ticks (tick 601) -> grace expires and player can be culled again
            assertFalse(tracker.isExemptFromHiding(obs, farPlayer, cfg, 601L));
        } finally {
            tracker.shutdown();
        }
    }

    @Test
    void configurableEntityCategoryTrackingWorksIndependently() {
        CheatConfig cfg = CheatConfig.builder()
                .hidePlayers(true)
                .hideMobs(false)
                .hideItems(true)
                .hideArmorStands(true)
                .hideItemFrames(true)
                .hideChestMinecarts(true)
                .build();

        VisibilityTracker tracker = new VisibilityTracker(new AtomicReference<>(cfg));
        try {
            UUID world = UUID.randomUUID();
            long now = System.currentTimeMillis();

            VisibilityTracker.EntityState armorStand = new VisibilityTracker.EntityState(
                    10, UUID.randomUUID(), EntityType.ARMOR_STAND,
                    0, 0, 0, 1, 2, 1, 1.5, 0, 0, 0, world,
                    false, false, true, false, false, true, now);
            VisibilityTracker.EntityState item = new VisibilityTracker.EntityState(
                    11, UUID.randomUUID(), EntityType.ITEM,
                    0, 0, 0, 0.25, 0.25, 0.25, 0.25, 0, 0, 0, world,
                    false, true, false, false, false, false, now);
            VisibilityTracker.EntityState itemFrame = new VisibilityTracker.EntityState(
                    12, UUID.randomUUID(), EntityType.ITEM_FRAME,
                    0, 0, 0, 0.5, 0.5, 0.5, 0.5, 0, 0, 0, world,
                    false, false, false, true, false, false, now);
            VisibilityTracker.EntityState chestMinecart = new VisibilityTracker.EntityState(
                    13, UUID.randomUUID(), EntityType.CHEST_MINECART,
                    0, 0, 0, 1, 1, 1, 1, 0, 0, 0, world,
                    false, false, false, false, true, false, now);
            VisibilityTracker.EntityState zombie = mobTarget(14, UUID.randomUUID(), world, 0, 0, 0);

            assertTrue(tracker.shouldTrack(armorStand, cfg), "Armor stand should track even when hideMobs=false");
            assertTrue(tracker.shouldTrack(item, cfg));
            assertTrue(tracker.shouldTrack(itemFrame, cfg));
            assertTrue(tracker.shouldTrack(chestMinecart, cfg));
            assertFalse(tracker.shouldTrack(zombie, cfg));
        } finally {
            tracker.shutdown();
        }
    }
}

package com.bakicode.antiespfreecam.freecam;

import com.bakicode.antiespfreecam.config.CheatConfig;
import com.bakicode.antiespfreecam.config.MessageService;
import com.bakicode.antiespfreecam.esp.VisibilityTracker;
import com.bakicode.antiespfreecam.esp.VoxelDDA;
import com.bakicode.antiespfreecam.esp.WorldBlockCache;
import org.bukkit.GameMode;
import org.bukkit.entity.Pose;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

final class FreecamCheckTest {

    @Test
    void detectsThroughWallChestOpenAndAllowsOpenLineOfSight() {
        UUID world = UUID.randomUUID();
        WorldBlockCache cache = new WorldBlockCache();
        cache.putUniformSection(world, 0, 4, 0, WorldBlockCache.TRANSPARENT);

        // Build solid 3x3 wall at X=3, Y=64..66, Z=1..3 separating player at X=1.5 from chest at X=4
        for (int y = 64; y <= 66; y++) {
            for (int z = 1; z <= 3; z++) {
                cache.updateBlock(world, 3, y, z, WorldBlockCache.OPAQUE);
            }
        }

        CheatConfig cfg = CheatConfig.builder()
                .freecamEnabled(true)
                .cancelThroughWalls(true)
                .violationThreshold(1)
                .alertStaff(true)
                .build();
        AtomicReference<CheatConfig> ref = new AtomicReference<>(cfg);
        AtomicInteger alertCount = new AtomicInteger();
        AtomicLong clock = new AtomicLong(10_000L);

        FreecamAlertManager alerts = new FreecamAlertManager(ref, new FreecamAlertManager.AlertDispatcher() {
            @Override
            public void dispatchAlert(String language, String playerName, String checkName, String detail, int vl) {
                alertCount.incrementAndGet();
            }

            @Override
            public void dispatchKick(UUID playerId, String language, String checkName) {
            }
        }, clock::get);

        FreecamLineOfSightCheck losCheck = new FreecamLineOfSightCheck(ref, new VoxelDDA(cache), alerts);
        VisibilityTracker.ObserverState observer = new VisibilityTracker.ObserverState(
                1, UUID.randomUUID(), "FreecamTester",
                1.5D, 65.62D, 2.5D,
                1, 0, 0, 0, 0, 0,
                20, GameMode.SURVIVAL, Pose.STANDING,
                4.5D, 3.0D, world, false);

        // Chest at (4, 65, 2) behind solid wall -> BLOCKED + flagged
        assertFalse(losCheck.checkBlock(observer, 4, 65, 2),
                "Through-wall chest interaction must be cancelled");
        assertEquals(1, alertCount.get());

        // Break wall block at (3, 65, 2) -> interaction now ALLOWED
        cache.updateBlock(world, 3, 65, 2, WorldBlockCache.TRANSPARENT);
        assertTrue(losCheck.checkBlock(observer, 4, 65, 2),
                "Unobstructed chest interaction must be allowed");
    }

    @Test
    void reachCheckRespects121AttributesAndThrottledAlertsAndOptInKick() {
        UUID world = UUID.randomUUID();
        UUID playerUuid = UUID.randomUUID();

        CheatConfig cfg = CheatConfig.builder()
                .freecamEnabled(true)
                .cancelOutOfReach(true)
                .reachTolerance(0.45D)
                .violationThreshold(2)
                .alertCooldownMillis(2000L)
                .alertStaff(true)
                .kickEnabled(true)
                .kickVlThreshold(4)
                .build();
        AtomicReference<CheatConfig> ref = new AtomicReference<>(cfg);
        AtomicInteger alertsSent = new AtomicInteger();
        AtomicInteger kicksSent = new AtomicInteger();
        AtomicLong clock = new AtomicLong(100_000L);

        FreecamAlertManager alerts = new FreecamAlertManager(ref, new FreecamAlertManager.AlertDispatcher() {
            @Override
            public void dispatchAlert(String language, String playerName, String checkName, String detail, int vl) {
                alertsSent.incrementAndGet();
            }

            @Override
            public void dispatchKick(UUID playerId, String language, String checkName) {
                kicksSent.incrementAndGet();
            }
        }, clock::get);

        FreecamReachCheck reachCheck = new FreecamReachCheck(ref, alerts);
        VisibilityTracker.ObserverState observer = new VisibilityTracker.ObserverState(
                1, playerUuid, "Reacher",
                0.5D, 65.62D, 0.5D,
                1, 0, 0, 0, 0, 0,
                20, GameMode.SURVIVAL, Pose.STANDING,
                4.5D, 3.0D, world, false);

        // Block at X=4 (nearest AABB face is 4.0 -> dist = 3.5 <= 4.95) -> ALLOWED
        assertTrue(reachCheck.checkBlock(observer, 4, 65, 0));

        // Block at X=9 (nearest face 9.0 -> dist = 8.5 > 4.95) -> CANCELLED
        assertFalse(reachCheck.checkBlock(observer, 9, 65, 0)); // VL=1 (below threshold 2)
        assertEquals(0, alertsSent.get());

        assertFalse(reachCheck.checkBlock(observer, 9, 65, 0)); // VL=2 -> alert #1 sent
        assertEquals(1, alertsSent.get());

        clock.addAndGet(500L); // Still inside 2000ms cooldown -> throttled!
        assertFalse(reachCheck.checkBlock(observer, 9, 65, 0)); // VL=3 -> alert throttled
        assertEquals(1, alertsSent.get());
        assertEquals(0, kicksSent.get());

        clock.addAndGet(2000L); // Cooldown passed + reaches kick threshold VL=4 -> alert #2 + kick!
        assertFalse(reachCheck.checkBlock(observer, 9, 65, 0));
        assertEquals(2, alertsSent.get());
        assertEquals(1, kicksSent.get());
    }

    @Test
    void bilingualMessagesFormatHexWithoutEmojis() {
        String en = MessageService.plain("en", "freecam_alert",
                "player", "Steve", "check", "Freecam Wall-Interact", "detail", "block=4,65,2", "vl", 3);
        String vi = MessageService.plain("vi", "freecam_alert",
                "player", "Steve", "check", "Freecam Wall-Interact", "detail", "block=4,65,2", "vl", 3);

        assertTrue(en.contains("[VFESP]") && en.contains("Steve") && en.contains("VL=3"));
        assertTrue(vi.contains("[VFESP]") && vi.contains("Steve") && vi.contains("VL=3"));
        assertTrue(en.codePoints().allMatch(cp -> cp < 0x1F000), "English message must contain zero emojis");
        assertTrue(vi.codePoints().allMatch(cp -> cp < 0x1F000), "Vietnamese message must contain zero emojis");
    }
}

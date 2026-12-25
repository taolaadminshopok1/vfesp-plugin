package com.bakicode.antiespfreecam.esp;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks active PvP/combat grace windows per player so combatants are never hidden
 * during combat, keeping PvP responsive and coexisting safely with VNIAC.
 */
public final class CombatTracker {

    private final ConcurrentHashMap<UUID, Long> lastCombatTick = new ConcurrentHashMap<>();

    public void recordCombat(UUID playerId, long currentTick) {
        if (playerId != null) {
            lastCombatTick.put(playerId, currentTick);
        }
    }

    public void recordPairCombat(UUID attackerId, UUID victimId, long currentTick) {
        recordCombat(attackerId, currentTick);
        recordCombat(victimId, currentTick);
    }

    /**
     * Returns {@code true} when {@code playerId} was in combat within {@code graceTicks}.
     */
    public boolean isInCombat(UUID playerId, long currentTick, long graceTicks) {
        if (playerId == null || graceTicks <= 0L) {
            return false;
        }
        Long last = lastCombatTick.get(playerId);
        if (last == null) {
            return false;
        }
        long elapsed = currentTick - last;
        return elapsed >= 0L && elapsed <= graceTicks;
    }

    public long remainingGraceTicks(UUID playerId, long currentTick, long graceTicks) {
        if (playerId == null || graceTicks <= 0L) {
            return 0L;
        }
        Long last = lastCombatTick.get(playerId);
        if (last == null) {
            return 0L;
        }
        long elapsed = currentTick - last;
        if (elapsed < 0L || elapsed > graceTicks) {
            return 0L;
        }
        return graceTicks - elapsed;
    }

    public void remove(UUID playerId) {
        if (playerId != null) {
            lastCombatTick.remove(playerId);
        }
    }

    public void prune(long currentTick, long graceTicks) {
        long expireAfter = Math.max(20L, graceTicks * 2L);
        lastCombatTick.entrySet().removeIf(entry -> (currentTick - entry.getValue()) > expireAfter);
    }

    public int getActiveCount(long currentTick, long graceTicks) {
        if (graceTicks <= 0L) {
            return 0;
        }
        int count = 0;
        for (Long tick : lastCombatTick.values()) {
            long elapsed = currentTick - tick;
            if (elapsed >= 0L && elapsed <= graceTicks) {
                count++;
            }
        }
        return count;
    }

    public void clear() {
        lastCombatTick.clear();
    }
}

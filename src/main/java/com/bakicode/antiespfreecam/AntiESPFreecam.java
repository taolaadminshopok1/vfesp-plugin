package com.bakicode.antiespfreecam;

import com.bakicode.antiespfreecam.config.CheatConfig;
import com.bakicode.antiespfreecam.esp.OcclusionEngine;
import com.bakicode.antiespfreecam.esp.PacketHider;
import com.bakicode.antiespfreecam.esp.RehydrationHandler;
import com.bakicode.antiespfreecam.esp.VisibilityCache;
import com.bakicode.antiespfreecam.esp.VisibilityTracker;
import com.bakicode.antiespfreecam.freecam.FreecamLineOfSightCheck;
import com.bakicode.antiespfreecam.freecam.FreecamPacketListener;
import com.bakicode.antiespfreecam.freecam.FreecamReachCheck;
import com.comphenix.protocol.ProtocolLibrary;
import com.comphenix.protocol.ProtocolManager;
import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * [PERF / SEC / FIX] Anti-ESP / Anti-Freecam plugin entry point (Paper / Purpur 1.20.2 - 1.21.x).
 *
 * <p>Cải tiến chính so với bản gốc:</p>
 * <ul>
 *   <li>Dùng {@link AtomicReference}&lt;{@link CheatConfig}&gt; giúp {@code /antiespfreecam reload}
 *       áp dụng ngay cho MỌI thành phần (bản cũ chỉ đổi field ở class chính!).</li>
 *   <li>Cài đặt đầy đủ lệnh {@code /antiespfreecam <reload|status>} đã khai báo trong plugin.yml.</li>
 *   <li>Thay thế quét kép mỗi tick bằng {@link VisibilityTracker#tickAll} (Spatial Grid theo chunk
 *       + dirty chunk-section invalidation theo sự kiện block/piston/nổ/unload).</li>
 *   <li>Sửa lỗi {@code onWorldChange} xóa toàn bộ dữ liệu của MỌI người chơi trên server khi 1
 *       người đổi world.</li>
 *   <li>Lưu ý Folia: plugin hiện dùng {@code BukkitScheduler} (chưa bật {@code folia-supported: true});
 *       để chạy trên Folia cần chuyển tick loop sang {@code EntityScheduler} / {@code RegionScheduler}
 *       và dọn cache trên {@code AsyncScheduler}.</li>
 * </ul>
 */
public final class AntiESPFreecam extends JavaPlugin implements Listener {

    private final AtomicReference<CheatConfig> configRef = new AtomicReference<>();
    private VisibilityTracker tracker;
    private PacketHider packetHider;
    private RehydrationHandler rehydrationHandler;
    private FreecamReachCheck reachCheck;
    private FreecamLineOfSightCheck lineOfSightCheck;
    private FreecamPacketListener freecamListener;

    private BukkitTask updateTask;
    private BukkitTask cacheTask;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        CheatConfig initial = CheatConfig.load(getConfig());
        configRef.set(initial);

        // --- Anti-ESP ---
        this.tracker = new VisibilityTracker(configRef);
        this.rehydrationHandler = new RehydrationHandler(this, configRef, tracker);
        this.packetHider = new PacketHider(this, configRef, tracker);

        // --- Anti-Freecam (chia sẻ snapshot với Anti-ESP, 100% Netty-safe) ---
        this.reachCheck = new FreecamReachCheck(this, configRef);
        this.lineOfSightCheck = new FreecamLineOfSightCheck(this, configRef, tracker.getOcclusion());
        this.freecamListener = new FreecamPacketListener(this, configRef, tracker, reachCheck, lineOfSightCheck);

        registerPacketListeners();
        getServer().getPluginManager().registerEvents(this, this);
        startTasks();

        getLogger().info("AntiESPFreecam enabled (ESP: " + initial.isEspEnabled()
                + ", Freecam: " + initial.isFreecamEnabled()
                + ", AudioFilter: " + initial.isFilterAudioParticles()
                + ", ChunkNbtScrub: " + initial.isFilterChunkBlockEntities() + ")");
    }

    @Override
    public void onDisable() {
        if (updateTask != null) {
            updateTask.cancel();
            updateTask = null;
        }
        if (cacheTask != null) {
            cacheTask.cancel();
            cacheTask = null;
        }
        if (rehydrationHandler != null) {
            for (Player online : getServer().getOnlinePlayers()) {
                rehydrationHandler.restoreAll(online);
            }
        }
        unregisterPacketListeners();
        if (tracker != null) {
            tracker.shutdown();
        }
        getLogger().info("AntiESPFreecam disabled.");
    }

    /* ------------------------------------------------------------------ */
    /* Commands                                                            */
    /* ------------------------------------------------------------------ */

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!command.getName().equalsIgnoreCase("antiespfreecam")) {
            return false;
        }
        if (args.length == 0 || args[0].equalsIgnoreCase("status")) {
            CheatConfig cfg = configRef.get();
            sender.sendMessage("[AntiESPFreecam] ESP=" + cfg.isEspEnabled()
                    + " Freecam=" + cfg.isFreecamEnabled()
                    + " | Observers=" + tracker.getObserverCount()
                    + " TrackedEntities=" + tracker.getTrackedEntityCount()
                    + " CachedSections=" + tracker.getOcclusion().getCachedSectionCount()
                    + " DirtySections=" + tracker.getOcclusion().getDirtySectionCount());
            return true;
        }
        if (args[0].equalsIgnoreCase("reload")) {
            reload();
            sender.sendMessage("[AntiESPFreecam] Đã tải lại cấu hình thành công.");
            return true;
        }
        sender.sendMessage("Usage: /antiespfreecam <reload|status>");
        return true;
    }

    /* ------------------------------------------------------------------ */
    /* Registration & Tasks                                                */
    /* ------------------------------------------------------------------ */

    private void registerPacketListeners() {
        ProtocolManager manager = ProtocolLibrary.getProtocolManager();
        manager.addPacketListener(packetHider);
        manager.addPacketListener(freecamListener);
    }

    private void unregisterPacketListeners() {
        ProtocolManager manager = ProtocolLibrary.getProtocolManager();
        if (packetHider != null) {
            manager.removePacketListener(packetHider);
        }
        if (freecamListener != null) {
            manager.removePacketListener(freecamListener);
        }
    }

    private void startTasks() {
        this.updateTask = getServer().getScheduler().runTaskTimer(this, this::updateAll, 1L, 1L);
        this.cacheTask = getServer().getScheduler().runTaskTimer(this, this::purgeCaches, 20L * 10L, 20L * 5L);
    }

    private void updateAll() {
        tracker.tickAll(getServer().getOnlinePlayers());
        rehydrationHandler.apply();
    }

    private void purgeCaches() {
        CheatConfig cfg = configRef.get();
        tracker.pruneStaleEntities();
        tracker.getOcclusion().pruneStaleSections(cfg.getSnapshotStaleCleanupSeconds() * 1000L);
        reachCheck.pruneStale();
        lineOfSightCheck.pruneStale();
    }

    /* ------------------------------------------------------------------ */
    /* Player & Entity lifecycle events                                    */
    /* ------------------------------------------------------------------ */

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        tracker.updateObserver(player);
        tracker.updateEntity(player);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        tracker.removeObserver(uuid);
        tracker.removeEntity(event.getPlayer());
        rehydrationHandler.onQuit(uuid);
        rehydrationHandler.forgetEntity(uuid);
        reachCheck.clearViolations(uuid);
        lineOfSightCheck.clearViolations(uuid);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Player player = event.getPlayer();
        tracker.resetObserverForWorldChange(player.getUniqueId());
        tracker.updateObserver(player);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        rehydrationHandler.restoreAll(player);
        tracker.resetObserverForWorldChange(player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        // [FIX] Chỉ khôi phục và reset đúng người chơi vừa đổi world (không xóa sạch cả server!).
        Player player = event.getPlayer();
        rehydrationHandler.restoreAll(player);
        tracker.resetObserverForWorldChange(player.getUniqueId());
        tracker.updateObserver(player);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntityDeath(EntityDeathEvent event) {
        tracker.removeEntity(event.getEntity());
        rehydrationHandler.forgetEntity(event.getEntity().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntityRemove(EntityRemoveFromWorldEvent event) {
        tracker.removeEntity(event.getEntity());
        rehydrationHandler.forgetEntity(event.getEntity().getUniqueId());
    }

    /* ------------------------------------------------------------------ */
    /* Block mutation & chunk lifecycle -> dirty section invalidation      */
    /* ------------------------------------------------------------------ */

    private void markDirty(Block block) {
        if (block != null) {
            tracker.getOcclusion().markBlockDirty(
                    block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        markDirty(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        markDirty(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDoorToggle(PlayerInteractEvent event) {
        // Đóng/mở cửa đặc (Spruce/DarkOak/Crimson/Warped/PaleOak) đổi trạng thái opacity.
        Block block = event.getClickedBlock();
        if (block != null && block.getType().name().endsWith("_DOOR")) {
            markDirty(block);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRedstoneDoor(BlockRedstoneEvent event) {
        boolean wasOn = event.getOldCurrent() > 0;
        boolean nowOn = event.getNewCurrent() > 0;
        if (wasOn == nowOn) {
            return;
        }
        Block source = event.getBlock();
        if (source.getType().name().endsWith("_DOOR")) {
            markDirty(source);
        }
        // BlockRedstoneEvent phát sinh trên nguồn điện (pressure plate/lever/dust), nên kiểm tra 6 mặt kề.
        for (BlockFace face : CARDINAL_FACES) {
            Block neighbor = source.getRelative(face);
            if (neighbor.getType().name().endsWith("_DOOR")) {
                markDirty(neighbor);
            }
        }
    }

    private static final BlockFace[] CARDINAL_FACES = {
            BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST, BlockFace.UP, BlockFace.DOWN
    };

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        for (Block block : event.blockList()) {
            markDirty(block);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        for (Block block : event.blockList()) {
            markDirty(block);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        BlockFace dir = event.getDirection();
        markDirty(event.getBlock());
        markDirty(event.getBlock().getRelative(dir));
        for (Block b : event.getBlocks()) {
            markDirty(b);
            markDirty(b.getRelative(dir));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        BlockFace dir = event.getDirection();
        markDirty(event.getBlock());
        for (Block b : event.getBlocks()) {
            markDirty(b);
            markDirty(b.getRelative(dir));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockFromTo(BlockFromToEvent event) {
        markDirty(event.getBlock());
        markDirty(event.getToBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockFade(BlockFadeEvent event) {
        markDirty(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockForm(BlockFormEvent event) {
        markDirty(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockGrow(BlockGrowEvent event) {
        markDirty(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockSpread(BlockSpreadEvent event) {
        markDirty(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLeavesDecay(LeavesDecayEvent event) {
        markDirty(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        markDirty(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkUnload(ChunkUnloadEvent event) {
        tracker.getOcclusion().unloadChunk(
                event.getWorld().getUID(), event.getChunk().getX(), event.getChunk().getZ());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldUnload(WorldUnloadEvent event) {
        tracker.getOcclusion().unloadWorld(event.getWorld().getUID());
    }

    /* ------------------------------------------------------------------ */
    /* Accessors & Hot Reload                                              */
    /* ------------------------------------------------------------------ */

    public CheatConfig getCheatConfig() {
        return configRef.get();
    }

    public VisibilityTracker getTracker() {
        return tracker;
    }

    public VisibilityCache getVisibilityCache() {
        return tracker.getCache();
    }

    public OcclusionEngine getOcclusionEngine() {
        return tracker.getOcclusion();
    }

    public FreecamReachCheck getReachCheck() {
        return reachCheck;
    }

    public FreecamLineOfSightCheck getLineOfSightCheck() {
        return lineOfSightCheck;
    }

    public void reload() {
        reloadConfig();
        CheatConfig updated = CheatConfig.load(getConfig());
        configRef.set(updated);
        getLogger().info("Configuration reloaded (ESP: " + updated.isEspEnabled()
                + ", Freecam: " + updated.isFreecamEnabled() + ").");
    }
}

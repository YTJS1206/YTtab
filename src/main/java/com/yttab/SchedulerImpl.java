package com.yttab;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.concurrent.TimeUnit;

public class SchedulerImpl {

    private final Plugin plugin;
    private final boolean folia;

    public SchedulerImpl(Plugin plugin) {
        this.plugin = plugin;
        this.folia = detectFolia();
    }

    private static boolean detectFolia() {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    public boolean isFolia() { return folia; }

    /** Per-player repeating task: Folia runs it on region threads via the entity scheduler, Paper uses the Bukkit scheduler. */
    public TaskHandle runForPlayerTimer(Player player, Runnable task, long periodTicks) {
        if (player == null) {
            return () -> {};
        }
        final long period = Math.max(1L, periodTicks);
        if (folia) {
            final ScheduledTask st = player.getScheduler()
                .runAtFixedRate(plugin, t -> task.run(), null, 1L, period);
            return st == null ? () -> {} : st::cancel;
        }
        final BukkitTask bt = Bukkit.getScheduler().runTaskTimer(plugin, task, 1L, period);
        return bt::cancel;
    }

    public TaskHandle runSync(Runnable task) {
        if (folia) {
            ScheduledTask st = Bukkit.getGlobalRegionScheduler().run(plugin, t -> task.run());
            return st::cancel;
        }
        BukkitTask bt = Bukkit.getScheduler().runTask(plugin, task);
        return bt::cancel;
    }

    public TaskHandle runSyncLater(Runnable task, long delayTicks) {
        if (folia) {
            ScheduledTask st = Bukkit.getGlobalRegionScheduler()
                    .runDelayed(plugin, t -> task.run(), Math.max(1, delayTicks));
            return st::cancel;
        }
        BukkitTask bt = Bukkit.getScheduler().runTaskLater(plugin, task, delayTicks);
        return bt::cancel;
    }

    public TaskHandle runSyncTimer(Runnable task, long delayTicks, long periodTicks) {
        if (folia) {
            ScheduledTask st = Bukkit.getGlobalRegionScheduler()
                    .runAtFixedRate(plugin, t -> task.run(),
                            Math.max(1, delayTicks), Math.max(1, periodTicks));
            return st::cancel;
        }
        BukkitTask bt = Bukkit.getScheduler()
                .runTaskTimer(plugin, task, delayTicks, periodTicks);
        return bt::cancel;
    }

    public TaskHandle runAsync(Runnable task) {
        if (folia) {
            ScheduledTask st = Bukkit.getAsyncScheduler().runNow(plugin, t -> task.run());
            return st::cancel;
        }
        BukkitTask bt = Bukkit.getScheduler().runTaskAsynchronously(plugin, task);
        return bt::cancel;
    }

    public TaskHandle runAsyncTimer(Runnable task, long delayTicks, long periodTicks) {
        if (folia) {
            ScheduledTask st = Bukkit.getAsyncScheduler()
                    .runAtFixedRate(plugin, t -> task.run(),
                            Math.max(1, delayTicks) * 50L,
                            Math.max(1, periodTicks) * 50L,
                            TimeUnit.MILLISECONDS);
            return st::cancel;
        }
        BukkitTask bt = Bukkit.getScheduler()
                .runTaskTimerAsynchronously(plugin, task, delayTicks, periodTicks);
        return bt::cancel;
    }

    public TaskHandle runForPlayer(Player player, Runnable task) {
        if (player == null || !player.isOnline()) return () -> {};
        if (folia) {
            ScheduledTask st = player.getScheduler().run(plugin, t -> task.run(), null);
            if (st == null) return () -> {};
            return st::cancel;
        }
        BukkitTask bt = Bukkit.getScheduler().runTask(plugin, task);
        return bt::cancel;
    }

    /** ★ This is the method you were missing */
    public TaskHandle runForPlayerTimer(Player player, Runnable task, long delayTicks, long periodTicks) {
        if (player == null || !player.isOnline()) return () -> {};
        if (folia) {
            ScheduledTask st = player.getScheduler()
                    .runAtFixedRate(plugin, t -> task.run(), null,
                            Math.max(1, delayTicks), Math.max(1, periodTicks));
            if (st == null) return () -> {};
            return st::cancel;
        }
        BukkitTask bt = Bukkit.getScheduler()
                .runTaskTimer(plugin, task, delayTicks, periodTicks);
        return bt::cancel;
    }

    public TaskHandle runAtChunk(World world, int chunkX, int chunkZ, Runnable task) {
        if (world == null) return () -> {};
        if (folia) {
            ScheduledTask st = Bukkit.getRegionScheduler()
                    .run(plugin, world, chunkX, chunkZ, t -> task.run());
            return st::cancel;
        }
        BukkitTask bt = Bukkit.getScheduler().runTask(plugin, task);
        return bt::cancel;
    }

    /** Run a fixed-rate task on the region owning a chunk (Folia region scheduler; on Paper it degrades to a main-thread task) */
    public TaskHandle runAtChunkTimer(World world, int chunkX, int chunkZ, Runnable task, long delayTicks, long periodTicks) {
        if (world == null) return () -> {};
        if (folia) {
            ScheduledTask st = Bukkit.getRegionScheduler()
                    .runAtFixedRate(plugin, world, chunkX, chunkZ, t -> task.run(),
                            Math.max(1, delayTicks), Math.max(1, periodTicks));
            if (st == null) return () -> {};
            return st::cancel;
        }
        BukkitTask bt = Bukkit.getScheduler()
                .runTaskTimer(plugin, task, delayTicks, periodTicks);
        return bt::cancel;
    }

    public void cancelAll() {
        if (folia) {
            Bukkit.getGlobalRegionScheduler().cancelTasks(plugin);
            Bukkit.getAsyncScheduler().cancelTasks(plugin);
        } else {
            Bukkit.getScheduler().cancelTasks(plugin);
        }
    }

    public interface TaskHandle {
        void cancel();
    }
}
package com.yttab;

import me.neznamy.tab.api.TabAPI;
import me.neznamy.tab.api.TabPlayer;
import me.neznamy.tab.api.event.EventBus;
import me.neznamy.tab.api.event.plugin.TabLoadEvent;
import me.neznamy.tab.api.placeholder.PlaceholderManager;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

public final class TabHook {

    private final YTtab plugin;

    public TabHook(YTtab plugin) {
        this.plugin = plugin;
    }

    public boolean register() {
        PlaceholderManager pm = TabAPI.getInstance().getPlaceholderManager();
        if (pm == null) return false;

        // ---------- Server-level ----------
        pm.registerServerPlaceholder("%yttab_online%", 1000, () -> YTtab.getOnline());
        pm.registerServerPlaceholder("%yttab_online_players_list%", 2000, () -> YTtab.getOnlinePlayersList());
        pm.registerServerPlaceholder("%yttab_memory_used%", 1000, () -> YTtab.getMemoryUsed());
        pm.registerServerPlaceholder("%yttab_memory_max%", 60000, () -> YTtab.getMemoryMax());
        pm.registerServerPlaceholder("%yttab_uptime%", 1000, () -> YTtab.getUptime());
        pm.registerServerPlaceholder("%yttab_date%", 60000, () -> YTtab.getDate());
        pm.registerServerPlaceholder("%yttab_time%", 1000, () -> YTtab.getTime());

        // ---------- Player-level (TPS / MSPT shown for the player's region) ----------
        pm.registerPlayerPlaceholder("%yttab_tps_1%", 1000, tabPlayer -> {
            Player p = resolvePlayer(tabPlayer);
            return p != null ? YTtab.getPlayerRegionTps(p) : "20.0";
        });
        pm.registerPlayerPlaceholder("%yttab_mspt%", 1000, tabPlayer -> {
            Player p = resolvePlayer(tabPlayer);
            return p != null ? YTtab.getPlayerRegionMspt(p) : "50.00";
        });
        pm.registerPlayerPlaceholder("%yttab_ping%", 500, tabPlayer -> {
            Player p = resolvePlayer(tabPlayer);
            return p != null ? String.valueOf(p.getPing()) : "";
        });
        pm.registerPlayerPlaceholder("%yttab_uuid%", 60000, tabPlayer -> {
            Player p = resolvePlayer(tabPlayer);
            return p != null ? p.getUniqueId().toString() : "";
        });
        pm.registerPlayerPlaceholder("%yttab_world%", 1000, tabPlayer -> {
            Player p = resolvePlayer(tabPlayer);
            if (p == null || plugin.getPlaceholderManager() == null) return "";
            return plugin.getPlaceholderManager().getWorldDisplayName(p);
        });
        pm.registerPlayerPlaceholder("%yttab_welcome%", 1000, tabPlayer -> {
            Player p = resolvePlayer(tabPlayer);
            if (plugin.getPlaceholderManager() == null) return "";
            return plugin.getPlaceholderManager().parsePlaceholders(p, YTtab.getWelcomeMessage());
        });

        // ---------- Region info (YTFolia region data, player-level) ----------
        pm.registerPlayerPlaceholder("%yttab_region_mspt%", 1000, tabPlayer -> {
            Player p = resolvePlayer(tabPlayer);
            return p != null ? YTFoliaRegionHook.get(p, 0) : "";
        });
        pm.registerPlayerPlaceholder("%yttab_region_tps%", 1000, tabPlayer -> {
            Player p = resolvePlayer(tabPlayer);
            return p != null ? YTFoliaRegionHook.get(p, 1) : "";
        });
        pm.registerPlayerPlaceholder("%yttab_region_load%", 1000, tabPlayer -> {
            Player p = resolvePlayer(tabPlayer);
            return p != null ? YTFoliaRegionHook.get(p, 2) : "";
        });
        pm.registerPlayerPlaceholder("%yttab_region_id%", 1000, tabPlayer -> {
            Player p = resolvePlayer(tabPlayer);
            return p != null ? YTFoliaRegionHook.get(p, 3) : "";
        });

        // ---------- Animation ----------
        for (String anim : plugin.getPlaceholderManager().getAnimationNames()) {
            String id = "%yttab_animation:" + anim + "%";
            pm.registerServerPlaceholder(id, 100, () -> YTtab.colorize(
                    plugin.getPlaceholderManager().getAnimationFrame(anim)));
        }

        return true;
    }


    /**
     * Re-register placeholders after a TAB reload: listens for the TAB reload event plus a 5-second watchdog fallback.
     * The TAB API classes here are only loaded when TAB is installed (YTtab decides and then calls in),
     * without TAB, YTtab still runs standalone (with its own tab list display).
     */
    public void hookReloadAndWatchdog(final SchedulerImpl scheduler) {
        try {
            final TabAPI tab = TabAPI.getInstance();
            if (tab == null) {
                return;
            }
            final EventBus bus = tab.getEventBus();
            if (bus != null) {
                bus.register(TabLoadEvent.class, event -> scheduler.runSync(() -> {
                    try {
                        this.register();
                        this.plugin.getLogger().info("Detected TAB reload; YTtab placeholders re-registered.");
                    } catch (final Throwable ex) {
                        this.plugin.getLogger().warning("Failed to re-register placeholders after TAB reload: " + ex.getMessage());
                    }
                }));
            }
            scheduler.runSyncTimer(() -> {
                try {
                    final TabAPI current = TabAPI.getInstance();
                    if (current == null) {
                        return;
                    }
                    final PlaceholderManager pm = current.getPlaceholderManager();
                    if (pm == null) {
                        return;
                    }
                    if (pm.getPlaceholder("%yttab_online%") == null) {
                        this.register();
                        this.plugin.getLogger().info("Detected missing TAB placeholders (possible recent reload); automatically re-registered.");
                    }
                } catch (final Throwable ignored) {
                    // Ignore when TAB is not available
                }
            }, 100L, 100L);
        } catch (final Throwable ignored) {
            // TAB API not available
        }
    }
    private static Player resolvePlayer(TabPlayer tabPlayer) {
        if (tabPlayer == null) return null;
        return Bukkit.getPlayer(tabPlayer.getUniqueId());
    }
}
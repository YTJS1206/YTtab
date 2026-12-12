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

        // ---------- 服务器级 ----------
        pm.registerServerPlaceholder("%yttab_online%", 1000, () -> YTtab.getOnline());
        pm.registerServerPlaceholder("%yttab_online_players_list%", 2000, () -> YTtab.getOnlinePlayersList());
        pm.registerServerPlaceholder("%yttab_memory_used%", 1000, () -> YTtab.getMemoryUsed());
        pm.registerServerPlaceholder("%yttab_memory_max%", 60000, () -> YTtab.getMemoryMax());
        pm.registerServerPlaceholder("%yttab_uptime%", 1000, () -> YTtab.getUptime());
        pm.registerServerPlaceholder("%yttab_date%", 60000, () -> YTtab.getDate());
        pm.registerServerPlaceholder("%yttab_time%", 1000, () -> YTtab.getTime());

        // ---------- 玩家级（TPS / MSPT 按玩家所在区域显示） ----------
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

        // ---------- 区域信息（YTFolia 的区域数据，玩家级） ----------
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

        // ---------- 动画 ----------
        for (String anim : plugin.getPlaceholderManager().getAnimationNames()) {
            String id = "%yttab_animation:" + anim + "%";
            pm.registerServerPlaceholder(id, 100, () -> YTtab.colorize(
                    plugin.getPlaceholderManager().getAnimationFrame(anim)));
        }

        return true;
    }


    /**
     * TAB 重载后自动补注册占位符：监听 TAB 重新加载事件 + 每 5 秒看门狗兜底。
     * 只有装了 TAB（由 YTtab 判断后调用）才会加载这里的 TAB API 类，
     * 没装 TAB 时 YTtab 依旧可以单独运行（自带 Tab 列表显示）。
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
                        this.plugin.getLogger().info("检测到 TAB 重载，已重新注册 YTtab 占位符。");
                    } catch (final Throwable ex) {
                        this.plugin.getLogger().warning("TAB 重载后重新注册占位符失败：" + ex.getMessage());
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
                        this.plugin.getLogger().info("检测到 TAB 占位符丢失（可能刚重载），已自动重新注册。");
                    }
                } catch (final Throwable ignored) {
                    // TAB 不可用时忽略
                }
            }, 100L, 100L);
        } catch (final Throwable ignored) {
            // TAB API 不可用
        }
    }
    private static Player resolvePlayer(TabPlayer tabPlayer) {
        if (tabPlayer == null) return null;
        return Bukkit.getPlayer(tabPlayer.getUniqueId());
    }
}
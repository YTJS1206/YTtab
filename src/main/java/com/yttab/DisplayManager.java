package com.yttab;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * YTtab 自带的 TAB 列表显示：页头页尾、玩家列表名、侧边计分板、Boss 血条。
 * 不依赖 TAB 插件本身；所有刷新都在玩家所属区域线程（Folia）或主线程（Paper）执行。
 */
public final class DisplayManager {

    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacySection();

    private final YTtab plugin;
    private final SchedulerImpl scheduler;

    private final Map<UUID, SchedulerImpl.TaskHandle> tasks = new ConcurrentHashMap<>();
    private final Map<UUID, PlayerBoard> boards = new ConcurrentHashMap<>();
    private final Map<UUID, BossBar> bossbars = new ConcurrentHashMap<>();

    private boolean enabled;
    private long intervalTicks;
    private List<String> header = new ArrayList<>();
    private List<String> footer = new ArrayList<>();
    private String tablistFormat = "";
    private boolean scoreboardEnabled;
    private String scoreboardTitle;
    private List<String> scoreboardLines = new ArrayList<>();
    private boolean bossbarEnabled;
    private String bossbarTitle;
    private BarColor bossbarColor = BarColor.BLUE;
    private BarStyle bossbarStyle = BarStyle.SOLID;
    private double bossbarProgress = 1.0D;

    public DisplayManager(final YTtab plugin) {
        this.plugin = plugin;
        this.scheduler = plugin.getSchedulerImpl();
        this.reload();
    }

    /** 从 config.yml 读取显示设置（中文注释见 config.yml 的 display 段）。 */
    public void reload() {
        this.enabled = this.plugin.getConfig().getBoolean("display.enabled", true);
        // 装了 TAB 插件时默认不重复显示（避免两边抢 Tab 列表），想强制用 YTtab 的显示就设 force-own: true
        if (this.enabled && Bukkit.getPluginManager().getPlugin("TAB") != null
            && !this.plugin.getConfig().getBoolean("display.force-own", false)) {
            this.enabled = false;
            this.plugin.getLogger().info("检测到 TAB 插件，YTtab 自带显示已自动停用（要强制用 YTtab 显示请设 display.force-own: true）");
        }
        this.intervalTicks = Math.max(5L,
            this.plugin.getConfig().getLong("display.interval-seconds", 1L) * 20L);
        this.header = getList("display.header");
        this.footer = getList("display.footer");
        this.tablistFormat = this.plugin.getConfig().getString("display.tablist-format", "");
        this.scoreboardEnabled = this.plugin.getConfig().getBoolean("display.scoreboard.enabled", true);
        this.scoreboardTitle = this.plugin.getConfig().getString("display.scoreboard.title", "&b&lYT服务器");
        this.scoreboardLines = getList("display.scoreboard.lines");
        this.bossbarEnabled = this.plugin.getConfig().getBoolean("display.bossbar.enabled", false);
        this.bossbarTitle = this.plugin.getConfig().getString("display.bossbar.title", "&eTPS: %yttab_tps_1%");
        try {
            this.bossbarColor = BarColor.valueOf(
                this.plugin.getConfig().getString("display.bossbar.color", "BLUE").toUpperCase(Locale.ROOT));
        } catch (final Throwable ignored) {
            this.bossbarColor = BarColor.BLUE;
        }
        try {
            this.bossbarStyle = BarStyle.valueOf(
                this.plugin.getConfig().getString("display.bossbar.style", "SOLID").toUpperCase(Locale.ROOT));
        } catch (final Throwable ignored) {
            this.bossbarStyle = BarStyle.SOLID;
        }
        this.bossbarProgress = Math.max(0.0D, Math.min(1.0D,
            this.plugin.getConfig().getDouble("display.bossbar.progress", 1.0D)));
    }

    private List<String> getList(final String path) {
        final List<String> list = this.plugin.getConfig().getStringList(path);
        if (list.isEmpty()) {
            return new ArrayList<>();
        }
        return new ArrayList<>(list);
    }

    /** 启动所有在线玩家的显示（插件启用 / reload 时调用）。 */
    public void start() {
        if (!this.enabled) {
            this.stop();
            return;
        }
        for (final Player player : Bukkit.getOnlinePlayers()) {
            this.startPlayer(player);
        }
    }

    /** 停止所有显示，并把计分板还给玩家（不占着）。 */
    public void stop() {
        for (final SchedulerImpl.TaskHandle handle : this.tasks.values()) {
            handle.cancel();
        }
        this.tasks.clear();
        for (final BossBar bar : this.bossbars.values()) {
            bar.removeAll();
        }
        this.bossbars.clear();
        for (final Player player : Bukkit.getOnlinePlayers()) {
            this.resetScoreboard(player);
        }
        this.boards.clear();
    }

    public void onJoin(final Player player) {
        if (this.enabled) {
            this.startPlayer(player);
        }
    }

    public void onQuit(final Player player) {
        final SchedulerImpl.TaskHandle handle = this.tasks.remove(player.getUniqueId());
        if (handle != null) {
            handle.cancel();
        }
        final BossBar bar = this.bossbars.remove(player.getUniqueId());
        if (bar != null) {
            bar.removePlayer(player);
        }
        this.boards.remove(player.getUniqueId());
    }

    private void startPlayer(final Player player) {
        this.stopPlayerTask(player);
        final SchedulerImpl.TaskHandle handle = this.scheduler.runForPlayerTimer(player,
            () -> this.update(player), this.intervalTicks);
        this.tasks.put(player.getUniqueId(), handle);
    }

    private void stopPlayerTask(final Player player) {
        final SchedulerImpl.TaskHandle handle = this.tasks.remove(player.getUniqueId());
        if (handle != null) {
            handle.cancel();
        }
    }

    private void update(final Player player) {
        if (!this.enabled || player == null || !player.isOnline()) {
            return;
        }
        this.updateTabList(player);
        if (this.scoreboardEnabled) {
            this.updateScoreboard(player);
        }
        if (this.bossbarEnabled) {
            this.updateBossbar(player);
        }
    }

    // ==================== tab 列表（页头页尾 + 玩家名） ====================

    private void updateTabList(final Player player) {
        if (!this.header.isEmpty() || !this.footer.isEmpty()) {
            final Component headerComponent = LEGACY.deserialize(this.parse(player, String.join("\n", this.header)));
            final Component footerComponent = LEGACY.deserialize(this.parse(player, String.join("\n", this.footer)));
            player.sendPlayerListHeaderAndFooter(headerComponent, footerComponent);
        }
        if (!this.tablistFormat.isEmpty()) {
            final String name = this.parse(player, this.tablistFormat);
            try {
                player.setPlayerListName(name);
            } catch (final Throwable ignored) {
                // 名字太长等异常忽略
            }
        }
    }

    // ==================== 侧边计分板 ====================

    private void updateScoreboard(final Player player) {
        final PlayerBoard board = this.boards.computeIfAbsent(player.getUniqueId(),
            uuid -> this.createBoard(player));
        if (board == null) {
            return;
        }
        final String title = this.parse(player, this.scoreboardTitle);
        if (!title.equals(board.title)) {
            board.title = title;
            board.objective.setDisplayName(title);
        }
        final List<String> lines = new ArrayList<>();
        for (final String line : this.scoreboardLines) {
            lines.add(this.parse(player, line));
            if (lines.size() >= 15) {
                break;
            }
        }
        // 行数变了：先把旧条目清掉
        if (lines.size() != board.entries.size()) {
            board.clearEntries();
            while (board.entries.size() < lines.size()) {
                board.entries.add(null);
            }
        }
        for (int i = 0; i < lines.size(); i++) {
            final String text = lines.get(i);
            // 条目用不可见的颜色前缀保证唯一，前缀后面才是显示文字
            final String entry = "\u00a7" + Integer.toHexString(i) + "\u00a7r" + text;
            final String old = i < board.entries.size() ? board.entries.get(i) : null;
            if (entry.equals(old)) {
                continue;
            }
            if (old != null) {
                board.scoreboard.resetScores(old);
            }
            board.objective.getScore(entry).setScore(lines.size() - i);
            board.entries.set(i, entry);
        }
    }

    private PlayerBoard createBoard(final Player player) {
        try {
            final Scoreboard scoreboard = Bukkit.getScoreboardManager().getNewScoreboard();
            final Objective objective = scoreboard.registerNewObjective("yttab_sidebar", "dummy",
                this.parse(player, this.scoreboardTitle));
            objective.setDisplaySlot(DisplaySlot.SIDEBAR);
            player.setScoreboard(scoreboard);
            return new PlayerBoard(scoreboard, objective);
        } catch (final Throwable ex) {
            this.plugin.getLogger().warning("创建计分板失败：" + ex.getMessage());
            return null;
        }
    }

    private void resetScoreboard(final Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        try {
            final Scoreboard main = Bukkit.getScoreboardManager().getMainScoreboard();
            player.setScoreboard(main);
        } catch (final Throwable ignored) {
            // 忽略
        }
    }

    // ==================== Boss 血条 ====================

    private void updateBossbar(final Player player) {
        BossBar bar = this.bossbars.get(player.getUniqueId());
        if (bar == null) {
            try {
                bar = Bukkit.createBossBar(this.parse(player, this.bossbarTitle), this.bossbarColor, this.bossbarStyle);
                bar.setProgress(this.bossbarProgress);
                bar.addPlayer(player);
                this.bossbars.put(player.getUniqueId(), bar);
            } catch (final Throwable ex) {
                return;
            }
        }
        bar.setTitle(this.parse(player, this.bossbarTitle));
        bar.setProgress(this.bossbarProgress);
        if (!bar.getPlayers().contains(player)) {
            bar.addPlayer(player);
        }
    }

    private String parse(final Player player, final String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String result = text.replace("%player_name%", player.getName())
            .replace("%player%", player.getName());
        return this.plugin.getPlaceholderManager().parsePlaceholders(player, result);
    }

    /** 单个玩家的侧边计分板状态。 */
    private static final class PlayerBoard {
        private final Scoreboard scoreboard;
        private final Objective objective;
        private final List<String> entries = new ArrayList<>();
        private String title;

        private PlayerBoard(final Scoreboard scoreboard, final Objective objective) {
            this.scoreboard = scoreboard;
            this.objective = objective;
            this.title = objective.getDisplayName();
        }

        private void clearEntries() {
            for (final String entry : this.entries) {
                this.scoreboard.resetScores(entry);
            }
            this.entries.clear();
        }
    }
}

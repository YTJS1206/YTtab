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
 * YTtab's built-in TAB list display: header/footer, player list names, sidebar scoreboard, boss bar.
 * Does not depend on the TAB plugin itself; all refreshes run on the player's region thread (Folia) or the main thread (Paper).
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

    /** Reads display settings from config.yml (see the display section of config.yml). */
    public void reload() {
        this.enabled = this.plugin.getConfig().getBoolean("display.enabled", true);
        // When the TAB plugin is installed, do not show a duplicate display by default (to avoid both fighting over the tab list); set force-own: true to force YTtab's display
        if (this.enabled && Bukkit.getPluginManager().getPlugin("TAB") != null
            && !this.plugin.getConfig().getBoolean("display.force-own", false)) {
            this.enabled = false;
            this.plugin.getLogger().info("TAB plugin detected, YTtab's built-in display has been disabled automatically (set display.force-own: true to force YTtab's display)");
        }
        this.intervalTicks = Math.max(5L,
            this.plugin.getConfig().getLong("display.interval-seconds", 1L) * 20L);
        this.header = getList("display.header");
        this.footer = getList("display.footer");
        this.tablistFormat = this.plugin.getConfig().getString("display.tablist-format", "");
        this.scoreboardEnabled = this.plugin.getConfig().getBoolean("display.scoreboard.enabled", true);
        this.scoreboardTitle = this.plugin.getConfig().getString("display.scoreboard.title", "&b&lYT Server");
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

    /** Starts the display for all online players (called on plugin enable / reload). */
    public void start() {
        if (!this.enabled) {
            this.stop();
            return;
        }
        for (final Player player : Bukkit.getOnlinePlayers()) {
            this.startPlayer(player);
        }
    }

    /** Stops all displays and returns the scoreboard to the player (does not keep it). */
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

    // ==================== tab list (header/footer + player names) ====================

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
                // Ignore exceptions such as a name that is too long
            }
        }
    }

    // ==================== Sidebar scoreboard ====================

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
        // Line count changed: clear the old entries first
        if (lines.size() != board.entries.size()) {
            board.clearEntries();
            while (board.entries.size() < lines.size()) {
                board.entries.add(null);
            }
        }
        for (int i = 0; i < lines.size(); i++) {
            final String text = lines.get(i);
            // Entries use an invisible color prefix to stay unique; the display text follows the prefix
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
            this.plugin.getLogger().warning("Failed to create scoreboard: " + ex.getMessage());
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
            // Ignore
        }
    }

    // ==================== Boss bar ====================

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

    /** Sidebar scoreboard state for a single player. */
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

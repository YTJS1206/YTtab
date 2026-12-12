package com.yttab;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@SuppressWarnings("deprecation")
public final class YTtab extends JavaPlugin implements CommandExecutor, TabCompleter, Listener {

    private static YTtab instance;
    private SchedulerImpl scheduler;
    private PlaceholderManager placeholderManager;
    private SamplingManager samplingManager;
    private DisplayManager displayManager;
    private boolean placeholderApiEnabled = false;
    private String welcomeMessage;
    private long serverStartTime;

    // ==================== 生命周期 ====================

    @Override
    public void onEnable() {
        instance = this;
        scheduler = new SchedulerImpl(this);
        placeholderManager = new PlaceholderManager(this);
        samplingManager = new SamplingManager(this);

        serverStartTime = System.currentTimeMillis();
        saveDefaultConfig();
        reloadConfig();

        if (getCommand("yttab") != null) {
            getCommand("yttab").setExecutor(this);
            getCommand("yttab").setTabCompleter(this);
        } else {
            getLogger().warning("命令 yttab 未在 plugin.yml 中定义！");
        }

        boolean hasTab = Bukkit.getPluginManager().getPlugin("TAB") != null;
        boolean hasPapi = Bukkit.getPluginManager().getPlugin("PlaceholderAPI") != null;

        if (hasTab) {
            try {
                if (new TabHook(this).register()) {
                    getLogger().info("已通过 TAB API 注册占位符，TAB 无需 PAPI 即可解析。");
                    new TabHook(this).hookReloadAndWatchdog(this.scheduler);
                } else {
                    getLogger().warning("TAB API 注册失败，将退回到 PAPI 方式。");
                }
            } catch (Throwable t) {
                getLogger().warning("TAB API 调用失败（可能 TAB 版本不兼容）: " + t.getMessage());
            }
        }

        if (hasPapi) {
            placeholderApiEnabled = true;
            new YTtabExpansion(this).register();
            getLogger().info("已注册 PlaceholderAPI 扩展，支持所有 YTtab 占位符。");
        }

        if (!hasTab && !hasPapi) {
            getLogger().info("未找到 TAB 和 PlaceholderAPI，YTtab 仍可正常使用：");
            getLogger().info("  - /yttab info          查看所有占位符当前值");
            getLogger().info("  - /yttab parse <文本>  手动解析含 %yttab_xxx% 的文本");
        } else if (!hasTab) {
            getLogger().info("未找到 TAB 插件，TAB 相关功能不可用；PAPI 占位符正常工作。");
        } else if (!hasPapi) {
            getLogger().info("未找到 PlaceholderAPI，PAPI 相关功能不可用；TAB 占位符正常工作。");
        }

        printStartupBanner();
        getServer().getPluginManager().registerEvents(this, this);

        samplingManager.start();
        displayManager = new DisplayManager(this);
        displayManager.start();
        for (Player p : Bukkit.getOnlinePlayers()) {
            samplingManager.startPlayerSampling(p);
        }

        getLogger().info("YTtab 插件已启用（平台: " + getPlatformName() + "）。");
    }

    @Override
    public void onDisable() {
        if (displayManager != null) {
            displayManager.stop();
        }
        if (samplingManager != null) {
            samplingManager.shutdown();
        }
        if (placeholderManager != null) {
            placeholderManager.shutdown();
        }
        if (scheduler != null) {
            scheduler.cancelAll();
        }
        getLogger().info("YTtab 插件已禁用。");
    }

    // ==================== 玩家加入/退出 ====================

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoinSampling(PlayerJoinEvent e) {
        if (displayManager != null) {
            displayManager.onJoin(e.getPlayer());
        }
        if (samplingManager != null) {
            samplingManager.startPlayerSampling(e.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuitSampling(PlayerQuitEvent e) {
        if (displayManager != null) {
            displayManager.onQuit(e.getPlayer());
        }
        if (samplingManager != null) {
            samplingManager.stopPlayerSampling(e.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldLoadSampling(WorldLoadEvent e) {
        if (samplingManager != null) {
            samplingManager.startWorldSampling(e.getWorld());
        }
    }

    // ==================== 命令 ====================

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        if (args.length == 0) {
            sendHelp(sender);
            return true;
        }

        String sub = args[0].toLowerCase();
        boolean isConsole = sender instanceof ConsoleCommandSender;

        switch (sub) {
            case "reload": {
                if (!sender.hasPermission("yttab.admin") && !isConsole) {
                    sender.sendMessage(colorize("&c你没有权限执行此命令！"));
                    return true;
                }
                reloadConfig();
            if (displayManager != null) {
                displayManager.reload();
                displayManager.start();
            }
                sender.sendMessage(colorize("&aYTtab 配置已重载。"));
                return true;
            }
            case "info": {
                if (!sender.hasPermission("yttab.use") && !sender.hasPermission("yttab.admin") && !isConsole) {
                    sender.sendMessage(colorize("&c你没有权限执行此命令！"));
                    return true;
                }
                showAllPlaceholders(sender);
                return true;
            }
            case "parse": {
                if (!sender.hasPermission("yttab.use") && !sender.hasPermission("yttab.admin") && !isConsole) {
                    sender.sendMessage(colorize("&c你没有权限执行此命令！"));
                    return true;
                }
                if (args.length < 2) {
                    sender.sendMessage(colorize("&e用法: /yttab parse <文本>"));
                    sender.sendMessage(colorize("&7示例: /yttab parse TPS: %yttab_tps_1% MSPT: %yttab_mspt%"));
                    return true;
                }
                StringBuilder text = new StringBuilder();
                for (int i = 1; i < args.length; i++) {
                    if (i > 1) text.append(" ");
                    text.append(args[i]);
                }
                Player p = sender instanceof Player ? (Player) sender : null;
                String parsed = placeholderManager.parsePlaceholders(p, text.toString());
                sender.sendMessage(colorize("&6解析结果: &r" + parsed));
                return true;
            }
            case "help":
            default:
                sendHelp(sender);
                return true;
        }
    }


    private void showAllPlaceholders(CommandSender sender) {
        Player p = sender instanceof Player ? (Player) sender : null;

        sender.sendMessage(colorize("&6========== YTtab 占位符当前值 =========="));
        sender.sendMessage(colorize("&e【服务器级】"));
        sender.sendMessage(colorize("  &7%yttab_online% &f→ &b" + getOnline()));
        sender.sendMessage(colorize("  &7%yttab_memory_used% &f→ &b" + getMemoryUsed() + " &7MB"));
        sender.sendMessage(colorize("  &7%yttab_memory_max% &f→ &b" + getMemoryMax() + " &7MB"));
        sender.sendMessage(colorize("  &7%yttab_uptime% &f→ &b" + getUptime()));
        sender.sendMessage(colorize("  &7%yttab_date% &f→ &b" + getDate()));
        sender.sendMessage(colorize("  &7%yttab_time% &f→ &b" + getTime()));
        sender.sendMessage(colorize("  &7%yttab_online_players_list% &f→ &b" + getOnlinePlayersList()));

        if (p != null) {
            sender.sendMessage(colorize("&e【玩家级】（当前你所在区域）"));
            sender.sendMessage(colorize("  &7%yttab_tps_1% &f→ &b" + getPlayerRegionTps(p)));
            sender.sendMessage(colorize("  &7%yttab_mspt% &f→ &b" + getPlayerRegionMspt(p)));
            sender.sendMessage(colorize("  &7%yttab_region_mspt% &f→ &b" + YTFoliaRegionHook.get(p, 0)));
            sender.sendMessage(colorize("  &7%yttab_region_tps% &f→ &b" + YTFoliaRegionHook.get(p, 1)));
            sender.sendMessage(colorize("  &7%yttab_region_load% &f→ &b" + YTFoliaRegionHook.get(p, 2)));
            sender.sendMessage(colorize("  &7%yttab_region_id% &f→ &b" + YTFoliaRegionHook.get(p, 3)));
            sender.sendMessage(colorize("  &7%yttab_ping% &f→ &b" + p.getPing() + " &7ms"));
            sender.sendMessage(colorize("  &7%yttab_uuid% &f→ &b" + p.getUniqueId()));
            sender.sendMessage(colorize("  &7%yttab_world% &f→ &r" + placeholderManager.getWorldDisplayName(p)));
            sender.sendMessage(colorize("  &7%yttab_welcome% &f→ &r" + placeholderManager.parsePlaceholders(p, getWelcomeMessage())));
        } else {
            sender.sendMessage(colorize("&e【玩家级】 &7（控制台无法显示，请在游戏内执行）"));
        }

        Set<String> animNames = placeholderManager.getAnimationNames();
        if (!animNames.isEmpty()) {
            sender.sendMessage(colorize("&e【动画】（每帧实时变化，此处显示当前帧）"));
            for (String name : animNames) {
                String value = placeholderManager.getAnimationFrame(name);
                sender.sendMessage(colorize("  &7%yttab_animation:" + name + "% &f→ &r" + value));
            }
        } else {
            sender.sendMessage(colorize("&e【动画】 &7（未配置任何动画）"));
        }

        sender.sendMessage(colorize("&6========================================="));
        sender.sendMessage(colorize("&7提示：用 &e/yttab parse <文本>&7 手动解析任意含占位符的文本"));
    }

    private void sendHelp(CommandSender sender) {
        sender.sendMessage(colorize("&6========== YTtab 帮助 =========="));
        sender.sendMessage(colorize("&e/yttab reload &7- 重载配置文件 &8(需 yttab.admin)"));
        sender.sendMessage(colorize("&e/yttab info &7- 查看所有占位符当前值"));
        sender.sendMessage(colorize("&e/yttab parse <文本> &7- 解析文本中的 %yttab_xxx% 占位符"));
        sender.sendMessage(colorize("&e/yttab help &7- 显示此帮助"));
        sender.sendMessage(colorize("&6================================="));
        sender.sendMessage(colorize("&7示例: &f/yttab parse &b当前TPS: %yttab_tps_1%&f，MSPT: %yttab_mspt%"));
    }

    @Override
    public @Nullable List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String alias, @NotNull String[] args) {
        if (args.length == 1) {
            List<String> subs = new ArrayList<>(Arrays.asList("reload", "info", "parse", "help"));
            String cur = args[0].toLowerCase();
            subs.removeIf(s -> !s.startsWith(cur));
            return subs;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("parse")) {
            return Arrays.asList(
                    "%yttab_tps_1%", "%yttab_mspt%", "%yttab_ping%",
                    "%yttab_online%", "%yttab_memory_used%",
                    "%yttab_uptime%", "%yttab_date%", "%yttab_time%",
                    "%yttab_world%", "%yttab_welcome%"
            );
        }
        return Collections.emptyList();
    }

    // ==================== 配置重载 ====================

    @Override
    public void reloadConfig() {
        super.reloadConfig();
        welcomeMessage = getConfig().getString("welcome-message", "");
        if (placeholderManager != null) {
            placeholderManager.reload();
        }
        debug("配置已重载");
    }

    // ==================== Getter ====================

    public static YTtab getInstance() { return instance; }
    public SchedulerImpl getScheduler() { return scheduler; }
    public PlaceholderManager getPlaceholderManager() { return placeholderManager; }

    public SchedulerImpl getSchedulerImpl() { return scheduler; }

    public DisplayManager getDisplayManager() { return displayManager; }
    public SamplingManager getSamplingManager() { return samplingManager; }
    public boolean isPlaceholderApiEnabled() { return placeholderApiEnabled; }

    public String getPlatformName() {
        return scheduler != null && scheduler.isFolia() ? "Folia" : "Paper/Spigot/Leaves";
    }

    /** 当前是不是 Folia（或其分支）。有缓存，避免某些版本 RegionizedServer 探测慢。 */
    private static Boolean foliaCache = null;

    public static boolean isFoliaServer() {
        if (foliaCache != null) return foliaCache;
        boolean folia;
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            folia = true;
        } catch (final Throwable ignored) {
            folia = false;
        }
        foliaCache = folia;
        return folia;
    }

    // ==================== TPS/MSPT 转发 ====================

    public static String getPlayerRegionTps(Player player) {
        if (instance == null || instance.samplingManager == null) return "20.0";
        return instance.samplingManager.getPlayerRegionTps(player);
    }

    public static String getPlayerRegionMspt(Player player) {
        if (instance == null || instance.samplingManager == null) return "50.00";
        return instance.samplingManager.getPlayerRegionMspt(player);
    }

    public static String getTps() {
        if (instance == null || instance.samplingManager == null) return "20.0";
        return instance.samplingManager.getTps();
    }

    public static String getMspt() {
        if (instance == null || instance.samplingManager == null) return "50.00";
        return instance.samplingManager.getMspt();
    }

    // ==================== 静态数据 ====================

    public static String getMemoryUsed() {
        long used = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
        return String.valueOf(used / 1024 / 1024);
    }

    public static String getMemoryMax() {
        long max = Runtime.getRuntime().maxMemory();
        return String.valueOf(max / 1024 / 1024);
    }

    public static String getOnline() {
        return String.valueOf(Bukkit.getOnlinePlayers().size());
    }

    public static String getOnlinePlayersList() {
        return Bukkit.getOnlinePlayers().stream()
                .map(Player::getName)
                .collect(Collectors.joining(", "));
    }

    public static String getUptime() {
        long uptimeMillis = System.currentTimeMillis() - instance.serverStartTime;
        Duration duration = Duration.ofMillis(uptimeMillis);
        long days = duration.toDays();
        long hours = duration.toHours() % 24;
        long minutes = duration.toMinutes() % 60;
        long seconds = duration.getSeconds() % 60;
        StringBuilder sb = new StringBuilder();
        if (days > 0) sb.append(days).append("天");
        if (hours > 0) sb.append(hours).append("小时");
        if (minutes > 0) sb.append(minutes).append("分钟");
        if (seconds > 0 || sb.length() == 0) sb.append(seconds).append("秒");
        return sb.toString();
    }

    public static String getDate() {
        return LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy年MM月dd日"));
    }

    public static String getTime() {
        return LocalTime.now().format(DateTimeFormatter.ofPattern("HH点mm分ss秒"));
    }

    public static String getWelcomeMessage() {
        return instance.welcomeMessage;
    }

    // ==================== 工具 ====================

    private void printStartupBanner() {
        ConsoleCommandSender console = Bukkit.getConsoleSender();
        String[] lines = {
                "&e██╗   ██╗████████╗████████╗ █████╗ ██████╗ ",
                "&e╚██╗ ██╔╝╚══██╔══╝╚══██╔══╝██╔══██╗██╔══██╗",
                "&e ╚████╔╝    ██║      ██║   ███████║██████╔╝",
                "&e  ╚██╔╝     ██║      ██║   ██╔══██║██╔══██╗",
                "&e   ██║      ██║      ██║   ██║  ██║██████╔╝",
                "&e   ╚═╝      ╚═╝      ╚═╝   ╚═╝  ╚═╝╚═════╝ ",
                "&e               YTtab v" + getDescription().getVersion() + " - 性能占位符"
        };
        for (String line : lines) {
            console.sendMessage(ChatColor.translateAlternateColorCodes('&', line));
        }
    }

    public static String colorize(String message) {
        if (message == null) return null;
        Pattern hexPattern = Pattern.compile("#([0-9a-fA-F]{6})");
        Matcher matcher = hexPattern.matcher(message);
        StringBuffer sb = new StringBuffer();
        while (matcher.find()) {
            String hex = matcher.group(1);
            StringBuilder replacement = new StringBuilder("§x");
            for (char c : hex.toCharArray()) {
                replacement.append('§').append(c);
            }
            matcher.appendReplacement(sb, replacement.toString());
        }
        matcher.appendTail(sb);
        return ChatColor.translateAlternateColorCodes('&', sb.toString());
    }

    public static void debug(String message) {
        if (instance != null && instance.getConfig().getBoolean("debug", false)) {
            instance.getLogger().info("[DEBUG] " + message);
        }
    }
}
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

    // ==================== Lifecycle ====================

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
            getLogger().warning("Command yttab is not defined in plugin.yml!");
        }

        boolean hasTab = Bukkit.getPluginManager().getPlugin("TAB") != null;
        boolean hasPapi = Bukkit.getPluginManager().getPlugin("PlaceholderAPI") != null;

        if (hasTab) {
            try {
                if (new TabHook(this).register()) {
                    getLogger().info("Placeholders registered via TAB API; TAB can resolve them without PAPI.");
                    new TabHook(this).hookReloadAndWatchdog(this.scheduler);
                } else {
                    getLogger().warning("TAB API registration failed; falling back to PAPI.");
                }
            } catch (Throwable t) {
                getLogger().warning("TAB API call failed (TAB version may be incompatible): " + t.getMessage());
            }
        }

        if (hasPapi) {
            placeholderApiEnabled = true;
            new YTtabExpansion(this).register();
            getLogger().info("PlaceholderAPI expansion registered; all YTtab placeholders are supported.");
        }

        if (!hasTab && !hasPapi) {
            getLogger().info("TAB and PlaceholderAPI not found; YTtab still works normally:");
            getLogger().info("  - /yttab info          Show current values of all placeholders");
            getLogger().info("  - /yttab parse <text>  Manually parse text containing %yttab_xxx%");
        } else if (!hasTab) {
            getLogger().info("TAB plugin not found; TAB features are not available. PAPI placeholders are working.");
        } else if (!hasPapi) {
            getLogger().info("PlaceholderAPI not found; PAPI features are not available. TAB placeholders are working.");
        }

        printStartupBanner();
        getServer().getPluginManager().registerEvents(this, this);

        samplingManager.start();
        displayManager = new DisplayManager(this);
        displayManager.start();
        for (Player p : Bukkit.getOnlinePlayers()) {
            samplingManager.startPlayerSampling(p);
        }

        getLogger().info("YTtab enabled (platform: " + getPlatformName() + ").");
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
        getLogger().info("YTtab disabled.");
    }

    // ==================== Player join/quit ====================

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

    // ==================== Command ====================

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
                    sender.sendMessage(colorize("&cYou do not have permission to execute this command!"));
                    return true;
                }
                reloadConfig();
            if (displayManager != null) {
                displayManager.reload();
                displayManager.start();
            }
                sender.sendMessage(colorize("&aYTtab configuration reloaded."));
                return true;
            }
            case "info": {
                if (!sender.hasPermission("yttab.use") && !sender.hasPermission("yttab.admin") && !isConsole) {
                    sender.sendMessage(colorize("&cYou do not have permission to execute this command!"));
                    return true;
                }
                showAllPlaceholders(sender);
                return true;
            }
            case "parse": {
                if (!sender.hasPermission("yttab.use") && !sender.hasPermission("yttab.admin") && !isConsole) {
                    sender.sendMessage(colorize("&cYou do not have permission to execute this command!"));
                    return true;
                }
                if (args.length < 2) {
                    sender.sendMessage(colorize("&eUsage: /yttab parse <text>"));
                    sender.sendMessage(colorize("&7Example: /yttab parse TPS: %yttab_tps_1% MSPT: %yttab_mspt%"));
                    return true;
                }
                StringBuilder text = new StringBuilder();
                for (int i = 1; i < args.length; i++) {
                    if (i > 1) text.append(" ");
                    text.append(args[i]);
                }
                Player p = sender instanceof Player ? (Player) sender : null;
                String parsed = placeholderManager.parsePlaceholders(p, text.toString());
                sender.sendMessage(colorize("&6Parsed result: &r" + parsed));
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

        sender.sendMessage(colorize("&6========== YTtab placeholder values =========="));
        sender.sendMessage(colorize("&e[Server]"));
        sender.sendMessage(colorize("  &7%yttab_online% &f→ &b" + getOnline()));
        sender.sendMessage(colorize("  &7%yttab_memory_used% &f→ &b" + getMemoryUsed() + " &7MB"));
        sender.sendMessage(colorize("  &7%yttab_memory_max% &f→ &b" + getMemoryMax() + " &7MB"));
        sender.sendMessage(colorize("  &7%yttab_uptime% &f→ &b" + getUptime()));
        sender.sendMessage(colorize("  &7%yttab_date% &f→ &b" + getDate()));
        sender.sendMessage(colorize("  &7%yttab_time% &f→ &b" + getTime()));
        sender.sendMessage(colorize("  &7%yttab_online_players_list% &f→ &b" + getOnlinePlayersList()));

        if (p != null) {
            sender.sendMessage(colorize("&e[Player] (your current region)"));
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
            sender.sendMessage(colorize("&e[Player] &7(not shown in console; run this in game)"));
        }

        Set<String> animNames = placeholderManager.getAnimationNames();
        if (!animNames.isEmpty()) {
            sender.sendMessage(colorize("&e[Animation] (changes every frame; current frame shown)"));
            for (String name : animNames) {
                String value = placeholderManager.getAnimationFrame(name);
                sender.sendMessage(colorize("  &7%yttab_animation:" + name + "% &f→ &r" + value));
            }
        } else {
            sender.sendMessage(colorize("&e[Animation] &7(no animations configured)"));
        }

        sender.sendMessage(colorize("&6========================================="));
        sender.sendMessage(colorize("&7Tip: use &e/yttab parse <text>&7 to manually parse any text containing placeholders"));
    }

    private void sendHelp(CommandSender sender) {
        sender.sendMessage(colorize("&6========== YTtab help =========="));
        sender.sendMessage(colorize("&e/yttab reload &7- Reload the configuration &8(requires yttab.admin)"));
        sender.sendMessage(colorize("&e/yttab info &7- Show current values of all placeholders"));
        sender.sendMessage(colorize("&e/yttab parse <text> &7- Parse %yttab_xxx% placeholders in text"));
        sender.sendMessage(colorize("&e/yttab help &7- Show this help"));
        sender.sendMessage(colorize("&6================================="));
        sender.sendMessage(colorize("&7Example: &f/yttab parse &bTPS: %yttab_tps_1%&f, MSPT: %yttab_mspt%"));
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

    // ==================== Configuration reload ====================

    @Override
    public void reloadConfig() {
        super.reloadConfig();
        welcomeMessage = getConfig().getString("welcome-message", "");
        if (placeholderManager != null) {
            placeholderManager.reload();
        }
        debug("Configuration reloaded");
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

    /** Whether the server is Folia (or a fork of it). Cached, to avoid slow RegionizedServer detection on some versions. */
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

    // ==================== TPS/MSPT forwarding ====================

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

    // ==================== Static data ====================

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
        if (days > 0) sb.append(days).append("d");
        if (hours > 0) sb.append(hours).append("h");
        if (minutes > 0) sb.append(minutes).append("m");
        if (seconds > 0 || sb.length() == 0) sb.append(seconds).append("s");
        return sb.toString();
    }

    public static String getDate() {
        return LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd"));
    }

    public static String getTime() {
        return LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"));
    }

    public static String getWelcomeMessage() {
        return instance.welcomeMessage;
    }

    // ==================== Utilities ====================

    private void printStartupBanner() {
        ConsoleCommandSender console = Bukkit.getConsoleSender();
        String[] lines = {
                "&e██╗   ██╗████████╗████████╗ █████╗ ██████╗ ",
                "&e╚██╗ ██╔╝╚══██╔══╝╚══██╔══╝██╔══██╗██╔══██╗",
                "&e ╚████╔╝    ██║      ██║   ███████║██████╔╝",
                "&e  ╚██╔╝     ██║      ██║   ██╔══██║██╔══██╗",
                "&e   ██║      ██║      ██║   ██║  ██║██████╔╝",
                "&e   ╚═╝      ╚═╝      ╚═╝   ╚═╝  ╚═╝╚═════╝ ",
                "&e               YTtab v" + getDescription().getVersion() + " - Performance placeholders"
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
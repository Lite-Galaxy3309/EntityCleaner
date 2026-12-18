package com.minecraftwork.entitycleaner;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * /cleaner 指令的全部子命令、参数解析与 Tab 补全。
 */
public class CleanerCommand implements CommandExecutor, TabCompleter {

    private static final MiniMessage MINI = MiniMessage.miniMessage();
    private static final List<String> SUBCOMMANDS = List.of(
            "help", "clean", "mobs", "hostile", "neutral", "passive", "drops",
            "vehicle", "decor", "other",
            "items", "radius", "world", "timer", "info", "preview", "undo", "reload",
            "optimize", "perf", "memory");
    private static final List<String> BOOLEANS = List.of("true", "false", "on", "off");

    private final EntityCleanerPlugin plugin;

    /** 自动循环的 BossBar(全局一条)。 */
    private BossBar autoBossBar;
    private boolean bossBarVisible;

    /** 单次最多记录多少个被清理的实体位置,用于 /cleaner undo 提示(仅统计,不做真实回滚)。 */
    private int lastRemoved;

    public CleanerCommand(EntityCleanerPlugin plugin) {
        this.plugin = plugin;
    }

    /* ------------------------------------------------------------------ */
    /*  指令入口                                                            */
    /* ------------------------------------------------------------------ */

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            cleanWithDefaults(sender, null);
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        String[] rest = Arrays.copyOfRange(args, 1, args.length);

        switch (sub) {
            case "help", "?", "帮助" -> sendHelp(sender);
            case "clean", "clear", "清理" -> cleanWithDefaults(sender, rest);
            case "mobs", "mob", "生物" -> cleanMobs(sender, rest);
            case "hostile", "monster", "敌对" -> cleanSingle(sender, MobCategory.HOSTILE, rest);
            case "neutral", "中立" -> cleanSingle(sender, MobCategory.NEUTRAL, rest);
            case "passive", "animal", "被动" -> cleanSingle(sender, MobCategory.PASSIVE, rest);
            case "drops", "drop", "item", "掉落物" -> cleanSingle(sender, MobCategory.DROP, rest);
            case "other", "其他" -> cleanSingle(sender, MobCategory.OTHER, rest);
            case "vehicle", "vehicles", "boat", "minecart", "载具", "船", "矿车" ->
                    cleanSingle(sender, MobCategory.VEHICLE, rest);
            case "decor", "decoration", "frame", "painting", "armorstand",
                 "展示物", "展示框", "画", "盔甲架" -> cleanSingle(sender, MobCategory.DECOR, rest);
            case "cats", "categories", "分类" -> sendCategories(sender);
            case "items", "itemfilter", "物品" -> cleanItems(sender, rest);
            case "radius", "r", "范围" -> sendRadius(sender, rest);
            case "world", "w", "世界" -> sendWorld(sender, rest);
            case "timer", "auto", "schedule", "loop", "循环" -> handleTimer(sender, rest);
            case "now", "run" -> runNow(sender);
            case "info", "status", "状态" -> sendInfo(sender);
            case "preview", "count", "预览" -> preview(sender, rest);
            case "undo", "撤销" -> sendUndo(sender);
            case "optimize", "opt", "优化", "release" -> optimize(sender, rest);
            case "perf", "tps", "performance", "性能" -> sendPerformance(sender);
            case "memory", "mem", "gc", "内存", "释放" -> memory(sender, rest);
            case "reload", "重载" -> reload(sender);
            default -> {
                Messages.error(sender, "未知的子命令: <white>" + args[0]);
                Messages.info(sender, "输入 <white>/cleaner help</white> 查看全部用法。");
            }
        }
        return true;
    }

    /* ------------------------------------------------------------------ */
    /*  默认清理:一切生物 + 掉落物(不含载具/展示物/其他非生物实体)          */
    /* ------------------------------------------------------------------ */

    private void cleanWithDefaults(CommandSender sender, String[] args) {
        double radius = plugin.configManager().getDefaultRadius();
        Location center = null;

        // 支持 /cleaner clean 50 这种简写
        for (String arg : args) {
            Double parsed = parseRadius(arg);
            if (parsed != null) {
                radius = parsed;
            } else if (arg.equalsIgnoreCase("all") || arg.equalsIgnoreCase("全图")) {
                radius = 0;
            }
        }

        String worldName = plugin.configManager().getDefaultWorld();
        World world = plugin.resolveWorld(worldName, asPlayer(sender));
        if (world == null) {
            Messages.error(sender, "找不到目标世界,请检查 config.yml 的 defaults.world。");
            return;
        }
        if (radius > 0) {
            center = asPlayer(sender) != null ? asPlayer(sender).getLocation() : world.getSpawnLocation();
        }

        double max = plugin.configManager().getMaxRadius();
        if (radius > max) {
            Messages.warn(sender, String.format("半径 %.1f 超过上限 %.1f,已自动收窄。", radius, max));
            radius = max;
        }

        Set<MobCategory> categories = CleanerEngine.everythingExceptProtected();
        Set<Material> noFilter = Collections.emptySet();
        execute(sender, label("默认清理(生物+掉落物,不含载具/展示物)"), categories, world, center, radius,
                noFilter, false);
    }

    /* ------------------------------------------------------------------ */
    /*  按分类清理                                                          */
    /* ------------------------------------------------------------------ */

    private void cleanMobs(CommandSender sender, String[] args) {
        if (args.length == 0) {
            Messages.warn(sender, "用法: <white>/cleaner mobs <分类...> [半径|all]");
            Messages.info(sender, "可用分类: <white>" + MobCategory.keysJoined()
                    + "</white>,也可以写 <white>all</white> 表示全部生物与掉落物(不含载具/展示物)。");
            return;
        }
        Set<MobCategory> categories = EnumSet.noneOf(MobCategory.class);
        Double radius = null;
        List<String> unknown = new ArrayList<>();
        boolean everything = false;

        for (String arg : args) {
            Double parsed = parseRadius(arg);
            if (parsed != null) {
                radius = parsed;
                continue;
            }
            if (arg.equalsIgnoreCase("all") || arg.equalsIgnoreCase("everything") || arg.equals("全部")) {
                everything = true;
                continue;
            }
            MobCategory category = EntityClassifier.parseCategory(arg);
            if (category != null) {
                categories.add(category);
            } else {
                unknown.add(arg);
            }
        }

        if (everything) {
            categories = CleanerEngine.everythingExceptProtected();
        }
        if (!unknown.isEmpty()) {
            Messages.error(sender, "无法识别的分类: <white>" + String.join(", ", unknown));
            Messages.info(sender, "可用分类: <white>" + MobCategory.keysJoined() + "</white> / <white>all</white>");
            return;
        }
        if (categories.isEmpty()) {
            Messages.error(sender, "没有指定任何分类。可用: <white>" + MobCategory.keysJoined() + "</white> / <white>all</white>");
            return;
        }

        World world = resolveTargetWorld(sender);
        if (world == null) {
            return;
        }
        double radiusValue = radius != null ? radius : plugin.configManager().getDefaultRadius();
        Location center = radiusValue > 0
                ? (asPlayer(sender) != null ? asPlayer(sender).getLocation() : world.getSpawnLocation())
                : null;

        execute(sender, "分类清理 " + describeCategories(categories), categories, world, center, radiusValue,
                Collections.emptySet(), false);
    }

    private void cleanSingle(CommandSender sender, MobCategory category, String[] args) {
        String[] merged = new String[args.length + 1];
        merged[0] = category.getKey();
        System.arraycopy(args, 0, merged, 1, args.length);
        cleanMobs(sender, merged);
    }

    /* ------------------------------------------------------------------ */
    /*  按物品白名单清理掉落物                                               */
    /* ------------------------------------------------------------------ */

    private void cleanItems(CommandSender sender, String[] args) {
        if (args.length == 0) {
            Messages.warn(sender, "用法: <white>/cleaner items <物品id...> [半径|all]");
            Messages.info(sender, "例如: <white>/cleaner items rotten_flesh bone 100</white>");
            return;
        }
        Set<Material> materials = new LinkedHashSet<>();
        List<String> unknown = new ArrayList<>();
        Double radius = null;

        for (String arg : args) {
            Double parsed = parseRadius(arg);
            if (parsed != null) {
                radius = parsed;
                continue;
            }
            if (arg.equalsIgnoreCase("all") || arg.equals("全部")) {
                radius = Double.valueOf(0);
                continue;
            }
            Material material = Material.matchMaterial(arg);
            if (material == null || !material.isItem()) {
                unknown.add(arg);
            } else {
                materials.add(material);
            }
        }
        if (!unknown.isEmpty()) {
            Messages.error(sender, "无法识别的物品: <white>" + String.join(", ", unknown));
            return;
        }
        if (materials.isEmpty()) {
            Messages.error(sender, "至少要指定一个物品。");
            return;
        }

        World world = resolveTargetWorld(sender);
        if (world == null) {
            return;
        }
        double radiusValue = radius != null ? radius : plugin.configManager().getDefaultRadius();
        Location center = radiusValue > 0
                ? (asPlayer(sender) != null ? asPlayer(sender).getLocation() : world.getSpawnLocation())
                : null;

        execute(sender, "按物品清理 " + materials.stream().map(m -> m.name().toLowerCase(Locale.ROOT))
                        .collect(Collectors.joining(", ")),
                EnumSet.of(MobCategory.DROP), world, center, radiusValue, materials, false);
    }

    /* ------------------------------------------------------------------ */
    /*  统一的执行 + 结果输出                                               */
    /* ------------------------------------------------------------------ */

    private void execute(CommandSender sender, String title, Set<MobCategory> categories, World world,
                         Location center, double radius, Set<Material> itemFilter, boolean silentOfNothing) {
        if (world == null) {
            Messages.error(sender, "找不到目标世界。");
            return;
        }
        if (categories.isEmpty()) {
            Messages.error(sender, "没有可清理的分类。");
            return;
        }
        if (radius > 0 && center == null) {
            Messages.error(sender, "执行范围清理需要指定中心点,请在游戏内执行或改用 all。");
            return;
        }

        CleanerEngine.CleanRequest request = new CleanerEngine.CleanRequest(
                categories, world, center, radius, itemFilter,
                plugin.configManager().isKeepNamed(), plugin.configManager().isKeepTamed(),
                plugin.configManager().getMaxPerRun());

        CleanerEngine.Result result;
        try {
            result = CleanerEngine.clean(request);
        } catch (Exception exception) {
            plugin.logError("清理时发生异常", exception);
            Messages.error(sender, "清理过程中出错,详情见控制台。");
            return;
        }
        lastRemoved = result.getTotal();

        String rangeText = request.isRanged()
                ? String.format("%.1f 格", radius)
                : "全图";
        Messages.success(sender, String.format("清理完成 <dark_gray>[%s | %s | %s]",
                title, world.getName(), rangeText));
        Messages.info(sender, "共清理 <white>" + result.getTotal() + "</white> 个实体。");
        for (MobCategory category : MobCategory.selectable()) {
            int count = result.getCount(category);
            if (count > 0) {
                Messages.send(sender, "  " + category.getColored() + " <dark_gray>»</dark_gray> <white>" + count);
            }
        }
        if (result.getSkippedProtected() > 0) {
            Messages.send(sender, "  <aqua>已保护 <dark_gray>»</dark_gray> <white>" + result.getSkippedProtected()
                    + " <gray>(玩家/村民/Boss/宠物/命名生物)");
        }
        if (result.getSkippedFilter() > 0) {
            Messages.send(sender, "  <gray>不符合物品白名单而跳过 <dark_gray>»</dark_gray> <white>"
                    + result.getSkippedFilter());
        }
        if (result.isTruncated()) {
            Messages.warn(sender, "已达到单次清理上限 (limits.max-entities-per-run),剩余实体未处理。");
        }
        if (!result.getSamples().isEmpty()) {
            Messages.send(sender, "  <dark_gray>示例: <gray>" + String.join("<dark_gray>, <gray>", result.getSamples()));
        }
        if (result.getTotal() == 0 && !silentOfNothing) {
            Messages.info(sender, "这个范围里没有符合条件的实体。");
        }

        Location feedbackAt = request.isRanged() ? center : world.getSpawnLocation();
        plugin.playFeedback(feedbackAt);
    }

    private void preview(CommandSender sender, String[] args) {
        World world = resolveTargetWorld(sender);
        if (world == null) {
            return;
        }
        Set<MobCategory> categories = args.length == 0
                ? CleanerEngine.everythingExceptProtected()
                : parseCategoryArgs(args);
        if (categories.isEmpty()) {
            Messages.error(sender, "没有可预览的分类。");
            return;
        }
        double radius = plugin.configManager().getDefaultRadius();
        Location center = radius > 0
                ? (asPlayer(sender) != null ? asPlayer(sender).getLocation() : world.getSpawnLocation())
                : null;

        CleanerEngine.Result result = CleanerEngine.preview(new CleanerEngine.CleanRequest(
                categories, world, center, radius, Collections.emptySet(),
                plugin.configManager().isKeepNamed(), plugin.configManager().isKeepTamed(),
                plugin.configManager().getMaxPerRun()));

        Messages.info(sender, "预览(不会真的删除) <dark_gray>[ " + world.getName() + " | "
                + (radius > 0 ? String.format("%.1f 格", radius) : "全图") + " ]");
        Messages.send(sender, "  预计可清理 <white>" + result.getTotal() + "</white> 个实体");
        for (MobCategory category : MobCategory.selectable()) {
            int count = result.getCount(category);
            if (count > 0) {
                Messages.send(sender, "  " + category.getColored() + " <dark_gray>»</dark_gray> <white>" + count);
            }
        }
        if (result.getSkippedProtected() > 0) {
            Messages.send(sender, "  <aqua>将跳过(受保护) <dark_gray>»</dark_gray> <white>" + result.getSkippedProtected());
        }
    }

    private Set<MobCategory> parseCategoryArgs(String[] args) {
        Set<MobCategory> categories = EnumSet.noneOf(MobCategory.class);
        for (String arg : args) {
            if (arg.equalsIgnoreCase("all") || arg.equals("全部")) {
                return CleanerEngine.everythingExceptProtected();
            }
            MobCategory category = EntityClassifier.parseCategory(arg);
            if (category != null) {
                categories.add(category);
            }
        }
        return categories;
    }

    /* ------------------------------------------------------------------ */
    /*  循环清理                                                            */
    /* ------------------------------------------------------------------ */

    private void handleTimer(CommandSender sender, String[] args) {
        if (args.length == 0) {
            sendTimerStatus(sender);
            return;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "on", "start", "enable", "开启" -> {
                if (plugin.isAutoRunning()) {
                    Messages.info(sender, "循环清理已经在运行了。");
                    return;
                }
                plugin.startAuto();
                broadcastTimer("循环清理已开启");
                Messages.success(sender, "循环清理已开启,间隔 <white>"
                        + plugin.autoSettings().intervalSeconds() + "</white> 秒。");
            }
            case "off", "stop", "disable", "关闭" -> {
                if (!plugin.isAutoRunning()) {
                    Messages.info(sender, "循环清理当前没有在运行。");
                    return;
                }
                plugin.stopAuto();
                broadcastTimer("循环清理已关闭");
                Messages.success(sender, "循环清理已关闭,配置里的开关没有改动。");
            }
            case "now", "run", "立即" -> runNow(sender);
            case "status", "状态" -> sendTimerStatus(sender);
            case "interval", "time", "间隔" -> {
                int seconds = parseInt(args.length > 1 ? args[1] : null, -1);
                if (seconds <= 0) {
                    Messages.error(sender, "用法: <white>/cleaner timer interval <秒数>");
                    return;
                }
                int min = plugin.configManager().getMinIntervalSeconds();
                if (seconds < min) {
                    Messages.warn(sender, "间隔不能小于 " + min + " 秒,已调整为 " + min + " 秒。");
                    seconds = min;
                }
                plugin.configManager().config().set(ConfigManager.PATH_INTERVAL, seconds);
                plugin.configManager().config().set(ConfigManager.PATH_SCHEDULE, true);
                plugin.saveConfig();
                if (plugin.isAutoRunning()) {
                    plugin.startAuto();
                }
                Messages.success(sender, "自动清理间隔已设为 <white>" + seconds + "</white> 秒。");
            }
            case "world" -> {
                if (args.length < 2) {
                    Messages.error(sender, "用法: <white>/cleaner timer world <世界名|auto>");
                    return;
                }
                String value = args[1].equalsIgnoreCase("auto") ? "" : args[1];
                if (!value.isBlank() && Bukkit.getWorld(value) == null) {
                    Messages.error(sender, "找不到世界 <white>" + value + "</white>。可用: <white>"
                            + String.join(", ", EntityCleanerPlugin.worldNames()));
                    return;
                }
                plugin.configManager().config().set(ConfigManager.PATH_WORLD, value);
                plugin.saveConfig();
                if (plugin.isAutoRunning()) {
                    plugin.startAuto();
                }
                Messages.success(sender, value.isBlank()
                        ? "自动清理范围已设为 <white>所有世界</white>。"
                        : "自动清理世界已设为 <white>" + value + "</white>。");
            }
            case "radius", "range" -> {
                if (args.length < 2) {
                    Messages.error(sender, "用法: <white>/cleaner timer radius <半径|all>");
                    return;
                }
                Double radius = args[1].equalsIgnoreCase("all") ? Double.valueOf(0) : parseRadius(args[1]);
                if (radius == null) {
                    Messages.error(sender, "半径必须是非负数字,或用 all 表示全图。");
                    return;
                }
                plugin.configManager().config().set(ConfigManager.PATH_RADIUS, radius);
                plugin.saveConfig();
                if (plugin.isAutoRunning()) {
                    plugin.startAuto();
                }
                Messages.success(sender, radius > 0
                        ? String.format("自动清理半径已设为 <white>%.1f</white> 格(以各世界出生点为中心)。", radius)
                        : "自动清理半径已设为 <white>全图</white>。");
            }
            case "cats", "categories", "分类" -> {
                if (args.length < 2) {
                    Messages.error(sender, "用法: <white>/cleaner timer cats <分类...>");
                    return;
                }
                String raw = String.join(",", Arrays.copyOfRange(args, 1, args.length));
                Set<MobCategory> categories = EntityCleanerPlugin.parseCategories(raw);
                if (categories.isEmpty()) {
                    Messages.error(sender, "没有识别到有效分类。可用: <white>" + MobCategory.keysJoined() + "</white> / all");
                    return;
                }
                List<String> keys = categories.stream().map(MobCategory::getKey).collect(Collectors.toList());
                plugin.configManager().config().set(ConfigManager.PATH_CATEGORIES, String.join(",", keys));
                plugin.saveConfig();
                if (plugin.isAutoRunning()) {
                    plugin.startAuto();
                }
                Messages.success(sender, "自动清理分类已设为 <white>" + String.join(", ", keys) + "</white>。");
            }
            default -> {
                Messages.error(sender, "未知参数: <white>" + args[0]);
                Messages.info(sender, "用法: <white>/cleaner timer [on|off|now|status|interval <秒>|radius <半径|all>|world <世界>|cats <分类...>]");
            }
        }
    }

    private void runNow(CommandSender sender) {
        if (!plugin.isAutoRunning()) {
            Messages.warn(sender, "循环清理没有在运行,先用 <white>/cleaner timer on</white> 开启;"
                    + "或者直接用 <white>/cleaner clean</white> 清理一次。");
            return;
        }
        plugin.runAutoNow();
        Messages.success(sender, "已立即执行一次循环清理。");
    }

    private void broadcastTimer(String text) {
        plugin.broadcast("<aqua>⏱ " + text);
    }

    private void sendTimerStatus(CommandSender sender) {
        EntityCleanerPlugin.AutoSettings settings = plugin.autoSettings();
        Messages.send(sender, "<dark_gray>――― <gradient:#7fd1ff:#3b82f6><bold>循环清理状态</bold></gradient> <dark_gray>―――");
        Messages.send(sender, "  运行中: " + (plugin.isAutoRunning() ? "<green>是" : "<red>否")
                + " <dark_gray>(config 开关: " + (plugin.isScheduleEnabled() ? "<green>开" : "<red>关") + "<dark_gray>)");
        if (settings != null) {
            Messages.send(sender, "  间隔: <white>" + settings.intervalSeconds() + " 秒");
            Messages.send(sender, "  分类: <white>" + describeCategories(settings.categories()));
            Messages.send(sender, "  范围: <white>" + (settings.radius() > 0
                    ? String.format("%.1f 格(各世界出生点)", settings.radius()) : "全图"));
            Messages.send(sender, "  世界: <white>" + (settings.worldName() == null ? "所有世界" : settings.worldName()));
        }
        long next = plugin.secondsUntilNextRun();
        if (next >= 0) {
            Messages.send(sender, "  下次执行: <white>" + next + " 秒后");
        }
    }

    /* ------------------------------------------------------------------ */
    /*  查询类子命令                                                        */
    /* ------------------------------------------------------------------ */

    private void sendRadius(CommandSender sender, String[] args) {
        if (args.length == 0) {
            Messages.info(sender, "默认半径: <white>" + plugin.configManager().getDefaultRadius()
                    + "</white> (0 = 全图);上限: <white>" + plugin.configManager().getMaxRadius());
            Messages.info(sender, "用法: <white>/cleaner radius <半径|all></white>");
            return;
        }
        Double radius = args[0].equalsIgnoreCase("all") ? Double.valueOf(0) : parseRadius(args[0]);
        if (radius == null) {
            Messages.error(sender, "半径必须是非负数字,或用 all 表示全图。");
            return;
        }
        plugin.configManager().config().set(ConfigManager.PATH_DEFAULT_RADIUS, radius);
        plugin.saveConfig();
        Messages.success(sender, radius > 0
                ? String.format("默认清理半径已设为 <white>%.1f</white> 格。", radius)
                : "默认清理半径已设为 <white>全图</white>。");
    }

    private void sendWorld(CommandSender sender, String[] args) {
        if (args.length == 0) {
            Messages.info(sender, "可用世界: <white>" + String.join(", ", EntityCleanerPlugin.worldNames()));
            Messages.info(sender, "默认世界: <white>"
                    + (plugin.configManager().getDefaultWorld() == null ? "跟随执行者" : plugin.configManager().getDefaultWorld()));
            return;
        }
        String name = args[0].equalsIgnoreCase("auto") ? "" : args[0];
        if (!name.isBlank() && Bukkit.getWorld(name) == null) {
            Messages.error(sender, "找不到世界 <white>" + name + "</white>。可用: <white>"
                    + String.join(", ", EntityCleanerPlugin.worldNames()));
            return;
        }
        plugin.configManager().config().set(ConfigManager.PATH_DEFAULT_WORLD, name);
        plugin.saveConfig();
        Messages.success(sender, name.isBlank()
                ? "默认世界已设为 <white>跟随执行者所在世界</white>。"
                : "默认世界已设为 <white>" + name + "</white>。");
    }

    private void sendCategories(CommandSender sender) {
        Messages.send(sender, "<dark_gray>――― <gradient:#7fd1ff:#3b82f6><bold>可清理分类</bold></gradient> <dark_gray>―――");
        for (MobCategory category : MobCategory.selectable()) {
            Messages.send(sender, "  <white>/cleaner " + category.getKey()
                    + " <dark_gray>- " + category.getColored() + " <dark_gray>" + category.getDescription());
        }
        Messages.send(sender, "  <white>/cleaner clean <dark_gray>- <gray>只清生物与掉落物,<white>不会</white>动船/矿车/展示框/画/盔甲架");
        Messages.send(sender, "  <gray>载具与展示物是玩家财物,要清请显式用 <white>/cleaner vehicle</white> 或 <white>/cleaner decor</white>");
        Messages.send(sender, "  <aqua>Boss 级生物(末影龙 / 循声守卫 / 凋零 / 远古守卫者 / 末影水晶)永远保留。");
    }

    private void sendInfo(CommandSender sender) {
        Messages.send(sender, "<dark_gray>――― <gradient:#7fd1ff:#3b82f6><bold>EntityCleaner</bold></gradient> <dark_gray>―――");
        Messages.send(sender, "  版本: <white>" + plugin.getPluginMeta().getVersion());
        Messages.send(sender, "  默认半径: <white>" + plugin.configManager().getDefaultRadius()
                + " <dark_gray>(0 = 全图)");
        Messages.send(sender, "  默认世界: <white>"
                + (plugin.configManager().getDefaultWorld() == null ? "跟随执行者" : plugin.configManager().getDefaultWorld()));
        Messages.send(sender, "  单次上限: <white>" + (plugin.configManager().getMaxPerRun() == 0
                ? "无限制" : plugin.configManager().getMaxPerRun()));
        Messages.send(sender, "  保护命名生物: <white>" + plugin.configManager().isKeepNamed()
                + " <dark_gray>| 保护已驯服宠物: <white>" + plugin.configManager().isKeepTamed());
        Messages.send(sender, "  循环清理: " + (plugin.isAutoRunning() ? "<green>运行中" : "<red>已停止"));
        for (World world : Bukkit.getWorlds()) {
            Messages.send(sender, "  <gray>" + world.getName() + " <dark_gray>»</dark_gray> <white>"
                    + world.getEntities().size() + " <gray>个实体");
        }
    }

    /* ------------------------------------------------------------------ */
    /*  性能优化与资源释放                                                   */
    /* ------------------------------------------------------------------ */

    /** /cleaner optimize [chunks|entities|all|status] */
    private void optimize(CommandSender sender, String[] args) {
        // 整个优化子系统(含开关与状态查询)统一由 cleaner.optimize 把关
        if (!sender.hasPermission("cleaner.optimize")) {
            Messages.error(sender, "你没有权限使用优化功能 (cleaner.optimize)。");
            return;
        }
        if (args.length > 0) {
            String mode = args[0].toLowerCase(Locale.ROOT);
            if (mode.equals("status") || mode.equals("状态")) {
                sendOptimizeStatus(sender);
                return;
            }
            if (mode.equals("on") || mode.equals("off") || mode.equals("开启") || mode.equals("关闭")) {
                boolean enable = mode.equals("on") || mode.equals("开启");
                plugin.configManager().config().set(ConfigManager.PATH_OPT_SCHEDULE, enable);
                plugin.saveConfig();
                if (enable) {
                    plugin.startAutoOptimize();
                } else {
                    plugin.stopAutoOptimize();
                }
                Messages.success(sender, "自动优化已" + (enable ? "开启" : "关闭") + "。");
                return;
            }
        }

        if (!plugin.configManager().isOptimizeEnabled()) {
            Messages.error(sender, "优化功能已在 config.yml 里被关闭 (optimize.enabled: false)。");
            return;
        }
        if (plugin.optimizer().isRunning()) {
            Messages.warn(sender, "已经有一次优化正在执行,请稍候。剩余待卸载区块: <white>"
                    + plugin.optimizer().pendingChunks());
            return;
        }

        ResourceOptimizer.OptimizeRequest request = plugin.buildOptimizeRequest();
        if (request == null) {
            Messages.error(sender, "无法构造优化任务,请检查 config.yml 的 optimize 段。");
            return;
        }

        PerformanceMonitor.Snapshot before = PerformanceMonitor.capture();
        Messages.info(sender, "开始优化 <dark_gray>[优化前 TPS <white>"
                + String.format(Locale.ROOT, "%.1f", before.tps())
                + "</white> | 内存 <white>" + String.format(Locale.ROOT, "%.0f%%", before.memoryPercent())
                + "</white> | 区块 <white>" + before.loadedChunks() + "</white>]");

        boolean started = plugin.optimizer().start(request, result -> {
            PerformanceMonitor.Snapshot after = PerformanceMonitor.capture();
            Messages.success(sender, "优化完成 <dark_gray>" + result.summary());
            Messages.send(sender, "  <gray>卸载区块 <dark_gray>»</dark_gray> <white>" + result.getChunksUnloaded()
                    + "</white> <dark_gray>/ " + result.getChunksAttempted() + " 个候选");
            Messages.send(sender, "  <gray>清理掉落物 <dark_gray>»</dark_gray> <white>" + result.getItemsCleared()
                    + "</white> <dark_gray>| <gray>合并堆叠 <dark_gray>»</dark_gray> <white>" + result.getStacksMerged()
                    + "</white> <dark_gray>| <gray>清理经验球 <dark_gray>»</dark_gray> <white>" + result.getOrbsCleared());
            if (result.getWorldsSaved() > 0) {
                Messages.send(sender, "  <gray>已保存世界 <dark_gray>»</dark_gray> <white>" + result.getWorldsSaved() + " 个");
            }
            if (result.isTruncated()) {
                Messages.warn(sender, "已达到单次处理上限,剩下的部分下次再处理。");
            }
            Messages.info(sender, "优化后 TPS <white>" + String.format(Locale.ROOT, "%.1f", after.tps())
                    + "</white> <dark_gray>| 内存 <white>" + String.format(Locale.ROOT, "%.0f%%", after.memoryPercent())
                    + "</white> <dark_gray>| 区块 <white>" + after.loadedChunks() + "</white>");

            // 区块刚卸载完,这时候回收最有效
            MemoryReleaser releaser = plugin.memoryReleaser();
            if (releaser != null && plugin.configManager().isReleaseMemory()) {
                Messages.info(sender, "接着释放内存…");
                releaser.release(false, report -> {
                    Messages.success(sender, "内存释放 <dark_gray>" + report.summary());
                    Messages.send(sender, "  <gray>释放前 <dark_gray>»</dark_gray> <white>"
                            + PerformanceMonitor.formatBytes(report.usedBefore())
                            + "</white> <dark_gray>→</dark_gray> <white>"
                            + PerformanceMonitor.formatBytes(report.usedAfter())
                            + "</white> <dark_gray>(" + String.format(Locale.ROOT, "%.0f%% → %.0f%%",
                            report.percentBefore(), report.percentAfter()) + ")");
                    if (!report.gcPerformed()) {
                        Messages.send(sender, "  <gray>内存未达阈值或处于冷却,未触发 GC(避免无谓停顿)。");
                    } else if (report.gcHadNoEffect()) {
                        Messages.send(sender, "  <gray>GC 已调用但内存变化很小,当前应无多少可回收垃圾。");
                    }
                });
            }
        });

        if (!started) {
            Messages.error(sender, "优化任务启动失败,可能已有一个任务在运行。");
            return;
        }
        Messages.info(sender, "区块卸载会分摊到多个 tick 执行,避免一次性存档造成卡顿。");
    }

    /* ------------------------------------------------------------------ */
    /*  内存释放                                                            */
    /* ------------------------------------------------------------------ */

    /**
     * /cleaner memory [force]
     *
     * <p>不带参数时走「智能」路径:内存高于 {@code optimize.memory-gc-threshold-percent}
     * 且冷却已过才真正调用 GC,否则只做温和的释放(卸载无人世界)。</p>
     *
     * <p>带 {@code force} 时无视阈值与冷却强制回收 —— 给管理员在内存告警时用,
     * 但要清楚这会带来一次 Stop-The-World 停顿。</p>
     */
    private void memory(CommandSender sender, String[] args) {
        if (!sender.hasPermission("cleaner.optimize")) {
            Messages.error(sender, "你没有权限释放内存 (cleaner.optimize)。");
            return;
        }
        MemoryReleaser releaser = plugin.memoryReleaser();
        if (releaser == null) {
            Messages.error(sender, "内存释放器未初始化。");
            return;
        }
        if (releaser.isBusy()) {
            Messages.warn(sender, "上一次内存释放还在测量中,请稍候。");
            return;
        }

        boolean force = args.length > 0
                && (args[0].equalsIgnoreCase("force") || args[0].equals("强制"));

        if (!force && !plugin.configManager().isReleaseMemory()) {
            Messages.error(sender, "内存释放已在 config.yml 里被关闭 (optimize.release-memory: false)。");
            Messages.info(sender, "仍可用 <white>/cleaner memory force</white> 强制执行一次。");
            return;
        }

        long max = MemoryReleaser.maxBytes();
        long used = MemoryReleaser.usedBytes();
        double percent = max <= 0L ? 0.0D : used * 100.0D / max;

        Messages.info(sender, "开始释放内存 <dark_gray>[当前 <white>"
                + PerformanceMonitor.formatBytes(used) + " / " + PerformanceMonitor.formatBytes(max)
                + "</white> <dark_gray>(" + String.format(Locale.ROOT, "%.0f%%", percent) + ")]");
        if (force) {
            Messages.warn(sender, "强制模式:将无视阈值与冷却直接触发 Full GC,可能造成一次短暂停顿。");
        }

        releaser.release(force, report -> {
            Messages.success(sender, "内存释放完成 <dark_gray>" + report.summary());
            Messages.send(sender, "  <gray>释放前 <dark_gray>»</dark_gray> <white>"
                    + PerformanceMonitor.formatBytes(report.usedBefore())
                    + "</white> <dark_gray>(" + String.format(Locale.ROOT, "%.1f%%", report.percentBefore()) + ")");
            Messages.send(sender, "  <gray>释放后 <dark_gray>»</dark_gray> <white>"
                    + PerformanceMonitor.formatBytes(report.usedAfter())
                    + "</white> <dark_gray>(" + String.format(Locale.ROOT, "%.1f%%", report.percentAfter()) + ")");
            if (report.worldsUnloaded() > 0) {
                Messages.send(sender, "  <gray>已卸载无人世界 <dark_gray>»</dark_gray> <white>"
                        + report.worldsUnloaded() + " 个");
            }
            if (!report.gcPerformed()) {
                Messages.info(sender, report.gcSkippedByCooldown()
                        ? "内存未达阈值或处于冷却中,本次只做了温和释放。冷却剩余 <white>"
                        + releaser.cooldownRemainingSeconds() + " 秒</white>。"
                        : "内存尚未达到阈值 ("
                        + String.format(Locale.ROOT, "%.0f%%", plugin.configManager().getGcThresholdPercent())
                        + "%),无需强制回收 —— 此时调用 GC 只会白挨一次停顿。");
            } else if (report.gcHadNoEffect()) {
                Messages.warn(sender, "已调用 GC 但内存几乎没变化,通常说明当前没有可回收的垃圾,"
                        + "或启动参数里有 <white>-XX:+DisableExplicitGC</white> 让显式 GC 变成了空操作。");
            }
            Messages.send(sender, "<dark_gray>提示:真正占内存的是加载中的区块。"
                    + "用 <white>/cleaner optimize</white> 卸载空闲区块,释放效果比 GC 更明显。");
        });
    }

    private void sendOptimizeStatus(CommandSender sender) {
        Messages.send(sender, "<dark_gray>――― <gradient:#7fd1ff:#3b82f6><bold>优化状态</bold></gradient> <dark_gray>―――");
        Messages.send(sender, "  功能开关: " + (plugin.configManager().isOptimizeEnabled() ? "<green>开启" : "<red>关闭"));
        Messages.send(sender, "  自动优化: " + (plugin.isAutoOptimizeRunning() ? "<green>运行中" : "<red>已停止")
                + " <dark_gray>(config: " + (plugin.configManager().isOptimizeScheduleEnabled() ? "<green>开" : "<red>关") + "<dark_gray>)");
        Messages.send(sender, "  间隔: <white>" + plugin.configManager().getOptimizeIntervalSeconds() + " 秒");
        Messages.send(sender, "  触发条件: " + (plugin.configManager().isOptimizeOnlyWhenLagging()
                ? "<white>TPS &lt; " + plugin.configManager().getOptimizeTpsThreshold()
                + " <gray>或 <white>内存 &gt;= " + String.format(Locale.ROOT, "%.0f%%", plugin.configManager().getOptimizeMemoryThreshold())
                : "<white>每次都执行"));
        Messages.send(sender, "  卸载空闲区块: " + (plugin.configManager().isUnloadIdleChunks() ? "<green>开" : "<red>关")
                + " <dark_gray>(保留范围 " + plugin.configManager().getChunkPlayerRange() + " 区块,每 tick "
                + plugin.configManager().getChunksPerTick() + " 个)");
        Messages.send(sender, "  合并掉落物: " + (plugin.configManager().isMergeItems() ? "<green>开" : "<red>关")
                + " <dark_gray>(半径 " + plugin.configManager().getMergeRadius() + " 格)");
        Messages.send(sender, "  清理过期掉落物: " + (plugin.configManager().isClearOldItems()
                ? "<green>开 <dark_gray>(" + (plugin.configManager().getItemMaxAgeTicks() / 20) + " 秒后)"
                : "<red>关"));
        Messages.send(sender, "  清理过期经验球: " + (plugin.configManager().isClearOldOrbs()
                ? "<green>开 <dark_gray>(" + (plugin.configManager().getOrbMaxAgeTicks() / 20) + " 秒后)"
                : "<red>关"));
        Messages.send(sender, "  释放内存: " + (plugin.configManager().isReleaseMemory() ? "<green>开" : "<red>关")
                + " <dark_gray>(内存 &gt;= " + String.format(Locale.ROOT, "%.0f%%",
                plugin.configManager().getGcThresholdPercent()) + " 才触发 GC,冷却 "
                + plugin.configManager().getGcCooldownSeconds() + " 秒)");
        Messages.send(sender, "  卸载无人世界: " + (plugin.configManager().isUnloadEmptyWorlds() ? "<green>开" : "<red>关")
                + " <dark_gray>(默认关闭:会影响依赖该世界的插件)");
        if (plugin.optimizer().isRunning()) {
            Messages.send(sender, "  <yellow>当前正在优化,剩余待卸载区块 <white>" + plugin.optimizer().pendingChunks());
        }
    }

    /** /cleaner perf —— 性能快照。 */
    private void sendPerformance(CommandSender sender) {
        if (!sender.hasPermission("cleaner.optimize")) {
            Messages.error(sender, "你没有权限查看性能数据 (cleaner.optimize)。");
            return;
        }
        PerformanceMonitor.Snapshot snapshot = PerformanceMonitor.capture();
        Messages.send(sender, "<dark_gray>――― <gradient:#7fd1ff:#3b82f6><bold>服务器性能</bold></gradient> <dark_gray>―――");
        Messages.send(sender, "  TPS <dark_gray>(1m/5m/15m) <dark_gray>»</dark_gray> <white>"
                + String.format(Locale.ROOT, "%.2f", snapshot.tps1m()) + " <dark_gray>/ <white>"
                + String.format(Locale.ROOT, "%.2f", snapshot.tps5m()) + " <dark_gray>/ <white>"
                + String.format(Locale.ROOT, "%.2f", snapshot.tps15m())
                + "  " + snapshot.healthText());
        Messages.send(sender, "  平均 tick 耗时 <dark_gray>»</dark_gray> <white>"
                + String.format(Locale.ROOT, "%.2f ms", snapshot.mspt()) + "  " + snapshot.msptHealthText());
        Messages.send(sender, "  内存 <dark_gray>»</dark_gray> <white>"
                + PerformanceMonitor.formatBytes(snapshot.usedBytes()) + " <dark_gray>/ <white>"
                + PerformanceMonitor.formatBytes(snapshot.maxBytes())
                + " <dark_gray>(" + String.format(Locale.ROOT, "%.0f%%", snapshot.memoryPercent()) + ") "
                + snapshot.memoryHealthText());
        Messages.send(sender, "  已加载区块 <dark_gray>»</dark_gray> <white>" + snapshot.loadedChunks()
                + "</white> <dark_gray>| 实体 <dark_gray>»</dark_gray> <white>" + snapshot.entityCount()
                + "</white> <dark_gray>| 在线 <dark_gray>»</dark_gray> <white>" + snapshot.playerCount());
        if (snapshot.tps() < plugin.configManager().getOptimizeTpsThreshold()
                || snapshot.memoryPercent() >= plugin.configManager().getOptimizeMemoryThreshold()) {
            Messages.warn(sender, "当前已达到优化触发条件,可用 <white>/cleaner optimize</white> 立即释放资源。");
        } else {
            Messages.info(sender, "当前状态良好,暂不需要优化。");
        }
    }

    private void sendUndo(CommandSender sender) {
        Messages.warn(sender, "实体删除后无法恢复。");
        Messages.info(sender, "上一次清理共删除 <white>" + lastRemoved + "</white> 个实体,"
                + "如需避免误删,建议先用 <white>/cleaner preview</white> 预览。");
    }

    private void reload(CommandSender sender) {
        if (!sender.hasPermission("cleaner.admin")) {
            Messages.error(sender, "你没有权限重载配置 (cleaner.admin)。");
            return;
        }
        try {
            plugin.configManager().reload();
            if (plugin.isAutoRunning()) {
                plugin.startAuto();
            } else {
                plugin.loadAutoSettings();
            }
            Messages.success(sender, "配置已重载。");
            if (plugin.isScheduleEnabled() && !plugin.isAutoRunning()) {
                Messages.info(sender, "config.yml 中 auto.schedule 为 true,输入 <white>/cleaner timer on</white> 可立即开启。");
            }
        } catch (Exception exception) {
            plugin.logError("重载配置失败", exception);
            Messages.error(sender, "重载失败: " + exception.getMessage());
        }
    }

    private void sendHelp(CommandSender sender) {
        Messages.send(sender, "<dark_gray>――― <gradient:#7fd1ff:#3b82f6><bold>Cleaner 指令帮助</bold></gradient> <dark_gray>―――");
        line(sender, "/cleaner", "默认清理:全部生物与掉落物(全图,不含载具/展示物)");
        line(sender, "/cleaner clean [半径|all]", "同上,可指定半径;all 表示全图");
        line(sender, "/cleaner vehicle", "只清载具:船(含运输船)与矿车");
        line(sender, "/cleaner decor", "只清展示物:物品展示框、发光展示框、画、拴绳结、盔甲架");
        line(sender, "/cleaner mobs <分类...> [半径|all]", "按分类清理,可同时写多个分类");
        line(sender, "/cleaner hostile|neutral|passive|drops|other [半径|all]", "只清理某一种分类");
        line(sender, "/cleaner items <物品id...> [半径|all]", "只清理指定的掉落物,例如 rotten_flesh bone");
        line(sender, "/cleaner preview [分类...]", "预览会清理多少个实体,不执行删除");
        line(sender, "/cleaner radius <半径|all>", "设置默认半径并写入 config.yml");
        line(sender, "/cleaner world <世界名|auto>", "设置默认世界");
        line(sender, "/cleaner timer <参数>", "循环清理:on/off/now/status/interval <秒>/radius <半径|all>/world <世界>/cats <分类...>");
        line(sender, "/cleaner cats", "查看所有分类说明");
        line(sender, "/cleaner perf", "查看 TPS / MSPT / 内存 / 区块 / 实体数量");
        line(sender, "/cleaner optimize [chunks|entities|all|status]", "立即优化性能并释放资源(卸载空闲区块 / 合并掉落物 / 清理过期掉落物与经验球 / 保存世界 / 释放内存)");
        line(sender, "/cleaner optimize on|off", "开关自动优化循环");
        line(sender, "/cleaner memory [force]", "释放内存:卸载无人世界 + 按需提示 JVM 回收;force 无视阈值强制 Full GC");
        line(sender, "/cleaner info", "查看当前配置与各世界实体数量");
        line(sender, "/cleaner reload", "重载 config.yml");
        Messages.send(sender, "  <aqua>分类关键字: <white>" + MobCategory.keysJoined() + "</white>,或 <white>all</white>");
        Messages.send(sender, "  <aqua>Boss(末影龙/循声守卫/凋零/远古守卫者)、玩家、村民、流浪商人、已命名生物、已驯服宠物永不被清理。");
    }

    private void line(CommandSender sender, String usage, String description) {
        Messages.send(sender, "  <white>" + usage + " <dark_gray>- <gray>" + description);
    }

    /* ------------------------------------------------------------------ */
    /*  BossBar                                                             */
    /* ------------------------------------------------------------------ */

    public void showAutoBossBar(EntityCleanerPlugin.AutoSettings settings) {
        if (autoBossBar == null) {
            autoBossBar = BossBar.bossBar(Component.empty(), 1.0F,
                    BossBar.Color.BLUE, BossBar.Overlay.PROGRESS);
        }
        updateAutoBossBar(settings, settings.intervalSeconds());
        if (!bossBarVisible) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                player.showBossBar(autoBossBar);
            }
            bossBarVisible = true;
        }
    }

    public void updateAutoBossBar(EntityCleanerPlugin.AutoSettings settings, long secondsLeft) {
        if (autoBossBar == null) {
            return;
        }
        int interval = Math.max(1, settings.intervalSeconds());
        float progress = Math.max(0.0F, Math.min(1.0F, secondsLeft / (float) interval));
        autoBossBar.progress(progress);
        autoBossBar.name(MINI.deserialize(
                "<gradient:#7fd1ff:#3b82f6>自动清理</gradient> <dark_gray>| <white>"
                        + secondsLeft + "s <dark_gray>| <gray>"
                        + (settings.radius() > 0 ? String.format("%.0f格", settings.radius()) : "全图")));
        if (!bossBarVisible) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                player.showBossBar(autoBossBar);
            }
            bossBarVisible = true;
        }
    }

    public void hideAutoBossBar() {
        if (autoBossBar != null && bossBarVisible) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                player.hideBossBar(autoBossBar);
            }
        }
        bossBarVisible = false;
    }

    /** 新玩家进服时补上 BossBar。 */
    public void attachBossBar(Player player) {
        if (autoBossBar != null && bossBarVisible) {
            player.showBossBar(autoBossBar);
        }
    }

    /* ------------------------------------------------------------------ */
    /*  工具方法                                                            */
    /* ------------------------------------------------------------------ */

    private Player asPlayer(CommandSender sender) {
        return sender instanceof Player player ? player : null;
    }

    private World resolveTargetWorld(CommandSender sender) {
        World world = plugin.resolveWorld(plugin.configManager().getDefaultWorld(), asPlayer(sender));
        if (world == null) {
            Messages.error(sender, "找不到目标世界,请用 <white>/cleaner world <世界名></white> 指定。");
        }
        return world;
    }

    private String describeCategories(Set<MobCategory> categories) {
        if (categories.isEmpty()) {
            return "无";
        }
        return categories.stream().map(MobCategory::getColored).collect(Collectors.joining("<gray>, "));
    }

    private String label(String text) {
        return text;
    }

    /** 解析半径:支持 100 / 100.5 / 100m 等写法;不是数字返回 null。 */
    private Double parseRadius(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String cleaned = raw.trim().toLowerCase(Locale.ROOT);
        if (cleaned.endsWith("m")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1);
        }
        try {
            double value = Double.parseDouble(cleaned);
            return value < 0 ? null : value;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private int parseInt(String raw, int def) {
        if (raw == null || raw.isBlank()) {
            return def;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return def;
        }
    }

    /* ------------------------------------------------------------------ */
    /*  Tab 补全                                                            */
    /* ------------------------------------------------------------------ */

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            return filter(SUBCOMMANDS, args[0]);
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "mobs", "mob", "生物" -> {
                List<String> options = new ArrayList<>(MobCategory.keys());
                options.add("all");
                options.addAll(List.of("10", "50", "100", "200", "all"));
                return filter(options, args[args.length - 1]);
            }
            case "hostile", "neutral", "passive", "drops", "vehicle", "decor", "other",
                 "clean", "clear", "preview" -> {
                return filter(List.of("10", "50", "100", "200", "all"), args[args.length - 1]);
            }
            case "items" -> {
                if (args.length == 2) {
                    return filter(Arrays.stream(Material.values())
                            .filter(Material::isItem)
                            .map(m -> m.name().toLowerCase(Locale.ROOT))
                            .collect(Collectors.toList()), args[1]);
                }
                return filter(List.of("10", "50", "100", "200", "all"), args[args.length - 1]);
            }
            case "timer", "auto", "schedule", "loop", "循环" -> {
                if (args.length == 2) {
                    return filter(List.of("on", "off", "now", "status", "interval", "radius", "world", "cats"), args[1]);
                }
                String action = args[1].toLowerCase(Locale.ROOT);
                return switch (action) {
                    case "interval" -> filter(List.of("30", "60", "120", "300", "600", "1800"), args[args.length - 1]);
                    case "radius" -> filter(List.of("50", "100", "200", "500", "all"), args[args.length - 1]);
                    case "world" -> filter(new ArrayList<>(EntityCleanerPlugin.worldNames()), args[args.length - 1]);
                    case "cats", "categories" -> filter(MobCategory.keys(), args[args.length - 1]);
                    default -> Collections.emptyList();
                };
            }
            case "world", "w", "世界" -> {
                List<String> options = new ArrayList<>(EntityCleanerPlugin.worldNames());
                options.add("auto");
                return filter(options, args[args.length - 1]);
            }
            case "radius", "r", "范围" -> {
                return filter(List.of("50", "100", "200", "500", "1000", "all"), args[args.length - 1]);
            }
            case "optimize", "opt", "优化", "release" -> {
                return filter(List.of("all", "chunks", "entities", "on", "off", "status"), args[args.length - 1]);
            }
            case "memory", "mem", "gc", "内存", "释放" -> {
                return filter(List.of("force"), args[args.length - 1]);
            }
            default -> {
                return Collections.emptyList();
            }
        }
    }

    private List<String> filter(List<String> options, String prefix) {
        String lower = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> result = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String option : options) {
            if (option != null && option.toLowerCase(Locale.ROOT).startsWith(lower) && seen.add(option)) {
                result.add(option);
            }
        }
        return result;
    }

    /** 供外部(如 join 监听器)复用的命令映射,保持顺序。 */
    public static Map<String, String> helpEntries() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("/cleaner", "默认清理");
        map.put("/cleaner mobs", "按分类清理");
        map.put("/cleaner timer", "循环清理");
        return map;
    }
}

package com.minecraftwork.entitycleaner;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.logging.Level;

/**
 * EntityCleaner 主类:负责调度、广播与自动清理循环。
 */
public class EntityCleanerPlugin extends JavaPlugin {

    private ConfigManager configManager;
    private CleanerCommand command;
    private ResourceOptimizer optimizer;
    private MemoryReleaser memoryReleaser;

    /** 当前正在运行的自动循环任务。 */
    private BukkitTask autoTask;
    /** 自动性能优化的循环任务。 */
    private BukkitTask autoOptimizeTask;
    /** 下一次自动清理是在第几 tick(config.yml 关闭时为 -1)。 */
    private volatile long nextRunTick = -1L;
    /** 循环清理的当前配置。 */
    private volatile AutoSettings autoSettings;

    /** 自动清理的独立参数,和指令的一次性参数分开保存。 */
    public record AutoSettings(Set<MobCategory> categories, double radius, String worldName, int intervalSeconds) {
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        this.configManager = new ConfigManager(this);
        this.command = new CleanerCommand(this);
        this.optimizer = new ResourceOptimizer(this);
        this.memoryReleaser = new MemoryReleaser(this);

        PluginCommand cleaner = getCommand("cleaner");
        if (cleaner == null) {
            getLogger().severe("在 plugin.yml 中找不到 /cleaner 指令,插件无法注册!");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        cleaner.setExecutor(command);
        cleaner.setTabCompleter(command);
        getServer().getPluginManager().registerEvents(new CleanerListener(this), this);

        // 记录上一次自动清理的时间戳,用于重启后恢复计时
        loadAutoSettings();
        if (configManager.isScheduleEnabled()) {
            startAuto();
        }
        if (configManager.isOptimizeScheduleEnabled()) {
            startAutoOptimize();
        }

        getLogger().info("EntityCleaner 已启用 (Paper 1.20.1),循环清理: "
                + (configManager.isScheduleEnabled() ? "开启" : "关闭")
                + ",自动优化: " + (configManager.isOptimizeScheduleEnabled() ? "开启" : "关闭"));
    }

    @Override
    public void onDisable() {
        stopAuto();
        stopAutoOptimize();
        if (optimizer != null) {
            optimizer.cancel();
        }
        if (memoryReleaser != null) {
            memoryReleaser.cancel();
        }
        getLogger().info("EntityCleaner 已卸载。");
    }

    public ConfigManager configManager() {
        return configManager;
    }

    public CleanerCommand commandHandler() {
        return command;
    }

    /** 性能优化与资源释放器。 */
    public ResourceOptimizer optimizer() {
        return optimizer;
    }

    /** 内存释放器(卸载无人世界 + 按需提示 JVM 回收)。 */
    public MemoryReleaser memoryReleaser() {
        return memoryReleaser;
    }

    /* ------------------------------------------------------------------ */
    /*  自动循环清理                                                        */
    /* ------------------------------------------------------------------ */

    /** 从 config.yml 读取循环清理参数。 */
    public void loadAutoSettings() {
        Set<MobCategory> categories = parseCategories(configManager.getAutoCategoriesRaw());
        if (categories.isEmpty()) {
            categories = EnumSet.of(MobCategory.HOSTILE, MobCategory.NEUTRAL, MobCategory.DROP);
        }
        this.autoSettings = new AutoSettings(
                categories,
                configManager.getAutoRadius(),
                configManager.getAutoWorld(),
                configManager.getIntervalSeconds());
    }

    /** 解析逗号分隔的分类列表,支持 all / everything。 */
    public static Set<MobCategory> parseCategories(String raw) {
        Set<MobCategory> result = EnumSet.noneOf(MobCategory.class);
        if (raw == null || raw.isBlank()) {
            return result;
        }
        for (String piece : raw.split("[,，;；|\\s]+")) {
            if (piece.isBlank()) {
                continue;
            }
            String normalized = EntityClassifier.normalize(piece);
            if (normalized.equals("all") || normalized.equals("everything") || normalized.equals("全部")) {
                result.addAll(MobCategory.selectable());
                continue;
            }
            MobCategory category = EntityClassifier.parseCategory(piece);
            if (category != null) {
                result.add(category);
            }
        }
        return result;
    }

    /** 开始(或重启)循环清理。 */
    public void startAuto() {
        stopAuto();
        loadAutoSettings();
        AutoSettings settings = autoSettings;
        long intervalTicks = (long) settings.intervalSeconds() * 20L;

        nextRunTick = Bukkit.getCurrentTick() + intervalTicks;
        autoTask = Bukkit.getScheduler().runTaskTimer(this, this::tickAuto, 20L, 20L);

        if (command != null && configManager.isBossBarEnabled()) {
            command.showAutoBossBar(settings);
        }
        getLogger().info("循环清理已启动,间隔 " + settings.intervalSeconds() + " 秒,分类 "
                + settings.categories() + ",范围 " + (settings.radius() > 0
                ? String.format("%.1f 格", settings.radius()) : "全图"));
    }

    /** 停止循环清理。 */
    public void stopAuto() {
        if (autoTask != null) {
            autoTask.cancel();
            autoTask = null;
        }
        nextRunTick = -1L;
        if (command != null) {
            command.hideAutoBossBar();
        }
    }

    public boolean isAutoRunning() {
        return autoTask != null;
    }

    public boolean isScheduleEnabled() {
        return configManager.isScheduleEnabled();
    }

    public AutoSettings autoSettings() {
        return autoSettings;
    }

    /** 距离下一次自动清理还有多少秒;未运行时返回 -1。 */
    public long secondsUntilNextRun() {
        if (autoTask == null || nextRunTick < 0) {
            return -1L;
        }
        long diff = nextRunTick - Bukkit.getCurrentTick();
        return Math.max(0L, diff / 20L);
    }

    /** 把倒计时重置回完整间隔。 */
    public void resetAutoCountdown() {
        if (autoSettings != null) {
            nextRunTick = Bukkit.getCurrentTick() + (long) autoSettings.intervalSeconds() * 20L;
        }
    }

    /* ------------------------------------------------------------------ */
    /*  自动性能优化                                                        */
    /* ------------------------------------------------------------------ */

    /** 开始(或重启)自动性能优化循环。 */
    public void startAutoOptimize() {
        stopAutoOptimize();
        int interval = Math.max(10, configManager.getOptimizeIntervalSeconds());
        autoOptimizeTask = Bukkit.getScheduler().runTaskTimer(this,
                this::runAutoOptimize, interval * 20L, interval * 20L);
        getLogger().info("自动性能优化已启动,间隔 " + interval + " 秒"
                + (configManager.isOptimizeOnlyWhenLagging()
                ? ",仅在 TPS 低于 " + configManager.getOptimizeTpsThreshold() + " 或内存高于 "
                + configManager.getOptimizeMemoryThreshold() + "% 时执行" : ""));
    }

    /** 停止自动性能优化循环。 */
    public void stopAutoOptimize() {
        if (autoOptimizeTask != null) {
            autoOptimizeTask.cancel();
            autoOptimizeTask = null;
        }
    }

    public boolean isAutoOptimizeRunning() {
        return autoOptimizeTask != null;
    }

    /**
     * 按配置判断此刻是否需要优化。
     *
     * <p>{@code optimize.only-when-lagging} 打开时,只有服务器确实有压力
     * (TPS 偏低或内存偏高)才动手 —— 空转的"优化"本身就是浪费。</p>
     */
    public boolean shouldOptimizeNow() {
        if (!configManager.isOptimizeOnlyWhenLagging()) {
            return true;
        }
        double tps = PerformanceMonitor.capture().tps();
        double memory = PerformanceMonitor.memoryPercent();
        return tps < configManager.getOptimizeTpsThreshold()
                || memory >= configManager.getOptimizeMemoryThreshold();
    }

    /** 立即执行一次自动优化(供循环与指令复用)。 */
    public void runAutoOptimize() {
        if (optimizer == null || optimizer.isRunning()) {
            return;
        }
        if (!shouldOptimizeNow()) {
            return;
        }
        ResourceOptimizer.OptimizeRequest request = buildOptimizeRequest();
        if (request == null) {
            return;
        }
        optimizer.start(request, result -> {
            getLogger().info("自动优化完成: " + result.summary());
            if (configManager.isReleaseMemory() && memoryReleaser != null) {
                // 区块刚卸载完,这时候回收最有效;非强制,尊重阈值与冷却
                memoryReleaser.release(false, report -> {
                    broadcast("<aqua>⚙ 自动优化完成 <dark_gray>" + result.summary()
                            + " <gray>| <aqua>" + report.summary());
                    getLogger().info("自动内存释放: " + report.summary());
                });
            } else {
                broadcast("<aqua>⚙ 自动优化完成 <dark_gray>" + result.summary());
            }
        });
    }

    /** 按配置构造一次优化请求;优化功能整体关闭时返回 null。 */
    public ResourceOptimizer.OptimizeRequest buildOptimizeRequest() {
        if (!configManager.isOptimizeEnabled()) {
            return null;
        }
        return new ResourceOptimizer.OptimizeRequest(
                configManager.isUnloadIdleChunks(),
                configManager.getChunkPlayerRange(),
                configManager.isClearOldItems(),
                configManager.getItemMaxAgeTicks(),
                configManager.isMergeItems(),
                configManager.getMergeRadius(),
                configManager.isClearOldOrbs(),
                configManager.getOrbMaxAgeTicks(),
                configManager.isSaveWorlds(),
                configManager.getChunksPerTick(),
                configManager.getMaxChunksPerRun(),
                configManager.getOptimizeMaxEntities());
    }

    /** 每秒执行一次:倒计时、BossBar 与到点清理。 */
    private void tickAuto() {
        AutoSettings settings = autoSettings;
        if (settings == null) {
            return;
        }
        long remaining = nextRunTick - Bukkit.getCurrentTick();
        if (remaining > 0) {
            if (command != null && configManager.isBossBarEnabled()) {
                command.updateAutoBossBar(settings, remaining / 20L);
            }
            return;
        }
        runAutoNow();
    }

    /** 立即执行一次自动清理,并把倒计时重置。 */
    public void runAutoNow() {
        AutoSettings settings = autoSettings;
        if (settings == null) {
            return;
        }
        resetAutoCountdown();

        World world = resolveWorld(settings.worldName(), null);
        if (world == null) {
            getLogger().warning("循环清理找不到世界 '" + settings.worldName() + "',本次跳过。");
            return;
        }
        if (settings.categories().isEmpty()) {
            getLogger().warning("循环清理没有配置任何分类,本次跳过。");
            return;
        }

        Location center = null;
        double radius = settings.radius();
        if (radius > 0) {
            center = world.getSpawnLocation();
        }

        broadcast("<yellow>⏰ 自动清理开始……");
        CleanerEngine.Result result = CleanerEngine.clean(new CleanerEngine.CleanRequest(
                settings.categories(), world, center, radius,
                java.util.Collections.emptySet(),
                configManager.isKeepNamed(), configManager.isKeepTamed(),
                configManager.getMaxPerRun()));

        broadcast("<green>✔ 自动清理完成,共清理 <white>" + result.getTotal() + "</white> 个实体"
                + (result.isTruncated() ? " <red>(已达单次上限)" : ""));
        playFeedback(center == null ? world.getSpawnLocation() : center);
        getLogger().info("自动清理完成: " + result.getTotal() + " 个实体 " + summary(result));
    }

    private String summary(CleanerEngine.Result result) {
        StringBuilder builder = new StringBuilder("[");
        boolean first = true;
        for (MobCategory category : MobCategory.selectable()) {
            int count = result.getCount(category);
            if (count <= 0) {
                continue;
            }
            if (!first) {
                builder.append(", ");
            }
            builder.append(category.getKey()).append('=').append(count);
            first = false;
        }
        return builder.append(']').toString();
    }

    /** 给所有在线玩家(或世界内玩家)播报。 */
    public void broadcast(String text) {
        Component component = Messages.parse(Messages.prefix() + "<gray>" + text);
        for (Player player : Bukkit.getOnlinePlayers()) {
            player.sendMessage(component);
        }
        Bukkit.getConsoleSender().sendMessage(component);
    }

    /** 只发给某个世界的玩家。 */
    public void broadcast(World world, String text) {
        Component component = Messages.parse(Messages.prefix() + "<gray>" + text);
        if (world != null) {
            for (Player player : world.getPlayers()) {
                player.sendMessage(component);
            }
        }
        Bukkit.getConsoleSender().sendMessage(component);
    }

    /** 播放音效与粒子反馈。 */
    public void playFeedback(Location location) {
        if (location == null || location.getWorld() == null) {
            return;
        }
        World world = location.getWorld();
        String soundName = configManager.getSound();
        String particleName = configManager.getParticle();
        try {
            if (soundName != null && !soundName.isBlank()) {
                Sound sound = Sound.valueOf(soundName.toUpperCase(Locale.ROOT).replace('.', '_'));
                world.playSound(location, sound, 1.0F, 1.0F);
            }
        } catch (IllegalArgumentException ignored) {
            // 配置了不存在的音效名,静默忽略
        }
        try {
            if (particleName != null && !particleName.isBlank()) {
                Particle particle = Particle.valueOf(particleName.toUpperCase(Locale.ROOT));
                world.spawnParticle(particle, location, 40, 1.5D, 1.0D, 1.5D, 0.05D);
            }
        } catch (IllegalArgumentException ignored) {
            // 配置了不存在的粒子名,静默忽略
        }
    }

    /**
     * 把世界名解析成 World。
     * 名称为空时返回 {@code fallback} 所在世界(或第一个世界)。
     */
    public World resolveWorld(String name, Player fallback) {
        if (name == null || name.isBlank()) {
            if (fallback != null) {
                return fallback.getWorld();
            }
            return Bukkit.getWorlds().isEmpty() ? null : Bukkit.getWorlds().get(0);
        }
        return Bukkit.getWorld(name);
    }

    /** 统计世界上可被清理的实体快照,供 /cleaner info 使用。 */
    public static Set<String> worldNames() {
        Set<String> names = new LinkedHashSet<>();
        for (World world : Bukkit.getWorlds()) {
            names.add(world.getName());
        }
        return names;
    }

    /** 记录一次异常,避免循环任务静默死掉。 */
    public void logError(String message, Throwable throwable) {
        getLogger().log(Level.WARNING, message, throwable);
    }

    /** 判断实体是否是掉落物(供指令层做白名单统计)。 */
    public static boolean isDrop(Entity entity) {
        return entity instanceof Item || entity.getType() == org.bukkit.entity.EntityType.EXPERIENCE_ORB;
    }
}

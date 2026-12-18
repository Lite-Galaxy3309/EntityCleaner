package com.minecraftwork.entitycleaner;

import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 读写 config.yml,并封装默认值 / 范围限制。
 */
public class ConfigManager {

    public static final String PATH_DEFAULT_RADIUS = "defaults.radius";
    public static final String PATH_DEFAULT_WORLD = "defaults.world";

    public static final String PATH_MAX_RADIUS = "limits.max-radius";
    public static final String PATH_MIN_INTERVAL = "limits.min-interval-seconds";
    public static final String PATH_MAX_PER_RUN = "limits.max-entities-per-run";

    public static final String PATH_INTERVAL = "auto.interval-seconds";
    public static final String PATH_SCHEDULE = "auto.schedule";
    public static final String PATH_CATEGORIES = "auto.categories";
    public static final String PATH_RADIUS = "auto.radius";
    public static final String PATH_WORLD = "auto.world";
    public static final String PATH_WARN = "auto.warn-before-seconds";
    public static final String PATH_BOSS_BAR = "auto.boss-bar";
    public static final String PATH_SOUND = "effects.sound";
    public static final String PATH_PARTICLE = "effects.particle";
    public static final String PATH_KEEP_NAMED = "protect.named-entities";
    public static final String PATH_KEEP_TAMED = "protect.tamed-entities";

    /* ---------- 性能优化与资源释放 ---------- */
    public static final String PATH_OPT_ENABLED = "optimize.enabled";
    public static final String PATH_OPT_SCHEDULE = "optimize.schedule";
    public static final String PATH_OPT_INTERVAL = "optimize.interval-seconds";
    public static final String PATH_OPT_ONLY_LAGGING = "optimize.only-when-lagging";
    public static final String PATH_OPT_TPS_THRESHOLD = "optimize.tps-threshold";
    public static final String PATH_OPT_MEM_THRESHOLD = "optimize.memory-threshold-percent";
    public static final String PATH_OPT_UNLOAD_CHUNKS = "optimize.unload-idle-chunks";
    public static final String PATH_OPT_CHUNK_RANGE = "optimize.chunk-player-range";
    public static final String PATH_OPT_CHUNKS_PER_TICK = "optimize.chunks-per-tick";
    public static final String PATH_OPT_MAX_CHUNKS = "optimize.max-chunks-per-run";
    public static final String PATH_OPT_CLEAR_ITEMS = "optimize.clear-old-items";
    public static final String PATH_OPT_ITEM_AGE = "optimize.item-max-age-seconds";
    public static final String PATH_OPT_MERGE = "optimize.merge-items";
    public static final String PATH_OPT_MERGE_RADIUS = "optimize.merge-radius";
    public static final String PATH_OPT_CLEAR_ORBS = "optimize.clear-old-orbs";
    public static final String PATH_OPT_ORB_AGE = "optimize.orb-max-age-seconds";
    public static final String PATH_OPT_SAVE_WORLDS = "optimize.save-worlds";
    public static final String PATH_OPT_MAX_ENTITIES = "optimize.max-entities-per-run";
    public static final String PATH_OPT_RELEASE_MEMORY = "optimize.release-memory";
    public static final String PATH_OPT_GC_THRESHOLD = "optimize.memory-gc-threshold-percent";
    public static final String PATH_OPT_UNLOAD_EMPTY_WORLDS = "optimize.unload-empty-worlds";
    public static final String PATH_OPT_GC_COOLDOWN = "optimize.gc-cooldown-seconds";

    private final JavaPlugin plugin;

    public ConfigManager(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public FileConfiguration config() {
        return plugin.getConfig();
    }

    public void reload() {
        plugin.reloadConfig();
        plugin.saveDefaultConfig();
    }

    /* ---------- 通用读取 ---------- */

    public String getString(String path, String def) {
        String value = config().getString(path);
        return value == null ? def : value;
    }

    public int getInt(String path, int def) {
        return config().getInt(path, def);
    }

    public double getDouble(String path, double def) {
        return config().getDouble(path, def);
    }

    public boolean getBoolean(String path, boolean def) {
        return config().getBoolean(path, def);
    }

    /* ---------- 默认参数 ---------- */

    /** 默认清理半径,0 或负数表示全图。 */
    public double getDefaultRadius() {
        return getDouble(PATH_DEFAULT_RADIUS, 0.0D);
    }

    /** 默认世界名,null 或空表示「指令执行者所在的世界」。 */
    public String getDefaultWorld() {
        String world = getString(PATH_DEFAULT_WORLD, "");
        return world.isBlank() ? null : world;
    }

    /* ---------- 限制 ---------- */

    public double getMaxRadius() {
        double value = getDouble(PATH_MAX_RADIUS, 5000.0D);
        return value <= 0 ? Double.MAX_VALUE : value;
    }

    public int getMinIntervalSeconds() {
        return Math.max(1, getInt(PATH_MIN_INTERVAL, 5));
    }

    public int getMaxPerRun() {
        return getInt(PATH_MAX_PER_RUN, 0);
    }

    /* ---------- 循环清理 ---------- */

    public boolean isScheduleEnabled() {
        return getBoolean(PATH_SCHEDULE, false);
    }

    public int getIntervalSeconds() {
        return Math.max(getMinIntervalSeconds(), getInt(PATH_INTERVAL, 300));
    }

    public int getWarnBeforeSeconds() {
        return Math.max(0, getInt(PATH_WARN, 5));
    }

    public boolean isBossBarEnabled() {
        return getBoolean(PATH_BOSS_BAR, true);
    }

    public String getAutoCategoriesRaw() {
        return getString(PATH_CATEGORIES, "hostile,neutral,drop");
    }

    public double getAutoRadius() {
        return getDouble(PATH_RADIUS, 0.0D);
    }

    public String getAutoWorld() {
        String world = getString(PATH_WORLD, "");
        return world.isBlank() ? null : world;
    }

    /* ---------- 保护规则 ---------- */

    public boolean isKeepNamed() {
        return getBoolean(PATH_KEEP_NAMED, true);
    }

    public boolean isKeepTamed() {
        return getBoolean(PATH_KEEP_TAMED, true);
    }

    /* ---------- 效果 ---------- */

    public String getSound() {
        return getString(PATH_SOUND, "entity.enderman.teleport");
    }

    public String getParticle() {
        return getString(PATH_PARTICLE, "cloud");
    }

    /* ---------- 性能优化与资源释放 ---------- */

    /** 优化总开关。关闭后 /cleaner optimize 与自动优化都不生效。 */
    public boolean isOptimizeEnabled() {
        return getBoolean(PATH_OPT_ENABLED, true);
    }

    /** 服务器启动时是否自动开始周期优化。 */
    public boolean isOptimizeScheduleEnabled() {
        return isOptimizeEnabled() && getBoolean(PATH_OPT_SCHEDULE, false);
    }

    public int getOptimizeIntervalSeconds() {
        return Math.max(10, getInt(PATH_OPT_INTERVAL, 600));
    }

    /** 是否只在服务器有压力时才优化。 */
    public boolean isOptimizeOnlyWhenLagging() {
        return getBoolean(PATH_OPT_ONLY_LAGGING, true);
    }

    /** TPS 低于该值即视为需要优化。 */
    public double getOptimizeTpsThreshold() {
        return getDouble(PATH_OPT_TPS_THRESHOLD, 18.0D);
    }

    /** 内存占用高于该百分比即视为需要优化。 */
    public double getOptimizeMemoryThreshold() {
        return getDouble(PATH_OPT_MEM_THRESHOLD, 85.0D);
    }

    public boolean isUnloadIdleChunks() {
        return getBoolean(PATH_OPT_UNLOAD_CHUNKS, true);
    }

    /** 区块周围多少格(按区块计)内有玩家就保留。 */
    public int getChunkPlayerRange() {
        return Math.max(0, getInt(PATH_OPT_CHUNK_RANGE, 4));
    }

    public int getChunksPerTick() {
        return Math.max(1, getInt(PATH_OPT_CHUNKS_PER_TICK, 3));
    }

    public int getMaxChunksPerRun() {
        return Math.max(0, getInt(PATH_OPT_MAX_CHUNKS, 400));
    }

    public boolean isClearOldItems() {
        return getBoolean(PATH_OPT_CLEAR_ITEMS, true);
    }

    /** 掉落物存活多少 tick 后清理(配置里写秒,这里换算成 tick)。 */
    public int getItemMaxAgeTicks() {
        int seconds = Math.max(0, getInt(PATH_OPT_ITEM_AGE, 120));
        return seconds * 20;
    }

    public boolean isMergeItems() {
        return getBoolean(PATH_OPT_MERGE, true);
    }

    public double getMergeRadius() {
        return Math.max(0.5D, getDouble(PATH_OPT_MERGE_RADIUS, 4.0D));
    }

    public boolean isClearOldOrbs() {
        return getBoolean(PATH_OPT_CLEAR_ORBS, true);
    }

    /** 经验球存活多少 tick 后清理(配置里写秒)。 */
    public int getOrbMaxAgeTicks() {
        int seconds = Math.max(0, getInt(PATH_OPT_ORB_AGE, 180));
        return seconds * 20;
    }

    public boolean isSaveWorlds() {
        return getBoolean(PATH_OPT_SAVE_WORLDS, true);
    }

    /** 单次优化最多处理多少个实体。0 = 不限制。 */
    public int getOptimizeMaxEntities() {
        return Math.max(0, getInt(PATH_OPT_MAX_ENTITIES, 0));
    }

    /* ---------- 内存释放 ---------- */

    /**
     * 优化结束后是否尝试释放内存。
     *
     * <p>做两件事:卸载没有玩家的世界、在内存偏高时提示 JVM 回收。
     * 卸载区块本身已经释放了绝大部分区块缓存,这里处理的是剩下的部分。</p>
     */
    public boolean isReleaseMemory() {
        return getBoolean(PATH_OPT_RELEASE_MEMORY, true);
    }

    /**
     * 内存占用超过该百分比时才调用 {@link System#gc()}。
     *
     * <p>为什么要有阈值:显式 GC 是 Stop-The-World 的,内存不高时调用纯属白挨一次卡顿。
     * 低于阈值时只做卸载区块这类温和的释放。</p>
     */
    public double getGcThresholdPercent() {
        return Math.max(0.0D, Math.min(100.0D, getDouble(PATH_OPT_GC_THRESHOLD, 70.0D)));
    }

    /**
     * 是否卸载「没有任何玩家」的世界。
     *
     * <p>默认关闭:卸载世界会让 Bukkit 把它从世界列表里移除,
     * 其他插件若缓存了该世界的引用可能出错。只有确定某个世界(例如资源世界)
     * 平时没人去、且没有插件依赖它时才建议开启。</p>
     */
    public boolean isUnloadEmptyWorlds() {
        return getBoolean(PATH_OPT_UNLOAD_EMPTY_WORLDS, false);
    }

    /** 两次显式 GC 之间至少间隔多少秒,避免被反复刷。 */
    public int getGcCooldownSeconds() {
        return Math.max(0, getInt(PATH_OPT_GC_COOLDOWN, 60));
    }
}

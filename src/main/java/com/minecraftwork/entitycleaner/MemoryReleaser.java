package com.minecraftwork.entitycleaner;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 内存释放。
 *
 * <p>Bukkit 没有任何「把内存还回去」的 API,能做的只有两件真实有效的事:</p>
 * <ol>
 *   <li><b>卸载没有玩家的世界</b> —— 一个加载着的世界会常驻大量区块、实体与
 *       生成数据,没人去却一直占着堆。这是真正的大头,但也是最有副作用的操作,
 *       所以默认关闭,并且永远保留至少一个世界。</li>
 *   <li><b>提示 JVM 回收</b> —— {@link System#gc()}。它只是给 JVM 的<b>建议</b>,
 *       JVM 可以不理会;而且显式 GC 是 Stop-The-World 的,调用本身会带来一次停顿。
 *       因此这里加了内存阈值与冷却时间两道闸,内存不高时根本不调用。</li>
 * </ol>
 *
 * <p><b>为什么不直接一直调用 {@code System.gc()}?</b>频繁的 Full GC 会让服务器
 * 比不释放还卡,这是「内存优化插件」最常见的反效果来源。真正的内存释放主力是
 * {@link ResourceOptimizer} 的区块卸载 —— 区块卸载掉之后,那些区块对象本来就
 * 变成垃圾了,一次 GC 只是把已经该回收的东西收掉而已。</p>
 *
 * <p><b>测量说明:</b>GC 完成后对象才真正被回收,而部分 JVM 的显式 GC 是异步的,
 * 所以这里在调用后延迟一小段时间再读第二次内存。读数受同期服务器活动影响,
 * 只是参考值,不是精确的「释放了多少」。</p>
 */
public final class MemoryReleaser {

    /** GC 之后等多少 tick 再测量,给 JVM 留出完成回收的时间。 */
    private static final long MEASURE_DELAY_TICKS = 20L;

    /** 内存下降不足这个比例时,提示可能是 JVM 禁用了显式 GC。 */
    private static final double NEGLIGIBLE_DROP_PERCENT = 0.5D;

    /**
     * 一次内存释放的结果。
     *
     * @param usedBefore            释放前已用堆内存
     * @param usedAfter             释放后已用堆内存(延迟测量)
     * @param maxBytes              最大堆内存
     * @param worldsUnloaded        本次卸载的世界数量
     * @param gcPerformed           是否真的调用了 System.gc()
     * @param gcSkippedByThreshold  因为内存没到阈值而跳过 GC
     * @param gcSkippedByCooldown   因为冷却未到而跳过 GC
     */
    public record MemoryReport(long usedBefore,
                               long usedAfter,
                               long maxBytes,
                               int worldsUnloaded,
                               boolean gcPerformed,
                               boolean gcSkippedByThreshold,
                               boolean gcSkippedByCooldown) {

        /** 释放的字节数(负数归零)。 */
        public long freedBytes() {
            return Math.max(0L, usedBefore - usedAfter);
        }

        public double percentBefore() {
            return maxBytes <= 0L ? 0.0D : usedBefore * 100.0D / maxBytes;
        }

        public double percentAfter() {
            return maxBytes <= 0L ? 0.0D : usedAfter * 100.0D / maxBytes;
        }

        /**
         * 调用了 GC 但内存几乎没降 —— 通常说明启动参数里有
         * {@code -XX:+DisableExplicitGC},或者当前本来就没有可回收的垃圾。
         */
        public boolean gcHadNoEffect() {
            return gcPerformed && freedBytes() < 1024L * 1024L
                    && percentBefore() - percentAfter() < NEGLIGIBLE_DROP_PERCENT;
        }

        /** 一行摘要,给聊天栏与物品 Lore 用。 */
        public String summary() {
            StringBuilder text = new StringBuilder();
            text.append("释放 ").append(PerformanceMonitor.formatBytes(freedBytes()));
            if (worldsUnloaded > 0) {
                text.append(",卸载世界 ").append(worldsUnloaded).append(" 个");
            }
            if (!gcPerformed) {
                text.append(gcSkippedByCooldown ? ",GC 冷却中" : ",内存未达阈值");
            }
            return text.toString();
        }
    }

    private final EntityCleanerPlugin plugin;

    /** 上次显式 GC 的时间戳(毫秒),用于冷却。 */
    private volatile long lastGcAt;

    /** 正在跑的延迟测量任务,避免重复排程。 */
    private BukkitTask pendingMeasure;

    public MemoryReleaser(EntityCleanerPlugin plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------ 状态

    /** 距离下次允许 GC 还有多少秒(0 表示已就绪)。 */
    public long cooldownRemainingSeconds() {
        int cooldown = plugin.configManager().getGcCooldownSeconds();
        if (cooldown <= 0) {
            return 0L;
        }
        long elapsed = (System.currentTimeMillis() - lastGcAt) / 1000L;
        return Math.max(0L, cooldown - elapsed);
    }

    public boolean isGcOnCooldown() {
        return cooldownRemainingSeconds() > 0L;
    }

    public boolean isBusy() {
        return pendingMeasure != null;
    }

    /** 当前已用堆内存。 */
    public static long usedBytes() {
        Runtime runtime = Runtime.getRuntime();
        return runtime.totalMemory() - runtime.freeMemory();
    }

    /** 最大可用堆内存。 */
    public static long maxBytes() {
        return Runtime.getRuntime().maxMemory();
    }

    // ------------------------------------------------------------------ 执行

    /**
     * 执行一次内存释放。
     *
     * @param forceGc  true 表示无条件 GC(无视阈值与冷却,供管理员手动触发);
     *                 false 表示只有内存高于阈值且冷却已过才 GC
     * @param callback 延迟测量完成后回调,保证一定会被调用一次
     */
    public void release(boolean forceGc, Consumer<MemoryReport> callback) {
        long before = usedBytes();
        long max = maxBytes();

        int worldsUnloaded = unloadEmptyWorlds();

        boolean skippedByCooldown = false;
        boolean skippedByThreshold = false;
        boolean gc;

        if (forceGc) {
            gc = true;
        } else if (isGcOnCooldown()) {
            gc = false;
            skippedByCooldown = true;
        } else if (percent(before, max) < plugin.configManager().getGcThresholdPercent()) {
            gc = false;
            skippedByThreshold = true;
        } else {
            gc = true;
        }

        if (gc) {
            lastGcAt = System.currentTimeMillis();
            try {
                System.gc();
            } catch (Throwable throwable) {
                plugin.logError("调用 System.gc() 失败", throwable);
            }
        }

        MemoryReport report = new MemoryReport(before, usedBytes(), max, worldsUnloaded,
                gc, skippedByThreshold, skippedByCooldown);

        if (!gc) {
            // 没调用 GC 就不用等,直接回报
            deliver(callback, report);
            return;
        }

        // 延迟再测一次,给 JVM 时间完成回收
        if (pendingMeasure != null) {
            pendingMeasure.cancel();
        }
        final boolean fSkippedThreshold = skippedByThreshold;
        final boolean fSkippedCooldown = skippedByCooldown;
        pendingMeasure = Bukkit.getScheduler().runTaskLater(plugin, () -> {
            pendingMeasure = null;
            MemoryReport measured = new MemoryReport(before, usedBytes(), max, worldsUnloaded,
                    true, fSkippedThreshold, fSkippedCooldown);
            deliver(callback, measured);
        }, MEASURE_DELAY_TICKS);
    }

    private void deliver(Consumer<MemoryReport> callback, MemoryReport report) {
        if (callback == null) {
            return;
        }
        try {
            callback.accept(report);
        } catch (Throwable throwable) {
            plugin.logError("内存释放回调出错", throwable);
        }
    }

    private static double percent(long used, long max) {
        return max <= 0L ? 0.0D : used * 100.0D / max;
    }

    /**
     * 卸载没有任何玩家的世界。
     *
     * <p>安全约束:</p>
     * <ul>
     *   <li>配置 {@code optimize.unload-empty-worlds} 关闭时直接返回(默认关闭)</li>
     *   <li>永远保留至少一个世界 —— 全部卸掉服务器就废了</li>
     *   <li>保留 {@code Bukkit.getWorlds()} 里的第一个世界(主世界)</li>
     *   <li>有玩家的世界绝不卸载</li>
     * </ul>
     */
    private int unloadEmptyWorlds() {
        if (!plugin.configManager().isUnloadEmptyWorlds()) {
            return 0;
        }
        List<World> worlds = new ArrayList<>(Bukkit.getWorlds());
        if (worlds.size() <= 1) {
            return 0;
        }
        World primary = worlds.get(0);

        int unloaded = 0;
        for (World world : worlds) {
            // 至少留一个,且不动主世界
            if (world.equals(primary) || Bukkit.getWorlds().size() <= 1) {
                continue;
            }
            if (!world.getPlayers().isEmpty()) {
                continue;
            }
            try {
                if (Bukkit.unloadWorld(world, true)) {
                    unloaded++;
                    plugin.getLogger().info("内存释放:已卸载无人世界 " + world.getName());
                }
            } catch (Throwable throwable) {
                plugin.logError("卸载世界 " + world.getName() + " 失败", throwable);
            }
        }
        return unloaded;
    }

    /** 插件卸载时取消未完成的测量任务。 */
    public void cancel() {
        if (pendingMeasure != null) {
            pendingMeasure.cancel();
            pendingMeasure = null;
        }
    }
}

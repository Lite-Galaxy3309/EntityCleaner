package com.minecraftwork.entitycleaner;

import org.bukkit.Bukkit;
import org.bukkit.World;

import java.util.Locale;

/**
 * 服务器性能快照:TPS / MSPT / 内存 / 区块 / 实体数。
 *
 * <p>全部数据都来自 Bukkit 公开 API,不做任何后台采样线程,
 * 因此随时读取都是安全的,开销也只有一个遍历世界的循环。</p>
 */
public final class PerformanceMonitor {

    private PerformanceMonitor() {
    }

    /**
     * 一次性能采样结果(不可变)。
     *
     * @param tps1m        最近 1 分钟 TPS
     * @param tps5m        最近 5 分钟 TPS
     * @param tps15m       最近 15 分钟 TPS
     * @param mspt         平均每 tick 耗时(毫秒)
     * @param usedBytes    已用堆内存
     * @param maxBytes     最大可用堆内存
     * @param loadedChunks 已加载区块总数
     * @param entityCount  实体总数
     * @param playerCount  在线玩家数
     */
    public record Snapshot(double tps1m,
                           double tps5m,
                           double tps15m,
                           double mspt,
                           long usedBytes,
                           long maxBytes,
                           int loadedChunks,
                           int entityCount,
                           int playerCount) {

        /** 内存占用百分比(0-100)。 */
        public double memoryPercent() {
            return maxBytes <= 0L ? 0.0D : (usedBytes * 100.0D / maxBytes);
        }

        /** 用 1 分钟 TPS 代表当前流畅度。 */
        public double tps() {
            return tps1m;
        }

        /** 性能健康度文字(带颜色代码,供物品 Lore / 聊天使用)。 */
        public String healthText() {
            double value = tps1m;
            if (value >= 19.0D) {
                return "&a流畅";
            }
            if (value >= 15.0D) {
                return "&e略有压力";
            }
            if (value >= 10.0D) {
                return "&6卡顿";
            }
            return "&c严重卡顿";
        }

        /** MSPT 健康度文字。 */
        public String msptHealthText() {
            if (mspt <= 25.0D) {
                return "&a良好";
            }
            if (mspt <= 40.0D) {
                return "&e偏高";
            }
            if (mspt <= 50.0D) {
                return "&6接近上限";
            }
            return "&c超过 50ms,已经掉刻";
        }

        /** 内存健康度文字。 */
        public String memoryHealthText() {
            double percent = memoryPercent();
            if (percent < 70.0D) {
                return "&a充足";
            }
            if (percent < 85.0D) {
                return "&e偏高";
            }
            if (percent < 95.0D) {
                return "&6紧张";
            }
            return "&c危险,建议立即优化";
        }
    }

    /** 采集一次性能快照。 */
    public static Snapshot capture() {
        double[] tps = Bukkit.getTPS();
        double tps1 = tps.length > 0 ? tps[0] : 20.0D;
        double tps5 = tps.length > 1 ? tps[1] : tps1;
        double tps15 = tps.length > 2 ? tps[2] : tps1;

        double mspt;
        try {
            mspt = Bukkit.getAverageTickTime();
        } catch (Throwable ignored) {
            // 极老的实现没有这个方法,用 TPS 反推一个近似值
            mspt = tps1 <= 0.0D ? 50.0D : Math.min(50.0D, 1000.0D / tps1);
        }

        Runtime runtime = Runtime.getRuntime();
        long used = runtime.totalMemory() - runtime.freeMemory();
        long max = runtime.maxMemory();

        int chunks = 0;
        int entities = 0;
        for (World world : Bukkit.getWorlds()) {
            try {
                chunks += world.getLoadedChunks().length;
                entities += world.getEntityCount();
            } catch (Throwable ignored) {
                // 单个世界读取失败不影响整体报告
            }
        }

        return new Snapshot(tps1, tps5, tps15, mspt, used, max,
                chunks, entities, Bukkit.getOnlinePlayers().size());
    }

    /** 把字节数格式化成人类可读的写法。 */
    public static String formatBytes(long bytes) {
        if (bytes < 1024L) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0D;
        if (kb < 1024.0D) {
            return String.format(Locale.ROOT, "%.0f KB", kb);
        }
        double mb = kb / 1024.0D;
        if (mb < 1024.0D) {
            return String.format(Locale.ROOT, "%.1f MB", mb);
        }
        return String.format(Locale.ROOT, "%.2f GB", mb / 1024.0D);
    }

    /** 当前内存占用百分比,用于自动触发优化。 */
    public static double memoryPercent() {
        Runtime runtime = Runtime.getRuntime();
        long max = runtime.maxMemory();
        if (max <= 0L) {
            return 0.0D;
        }
        long used = runtime.totalMemory() - runtime.freeMemory();
        return used * 100.0D / max;
    }
}

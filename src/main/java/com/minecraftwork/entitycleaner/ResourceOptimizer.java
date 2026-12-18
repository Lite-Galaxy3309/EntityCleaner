package com.minecraftwork.entitycleaner;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 性能优化与资源释放。
 *
 * <p>做四件事,按「先轻后重」的顺序:</p>
 * <ol>
 *   <li><b>合并掉落物</b> —— 把附近同类且能叠在一起的掉落物合成一堆,直接减少实体数量。</li>
 *   <li><b>清理过期掉落物 / 经验球</b> —— 按存活时间清理,不用等原版 5 分钟自然消失。</li>
 *   <li><b>卸载空闲区块</b> —— 周围没有玩家、且不是强制加载的区块,存档后卸载,释放内存。</li>
 *   <li><b>保存世界</b> —— 把脏区块写盘,释放区块缓存。</li>
 * </ol>
 *
 * <p><b>为什么要分 tick 做?</b>区块卸载会触发同步存档,一次性卸几百个区块
 * 本身就是一次卡顿 —— 那就和「优化性能」的目的背道而驰了。所以区块卸载
 * 走每 tick 限量消费的队列({@code chunks-per-tick}),把开销摊平到多个 tick。</p>
 *
 * <p><b>安全边界:</b>卸载区块不会删除任何实体(它们会被存盘),
 * 也不会碰有玩家在附近的区块、强制加载区块、以及出生点常驻区块。</p>
 */
public final class ResourceOptimizer {

    /** 一个待卸载的区块坐标。 */
    public record ChunkRef(World world, int x, int z) {
    }

    /**
     * 一次优化任务的参数。
     *
     * @param unloadIdleChunks  是否卸载空闲区块
     * @param chunkPlayerRange  区块周围多少格内有玩家就保留(单位:区块)
     * @param clearOldItems     是否清理过期掉落物
     * @param itemMaxAgeTicks   掉落物存活多少 tick 后清理
     * @param mergeItems        是否合并附近同类掉落物
     * @param mergeRadius       合并判定半径(格)
     * @param clearOldOrbs      是否清理过期经验球
     * @param orbMaxAgeTicks    经验球存活多少 tick 后清理
     * @param saveWorlds        结束后是否保存世界
     * @param chunksPerTick     每 tick 最多卸载几个区块
     * @param maxChunksPerRun   单次最多处理多少个区块(0 = 不限制)
     * @param maxEntitiesPerRun 单次最多清理多少个实体(0 = 不限制)
     */
    public record OptimizeRequest(boolean unloadIdleChunks,
                                  int chunkPlayerRange,
                                  boolean clearOldItems,
                                  int itemMaxAgeTicks,
                                  boolean mergeItems,
                                  double mergeRadius,
                                  boolean clearOldOrbs,
                                  int orbMaxAgeTicks,
                                  boolean saveWorlds,
                                  int chunksPerTick,
                                  int maxChunksPerRun,
                                  int maxEntitiesPerRun) {
    }

    /** 优化结果统计。 */
    public static final class OptimizeResult {
        private int chunksAttempted;
        private int chunksUnloaded;
        private int itemsCleared;
        private int stacksMerged;
        private int orbsCleared;
        private int worldsSaved;
        private boolean truncated;

        public void chunkAttempted() {
            chunksAttempted++;
        }

        public void chunkUnloaded() {
            chunksUnloaded++;
        }

        public void itemCleared() {
            itemsCleared++;
        }

        public void stackMerged() {
            stacksMerged++;
        }

        public void orbCleared() {
            orbsCleared++;
        }

        public void worldSaved() {
            worldsSaved++;
        }

        public int getChunksAttempted() {
            return chunksAttempted;
        }

        public int getChunksUnloaded() {
            return chunksUnloaded;
        }

        public int getItemsCleared() {
            return itemsCleared;
        }

        public int getStacksMerged() {
            return stacksMerged;
        }

        public int getOrbsCleared() {
            return orbsCleared;
        }

        public int getWorldsSaved() {
            return worldsSaved;
        }

        public boolean isTruncated() {
            return truncated;
        }

        public void setTruncated(boolean truncated) {
            this.truncated = truncated;
        }

        /** 一共处理掉的实体数量(清理 + 合并)。 */
        public int getEntitiesHandled() {
            return itemsCleared + stacksMerged + orbsCleared;
        }

        /** 控制台日志用的单行摘要。 */
        public String summary() {
            return "[区块 " + chunksUnloaded + "/" + chunksAttempted
                    + ", 掉落物 " + itemsCleared
                    + ", 合并 " + stacksMerged
                    + ", 经验球 " + orbsCleared
                    + ", 保存世界 " + worldsSaved + "]";
        }
    }

    private final EntityCleanerPlugin plugin;

    /** 待卸载区块队列(只在主线程访问)。 */
    private final Deque<ChunkRef> pending = new ArrayDeque<>();

    private OptimizeRequest request;
    private OptimizeResult result;
    private BukkitTask task;
    private Consumer<OptimizeResult> callback;
    private boolean busy;

    public ResourceOptimizer(EntityCleanerPlugin plugin) {
        this.plugin = plugin;
    }

    /** 是否正在执行优化。 */
    public boolean isRunning() {
        return busy;
    }

    /** 上一次的优化结果(可能为 null)。 */
    public OptimizeResult lastResult() {
        return result;
    }

    /** 队列里还剩多少个待卸载区块。 */
    public int pendingChunks() {
        return pending.size();
    }

    /**
     * 开始一次优化。
     *
     * @param optimizeRequest 参数
     * @param onFinished      完成回调(在主线程触发)
     * @return 是否成功启动;已有任务在跑时返回 false
     */
    public boolean start(OptimizeRequest optimizeRequest, Consumer<OptimizeResult> onFinished) {
        if (busy) {
            return false;
        }
        this.request = optimizeRequest;
        this.result = new OptimizeResult();
        this.callback = onFinished;
        this.busy = true;
        this.pending.clear();

        // 第一阶段:实体层面的优化(有上限,直接同步跑完)
        try {
            entityPhase();
        } catch (Throwable throwable) {
            plugin.logError("优化实体时发生异常", throwable);
        }

        // 第二阶段:收集可卸载的区块
        if (optimizeRequest.unloadIdleChunks()) {
            try {
                collectChunks();
            } catch (Throwable throwable) {
                plugin.logError("扫描空闲区块时发生异常", throwable);
            }
        }

        if (pending.isEmpty()) {
            finish();
        } else {
            // 第三阶段:分 tick 卸载,避免集中存档造成卡顿
            task = Bukkit.getScheduler().runTaskTimer(plugin, this::tickChunks, 1L, 1L);
        }
        return true;
    }

    /** 取消正在进行的优化(已完成的部分不会回滚)。 */
    public void cancel() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        pending.clear();
        busy = false;
        callback = null;
    }

    /* ------------------------------------------------------------------ */
    /*  第一阶段:实体优化                                                    */
    /* ------------------------------------------------------------------ */

    private void entityPhase() {
        int max = request.maxEntitiesPerRun();
        int removed = 0;

        for (World world : Bukkit.getWorlds()) {
            // 先把掉落物收集出来,合并和按时间清理都基于这份快照
            List<Item> items = new ArrayList<>();
            for (Entity entity : world.getEntities()) {
                if (entity instanceof Item item) {
                    items.add(item);
                }
            }

            // 1) 合并同类掉落物:不减少物品总量,只减少实体数量
            if (request.mergeItems() && items.size() > 1) {
                mergeItems(items);
            }

            // 2) 清理过期掉落物
            if (request.clearOldItems() && request.itemMaxAgeTicks() > 0) {
                for (Item item : items) {
                    if (max > 0 && removed >= max) {
                        result.setTruncated(true);
                        break;
                    }
                    if (item.isDead() || !item.isValid()) {
                        continue;
                    }
                    if (item.getTicksLived() < request.itemMaxAgeTicks()) {
                        continue;
                    }
                    item.remove();
                    result.itemCleared();
                    removed++;
                }
            }

            // 3) 清理过期经验球
            if (request.clearOldOrbs() && request.orbMaxAgeTicks() > 0) {
                for (Entity entity : world.getEntities()) {
                    if (max > 0 && removed >= max) {
                        result.setTruncated(true);
                        break;
                    }
                    if (!(entity instanceof ExperienceOrb orb)) {
                        continue;
                    }
                    if (orb.isDead() || !orb.isValid()) {
                        continue;
                    }
                    if (orb.getTicksLived() < request.orbMaxAgeTicks()) {
                        continue;
                    }
                    orb.remove();
                    result.orbCleared();
                    removed++;
                }
            }

            if (max > 0 && removed >= max) {
                break;
            }
        }
    }

    /**
     * 合并同一区块内的同类掉落物。
     *
     * <p>按「区块 + 材料」分桶,桶内两两比较,因此复杂度取决于单个区块内的
     * 掉落物数量,而不是全图掉落物数量 —— 服务器上被刷出来的掉落物通常是
     * 集中在少数几个区块里的,这样分桶最划算。</p>
     */
    private void mergeItems(List<Item> items) {
        double radius = request.mergeRadius();
        if (radius <= 0.0D) {
            return;
        }
        double radiusSquared = radius * radius;

        Map<String, List<Item>> buckets = new HashMap<>();
        for (Item item : items) {
            if (item.isDead() || !item.isValid()) {
                continue;
            }
            ItemStack stack = item.getItemStack();
            if (stack.getAmount() >= stack.getMaxStackSize()) {
                continue;
            }
            Location location = item.getLocation();
            String key = (location.getBlockX() >> 4) + ":" + (location.getBlockZ() >> 4)
                    + ":" + stack.getType().name();
            buckets.computeIfAbsent(key, ignored -> new ArrayList<>()).add(item);
        }

        for (List<Item> bucket : buckets.values()) {
            if (bucket.size() < 2) {
                continue;
            }
            List<Item> remaining = new ArrayList<>(bucket);
            while (remaining.size() >= 2) {
                Item anchor = remaining.remove(0);
                if (anchor.isDead() || !anchor.isValid()) {
                    continue;
                }
                ItemStack accumulated = anchor.getItemStack();
                int space = accumulated.getMaxStackSize() - accumulated.getAmount();
                if (space <= 0) {
                    continue;
                }

                Iterator<Item> iterator = remaining.iterator();
                while (iterator.hasNext() && space > 0) {
                    Item other = iterator.next();
                    if (other.isDead() || !other.isValid()) {
                        iterator.remove();
                        continue;
                    }
                    ItemStack otherStack = other.getItemStack();
                    if (!accumulated.isSimilar(otherStack)) {
                        continue;
                    }
                    if (other.getLocation().distanceSquared(anchor.getLocation()) > radiusSquared) {
                        continue;
                    }
                    int move = Math.min(space, otherStack.getAmount());
                    if (move <= 0) {
                        continue;
                    }
                    accumulated.setAmount(accumulated.getAmount() + move);
                    space -= move;

                    int left = otherStack.getAmount() - move;
                    if (left <= 0) {
                        other.remove();
                        result.stackMerged();
                        iterator.remove();
                    } else {
                        otherStack.setAmount(left);
                        other.setItemStack(otherStack);
                    }
                }
                anchor.setItemStack(accumulated);
            }
        }
    }

    /* ------------------------------------------------------------------ */
    /*  第二阶段:收集空闲区块                                                */
    /* ------------------------------------------------------------------ */

    private void collectChunks() {
        int range = Math.max(0, request.chunkPlayerRange());
        int max = request.maxChunksPerRun();

        for (World world : Bukkit.getWorlds()) {
            // 反向标记:先把每个玩家周围的区块算成"忙",再拿区块去查表,
            // 比"每个区块都去遍历一遍玩家"快得多(玩家通常只有几十个)。
            Set<Long> busy = new HashSet<>();
            for (Player player : world.getPlayers()) {
                int playerChunkX = player.getLocation().getBlockX() >> 4;
                int playerChunkZ = player.getLocation().getBlockZ() >> 4;
                for (int dx = -range; dx <= range; dx++) {
                    for (int dz = -range; dz <= range; dz++) {
                        busy.add(key(playerChunkX + dx, playerChunkZ + dz));
                    }
                }
            }

            // 出生点常驻区块永远会被重新加载,卸载它们纯属白费力气
            boolean keepSpawn = world.getKeepSpawnInMemory();
            int spawnChunkX = 0;
            int spawnChunkZ = 0;
            if (keepSpawn) {
                Location spawn = world.getSpawnLocation();
                spawnChunkX = spawn.getBlockX() >> 4;
                spawnChunkZ = spawn.getBlockZ() >> 4;
            }

            Chunk[] loaded;
            try {
                loaded = world.getLoadedChunks();
            } catch (Throwable throwable) {
                continue;
            }

            for (Chunk chunk : loaded) {
                if (max > 0 && pending.size() >= max) {
                    result.setTruncated(true);
                    return;
                }
                if (chunk == null || !chunk.isLoaded()) {
                    continue;
                }
                if (chunk.isForceLoaded()) {
                    continue;
                }
                int chunkX = chunk.getX();
                int chunkZ = chunk.getZ();
                if (busy.contains(key(chunkX, chunkZ))) {
                    continue;
                }
                if (keepSpawn && Math.abs(chunkX - spawnChunkX) <= 8 && Math.abs(chunkZ - spawnChunkZ) <= 8) {
                    continue;
                }
                pending.add(new ChunkRef(world, chunkX, chunkZ));
            }
        }
    }

    private static long key(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) ^ (chunkZ & 0xFFFFFFFFL);
    }

    /* ------------------------------------------------------------------ */
    /*  第三阶段:分 tick 卸载                                               */
    /* ------------------------------------------------------------------ */

    private void tickChunks() {
        int budget = Math.max(1, request.chunksPerTick());
        int max = request.maxChunksPerRun();

        while (budget > 0 && !pending.isEmpty()) {
            if (max > 0 && result.getChunksAttempted() >= max) {
                result.setTruncated(true);
                pending.clear();
                break;
            }
            ChunkRef ref = pending.poll();
            budget--;
            result.chunkAttempted();
            if (unload(ref)) {
                result.chunkUnloaded();
            }
        }

        if (pending.isEmpty()) {
            finish();
        }
    }

    private boolean unload(ChunkRef ref) {
        World world = ref.world();
        if (world == null) {
            return false;
        }
        try {
            if (!world.isChunkLoaded(ref.x(), ref.z())) {
                return false;
            }
            // save = true:先存档再卸载,避免丢失区块改动
            return world.unloadChunk(ref.x(), ref.z(), true);
        } catch (Throwable throwable) {
            // 单个区块卸载失败(比如被别的插件占用)不该中断整个任务
            return false;
        }
    }

    /* ------------------------------------------------------------------ */
    /*  收尾                                                                */
    /* ------------------------------------------------------------------ */

    private void finish() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        if (request != null && request.saveWorlds()) {
            for (World world : Bukkit.getWorlds()) {
                try {
                    world.save();
                    result.worldSaved();
                } catch (Throwable throwable) {
                    plugin.logError("保存世界 " + world.getName() + " 失败", throwable);
                }
            }
        }
        busy = false;
        Consumer<OptimizeResult> finished = callback;
        callback = null;
        if (finished != null) {
            try {
                finished.accept(result);
            } catch (Throwable throwable) {
                plugin.logError("优化完成回调出错", throwable);
            }
        }
    }
}

package com.minecraftwork.entitycleaner;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 一次清理任务的参数与执行结果。
 */
public final class CleanerEngine {

    private CleanerEngine() {
    }

    /**
     * 清理任务的不可变参数。
     *
     * @param categories 要清理的分类(为空或包含 ALL 语义由调用方处理)
     * @param world      目标世界,null 表示调用者所在世界
     * @param center     范围中心,null 表示全图(不做距离过滤)
     * @param radius     半径,<=0 表示无限制
     * @param includePlayers 是否连玩家一起算(永远为 false,保留字段用于日志说明)
     * @param itemFilter 只清理这些材料(空集合表示全部物品)
     */
    public record CleanRequest(Set<MobCategory> categories,
                               World world,
                               Location center,
                               double radius,
                               Set<Material> itemFilter,
                               boolean protectNamed,
                               boolean protectTamed,
                               int maxEntities) {

        public boolean hasItemFilter() {
            return itemFilter != null && !itemFilter.isEmpty();
        }

        /** 是否处于半径过滤模式。 */
        public boolean isRanged() {
            return radius > 0 && center != null;
        }

        public String describeRange() {
            if (!isRanged()) {
                return "全图";
            }
            return String.format("以 %s 为中心,半径 %.1f 格",
                    format(center), radius);
        }

        private static String format(Location location) {
            return String.format("%s(%.0f, %.0f, %.0f)",
                    location.getWorld() == null ? "?" : location.getWorld().getName(),
                    location.getX(), location.getY(), location.getZ());
        }
    }

    /**
     * 清理结果统计。
     */
    public static final class Result {
        private final Map<MobCategory, Integer> counts = new HashMap<>();
        private final List<String> samples = new ArrayList<>();
        private int total;
        private int skippedProtected;
        private int skippedFilter;
        private boolean truncated;

        public void count(MobCategory category) {
            counts.merge(category, 1, Integer::sum);
            total++;
        }

        public void addSample(String text) {
            if (samples.size() < 8) {
                samples.add(text);
            }
        }

        public void skipProtected() {
            skippedProtected++;
        }

        public void skipFilter() {
            skippedFilter++;
        }

        public Map<MobCategory, Integer> getCounts() {
            return counts;
        }

        public int getCount(MobCategory category) {
            return counts.getOrDefault(category, 0);
        }

        public int getTotal() {
            return total;
        }

        public int getSkippedProtected() {
            return skippedProtected;
        }

        public int getSkippedFilter() {
            return skippedFilter;
        }

        public List<String> getSamples() {
            return samples;
        }

        public boolean isTruncated() {
            return truncated;
        }

        public void setTruncated(boolean truncated) {
            this.truncated = truncated;
        }
    }

    /**
     * 执行一次清理。
     *
     * @param request 清理参数
     * @return 统计结果
     */
    public static Result clean(CleanRequest request) {
        Result result = new Result();
        World world = request.world();
        if (world == null) {
            return result;
        }

        Set<MobCategory> categories = request.categories().isEmpty()
                ? EnumSet.noneOf(MobCategory.class)
                : EnumSet.copyOf(request.categories());

        boolean ranged = request.isRanged();
        Location center = request.center();
        double radiusSquared = request.radius() * request.radius();
        Vector centerVector = ranged ? center.toVector() : null;
        int max = request.maxEntities();

        List<Entity> snapshot;
        if (ranged) {
            snapshot = new ArrayList<>(world.getNearbyEntities(center, request.radius(), request.radius(), request.radius()));
        } else {
            snapshot = new ArrayList<>(world.getEntities());
        }

        for (Entity entity : snapshot) {
            if (max > 0 && result.getTotal() >= max) {
                result.setTruncated(true);
                break;
            }
            if (entity == null || entity.isDead() || !entity.isValid()) {
                continue;
            }
            MobCategory category = EntityClassifier.classify(entity, request.protectNamed(), request.protectTamed());

            if (category == MobCategory.PROTECTED) {
                result.skipProtected();
                continue;
            }
            if (!categories.contains(category)) {
                continue;
            }
            if (ranged) {
                if (!entity.getWorld().equals(center.getWorld())) {
                    continue;
                }
                if (entity.getLocation().toVector().distanceSquared(centerVector) > radiusSquared) {
                    continue;
                }
            }
            if (request.hasItemFilter()) {
                if (category == MobCategory.DROP && entity instanceof Item item) {
                    if (!EntityClassifier.matchesItemFilter(item, request.itemFilter())) {
                        result.skipFilter();
                        continue;
                    }
                } else if (category != MobCategory.DROP) {
                    // 指定了物品白名单时,不再清理生物
                    continue;
                }
            }

            result.addSample(describe(entity, category));
            result.count(category);
            entity.remove();
        }
        return result;
    }

    private static String describe(Entity entity, MobCategory category) {
        String name = entity.getType().name().toLowerCase(java.util.Locale.ROOT);
        if (entity instanceof Item item) {
            name = item.getItemStack().getType().name().toLowerCase(java.util.Locale.ROOT)
                    + " x" + item.getItemStack().getAmount();
        } else if (entity.getCustomName() != null) {
            name = name + "(" + Messages.escape(entity.getCustomName()) + ")";
        }
        return category.getColored() + " " + name;
    }

    /** 只统计不删除,用于 /cleaner preview。 */
    public static Result preview(CleanRequest request) {
        Result result = new Result();
        World world = request.world();
        if (world == null) {
            return result;
        }
        Set<MobCategory> categories = request.categories().isEmpty()
                ? EnumSet.noneOf(MobCategory.class)
                : EnumSet.copyOf(request.categories());

        boolean ranged = request.isRanged();
        Location center = request.center();
        double radiusSquared = request.radius() * request.radius();
        Vector centerVector = ranged ? center.toVector() : null;

        List<Entity> snapshot;
        if (ranged) {
            snapshot = new ArrayList<>(world.getNearbyEntities(center, request.radius(), request.radius(), request.radius()));
        } else {
            snapshot = new ArrayList<>(world.getEntities());
        }

        for (Entity entity : snapshot) {
            if (entity == null || entity.isDead() || !entity.isValid()) {
                continue;
            }
            MobCategory category = EntityClassifier.classify(entity, request.protectNamed(), request.protectTamed());
            if (category == MobCategory.PROTECTED) {
                result.skipProtected();
                continue;
            }
            if (!categories.contains(category)) {
                continue;
            }
            if (ranged) {
                if (!entity.getWorld().equals(center.getWorld())) {
                    continue;
                }
                if (entity.getLocation().toVector().distanceSquared(centerVector) > radiusSquared) {
                    continue;
                }
            }
            result.count(category);
        }
        return result;
    }

    /**
     * {@code /cleaner clean} 的默认分类集合:一切生物 + 掉落物。
     *
     * <p>刻意<b>不</b>包含 {@link MobCategory#VEHICLE}、{@link MobCategory#DECOR}
     * 与 {@link MobCategory#OTHER}:船、矿车、展示框、画、盔甲架都是玩家的财物,
     * 误删无法恢复;而「其他」里的掉落方块/TNT/展示实体多为瞬时对象,
     * 展示实体更是插件做悬浮字用的,删掉会直接弄坏别的插件。</p>
     *
     * <p>需要时用 {@code /cleaner vehicle|decor|other} 显式清理,
     * 或在 config.yml 的 {@code auto.categories} 里写出来。</p>
     */
    public static Set<MobCategory> everythingExceptProtected() {
        return EnumSet.of(MobCategory.HOSTILE, MobCategory.NEUTRAL,
                MobCategory.PASSIVE, MobCategory.DROP);
    }

    public static boolean isPlayerNearby(World world, Location location, double radius) {
        for (Player player : world.getPlayers()) {
            if (player.getLocation().distanceSquared(location) <= radius * radius) {
                return true;
            }
        }
        return false;
    }
}

package com.minecraftwork.entitycleaner;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Ambient;
import org.bukkit.entity.AnimalTamer;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Boss;
import org.bukkit.entity.Creature;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Golem;
import org.bukkit.entity.Hanging;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.NPC;
import org.bukkit.entity.Player;
import org.bukkit.entity.Slime;
import org.bukkit.entity.Tameable;
import org.bukkit.entity.Vehicle;
import org.bukkit.entity.Villager;
import org.bukkit.entity.WaterMob;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 实体分类与清理规则判定。
 *
 * <p>分类优先级(从高到低,先命中先归类):</p>
 * <ol>
 *   <li>{@link MobCategory#PROTECTED} 受保护:玩家 / 村民 / 流浪商人 / Boss / 被驯服的宠物 / 已命名生物</li>
 *   <li>{@link MobCategory#DROP} 掉落物:物品 / 经验球</li>
 *   <li>{@link MobCategory#HOSTILE} 敌对生物</li>
 *   <li>{@link MobCategory#NEUTRAL} 中立生物</li>
 *   <li>{@link MobCategory#PASSIVE} 被动生物</li>
 *   <li>{@link MobCategory#VEHICLE} 载具:船 / 矿车</li>
 *   <li>{@link MobCategory#DECOR} 展示物:物品展示框 / 画 / 拴绳结 / 盔甲架</li>
 *   <li>{@link MobCategory#OTHER} 其他实体:掉落方块 / TNT / 展示实体 等</li>
 * </ol>
 */
public final class EntityClassifier {

    private EntityClassifier() {
    }

    /** Boss 级生物:永远不清理。 */
    public static final Set<EntityType> BOSS_TYPES = EnumSet.of(
            EntityType.ENDER_DRAGON,
            EntityType.WITHER,
            EntityType.WARDEN,
            EntityType.ELDER_GUARDIAN,
            EntityType.ENDER_CRYSTAL
    );

    /**
     * 中立生物白名单。
     * 这些生物 {@code instanceof Monster} 为假,但又会主动攻击玩家,所以必须显式列出,
     * 否则会被误判成「被动生物」。
     */
    public static final Set<EntityType> NEUTRAL_OVERRIDES = EnumSet.of(
            EntityType.ENDERMAN,
            EntityType.ENDERMITE,
            EntityType.PIGLIN,
            EntityType.PIGLIN_BRUTE,
            EntityType.ZOMBIFIED_PIGLIN,
            EntityType.HOGLIN,
            EntityType.ZOGLIN,
            EntityType.SPIDER,
            EntityType.CAVE_SPIDER,
            EntityType.POLAR_BEAR,
            EntityType.WOLF,
            EntityType.BEE,
            EntityType.DOLPHIN,
            EntityType.GOAT,
            EntityType.LLAMA,
            EntityType.TRADER_LLAMA,
            EntityType.PANDA,
            EntityType.IRON_GOLEM,
            EntityType.SNOWMAN,
            EntityType.SHULKER
    );

    private static final Map<String, EntityType> BY_NAME = new HashMap<>();
    private static final Map<String, MobCategory> CATEGORY_BY_NAME = new HashMap<>();

    static {
        for (EntityType type : EntityType.values()) {
            BY_NAME.put(normalize(type.name()), type);
            // UNKNOWN 等占位类型没有 key,getKey() 会直接抛异常而不是返回 null
            try {
                NamespacedKey key = type.getKey();
                if (key != null) {
                    BY_NAME.putIfAbsent(normalize(key.getKey()), type);
                }
            } catch (IllegalArgumentException ignored) {
                // 该类型没有命名空间 key,忽略即可
            }
        }
        for (MobCategory category : MobCategory.selectable()) {
            CATEGORY_BY_NAME.put(normalize(category.name()), category);
            CATEGORY_BY_NAME.put(normalize(category.getKey()), category);
        }
    }

    /** 去掉大小写、下划线、连字符与空格,便于宽松匹配。 */
    public static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder builder = new StringBuilder(raw.length());
        for (int index = 0; index < raw.length(); index++) {
            char character = raw.charAt(index);
            if (character == '_' || character == '-' || Character.isWhitespace(character)) {
                continue;
            }
            builder.append(Character.toLowerCase(character));
        }
        return builder.toString();
    }

    /**
     * 按玩家输入的写法找实体类型,例如 {@code zombie}、{@code ZOMBIE}、{@code 僵尸} 的英文 id 均可用。
     *
     * @return 找到的类型,找不到返回 {@code null}
     */
    public static EntityType parseType(String raw) {
        String key = normalize(raw);
        if (key.isEmpty()) {
            return null;
        }
        return BY_NAME.get(key);
    }

    /**
     * 按玩家输入的写法找分类,支持中文名与英文 id。
     *
     * @return 找到的分类,找不到返回 {@code null}
     */
    public static MobCategory parseCategory(String raw) {
        String key = normalize(raw);
        if (key.isEmpty()) {
            return null;
        }
        return CATEGORY_BY_NAME.get(key);
    }

    /**
     * 判定一个实体的分类。返回 {@link MobCategory#PROTECTED} 表示该实体受保护、不会被清理。
     *
     * <p>玩家、村民、Boss 属于硬编码保护;命名生物与宠物是否保护由配置文件决定。</p>
     */
    public static MobCategory classify(Entity entity) {
        return classify(entity, true, true);
    }

    /**
     * 判定一个实体的分类,可控制命名生物与宠物是否受保护。
     *
     * @param protectNamed 命名过的生物是否保护
     * @param protectTamed 已驯服的宠物是否保护
     */
    public static MobCategory classify(Entity entity, boolean protectNamed, boolean protectTamed) {
        if (entity instanceof Player) {
            return MobCategory.PROTECTED;
        }
        if (BOSS_TYPES.contains(entity.getType()) || entity instanceof Boss) {
            return MobCategory.PROTECTED;
        }
        // 村民与流浪商人(僵尸村民由下面的类型判定兜底)
        if (entity instanceof Villager || entity instanceof NPC) {
            return MobCategory.PROTECTED;
        }
        if (entity.getType() == EntityType.ZOMBIE_VILLAGER) {
            return MobCategory.PROTECTED;
        }
        // 被驯服的宠物与已命名(命名牌命名或刷怪蛋带名字)的生物
        if (protectTamed && entity instanceof Tameable tameable) {
            // Paper 1.20.1 的 Tameable 提供 getOwner();getTamer() 在新版本才加入
            AnimalTamer owner = tameable.getOwner();
            if (tameable.isTamed() || owner != null) {
                return MobCategory.PROTECTED;
            }
        }
        if (protectNamed && entity instanceof LivingEntity living && living.getCustomName() != null) {
            return MobCategory.PROTECTED;
        }

        if (entity instanceof Item || entity.getType() == EntityType.EXPERIENCE_ORB) {
            return MobCategory.DROP;
        }

        // 船 / 矿车等载具:玩家财物,单独归类,默认不清理
        if (entity instanceof Vehicle) {
            return MobCategory.VEHICLE;
        }
        // 物品展示框 / 发光展示框 / 画 / 拴绳结 / 盔甲架:同上
        if (entity instanceof Hanging || entity instanceof ArmorStand) {
            return MobCategory.DECOR;
        }

        if (entity instanceof Monster) {
            return MobCategory.HOSTILE;
        }
        if (NEUTRAL_OVERRIDES.contains(entity.getType())) {
            return MobCategory.NEUTRAL;
        }
        // 史莱姆与岩浆怪:小型的不主动攻击,但都算中立
        if (entity instanceof Slime) {
            return MobCategory.NEUTRAL;
        }
        if (entity instanceof Creature
                || entity instanceof WaterMob
                || entity instanceof Ambient
                || entity instanceof Golem
                || entity instanceof Slime) {
            return MobCategory.PASSIVE;
        }
        if (!(entity instanceof LivingEntity)) {
            return MobCategory.OTHER;
        }
        return MobCategory.PASSIVE;
    }

    /**
     * 该实体是否属于 {@code /cleaner clean} 的默认范围:一切生物 + 掉落物。
     *
     * <p>载具(船/矿车)、展示物(展示框/画/盔甲架)与「其他」非生物实体
     * <b>不在</b>默认范围内,必须用 {@code /cleaner vehicle|decor|other} 显式清理。</p>
     */
    public static boolean isDefaultTarget(Entity entity) {
        MobCategory category = classify(entity);
        return category != MobCategory.PROTECTED
                && category != MobCategory.VEHICLE
                && category != MobCategory.DECOR
                && category != MobCategory.OTHER;
    }

    /** 物品实体是否命中「只清理特定物品」的白名单(空集合代表清全部)。 */
    public static boolean matchesItemFilter(Item item, Set<Material> materials) {
        if (materials == null || materials.isEmpty()) {
            return true;
        }
        return materials.contains(item.getItemStack().getType());
    }
}

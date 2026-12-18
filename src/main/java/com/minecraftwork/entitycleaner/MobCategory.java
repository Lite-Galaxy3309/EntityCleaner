package com.minecraftwork.entitycleaner;

import java.util.ArrayList;
import java.util.List;

/**
 * 可清理的实体分类。
 *
 * <p>分类颜色一律使用 MiniMessage 标签,<b>不要</b>用 Bukkit 的 {@code ChatColor}:
 * {@code ChatColor + 名字} 拼出来的是 {@code §} 传统颜色码,而 Adventure 的
 * MiniMessage 一旦在字符串里检测到 {@code §},就会直接抛 ParsingException,
 * 导致整条消息退回传统解析器、把 {@code <dark_gray>} 之类的标签原样显示出来。</p>
 */
public enum MobCategory {

    /**
     * 受保护分类:玩家、村民、流浪商人、Boss、宠物、命名生物。
     * 它不会出现在任何可清理列表里,只作为 {@code classify()} 的返回值使用。
     */
    PROTECTED("protected", "受保护", "<aqua>",
            "玩家、村民、流浪商人、Boss、已驯服宠物与命名生物(永远不会被清理)"),

    HOSTILE("hostile", "敌对生物", "<red>",
            "僵尸、骷髅、苦力怕、蜘蛛、女巫、掠夺者…… (会主动攻击玩家)"),

    NEUTRAL("neutral", "中立生物", "<gold>",
            "末影人、猪灵、僵尸猪灵、蜘蛛、狼、羊驼、铁傀儡…… (被打才会还手)"),

    PASSIVE("passive", "被动生物", "<green>",
            "牛、羊、猪、鸡、马、兔子、鱼、鱿鱼…… (不会攻击玩家)"),

    DROP("drop", "掉落物", "<yellow>",
            "地上的物品与经验球"),

    /** 载具。属于玩家财物,<b>不在</b> {@code /cleaner clean} 的默认范围内。 */
    VEHICLE("vehicle", "载具", "<blue>",
            "船(含运输船)、矿车(含各种变体)"),

    /** 展示物。属于玩家财物或插件挂件,<b>不在</b> {@code /cleaner clean} 的默认范围内。 */
    DECOR("decor", "展示物", "<light_purple>",
            "物品展示框、发光展示框、画、拴绳结、盔甲架"),

    /**
     * 其余非生物实体。多为瞬时对象(TNT、掉落方块)或插件用来做悬浮字的展示实体,
     * <b>不在</b> {@code /cleaner clean} 的默认范围内。
     */
    OTHER("other", "其他实体", "<gray>",
            "掉落方块、TNT、烟花、展示实体等其余非生物实体");

    private final String key;
    private final String displayName;
    private final String color;
    private final String description;

    MobCategory(String key, String displayName, String color, String description) {
        this.key = key;
        this.displayName = displayName;
        this.color = color;
        this.description = description;
    }

    public String getKey() {
        return key;
    }

    public String getDisplayName() {
        return displayName;
    }

    /** 该分类的 MiniMessage 颜色标签,例如 {@code <red>}。 */
    public String getColor() {
        return color;
    }

    public String getDescription() {
        return description;
    }

    /** MiniMessage 写法,例如 {@code <red>敌对生物}。 */
    public String getColored() {
        return color + displayName;
    }

    public static List<String> keys() {
        List<String> list = new ArrayList<>();
        for (MobCategory category : values()) {
            if (category != PROTECTED) {
                list.add(category.key);
            }
        }
        return list;
    }

    /** 可被玩家指定的分类(不含 PROTECTED)。 */
    public static List<MobCategory> selectable() {
        List<MobCategory> list = new ArrayList<>();
        for (MobCategory category : values()) {
            if (category != PROTECTED) {
                list.add(category);
            }
        }
        return list;
    }

    public static String keysJoined() {
        return String.join("/", keys());
    }

    /** 用法列表里展示的分类,用于循环显示。 */
    public static List<MobCategory> displayOrder() {
        return selectable();
    }
}

package com.minecraftwork.entitycleaner;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.command.CommandSender;

/**
 * 统一的消息发送工具,支持 config.yml 里的 MiniMessage 写法与 &amp; 颜色代码。
 *
 * <p><b>为什么需要 {@link #sectionToMiniMessage(String)}:</b>
 * Adventure 的 MiniMessage 只要在输入里发现传统 {@code §} 颜色码,就会抛
 * {@code ParsingException: Legacy formatting codes have been detected},
 * 而不是把它当普通字符。所以任何可能混入 {@code §} 的文本(分类名、命名生物、
 * 别的插件传来的名字)都必须在送进 MiniMessage 之前先翻译成标签,
 * 否则整条消息会退回传统解析器,把 {@code <dark_gray>} 之类的标签原样打出来。</p>
 */
public final class Messages {

    private static final char SECTION = '\u00A7';

    private static final MiniMessage MINI = MiniMessage.miniMessage();
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();
    private static final String PREFIX = "<gradient:#7fd1ff:#3b82f6><bold>Cleaner</bold></gradient> <dark_gray>»</dark_gray> ";

    private Messages() {
    }

    /**
     * 把文本解析成组件。
     * 先用 MiniMessage 解析;若文本只含传统 &amp; 颜色代码,则退回旧的序列化器,
     * 这样配置文件里两种写法都能用。
     */
    public static Component parse(String text) {
        if (text == null || text.isEmpty()) {
            return Component.empty();
        }
        boolean hasMiniTag = text.indexOf('<') >= 0 && text.indexOf('>') > text.indexOf('<');
        if (!hasMiniTag) {
            // 纯传统写法:把 § 也归一成 &,交给传统序列化器
            return LEGACY.deserialize(sectionToAmpersand(text));
        }
        try {
            return MINI.deserialize(sectionToMiniMessage(text));
        } catch (Exception ignored) {
            return LEGACY.deserialize(sectionToAmpersand(text));
        }
    }

    /**
     * 把传统 {@code §} 颜色码翻译成 MiniMessage 标签,
     * 例如 {@code §c敌对生物} 变成 {@code <red>敌对生物}。
     */
    public static String sectionToMiniMessage(String text) {
        if (text == null || text.indexOf(SECTION) < 0) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == SECTION && i + 1 < text.length()) {
                String tag = miniTagFor(Character.toLowerCase(text.charAt(++i)));
                if (tag != null) {
                    out.append(tag);
                }
                continue;
            }
            out.append(c);
        }
        return out.toString();
    }

    /** 把传统 {@code §} 颜色码换成 {@code &} 写法。 */
    public static String sectionToAmpersand(String text) {
        if (text == null || text.indexOf(SECTION) < 0) {
            return text;
        }
        return text.replace(SECTION, '&');
    }

    /**
     * 转义玩家可控文本里的 MiniMessage 特殊字符,
     * 避免命名生物的自定义名字被当成标签解析(或注入格式)。
     */
    public static String escape(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return text.replace("\\", "\\\\").replace("<", "\\<");
    }

    private static String miniTagFor(char code) {
        switch (code) {
            case '0': return "<black>";
            case '1': return "<dark_blue>";
            case '2': return "<dark_green>";
            case '3': return "<dark_aqua>";
            case '4': return "<dark_red>";
            case '5': return "<dark_purple>";
            case '6': return "<gold>";
            case '7': return "<gray>";
            case '8': return "<dark_gray>";
            case '9': return "<blue>";
            case 'a': return "<green>";
            case 'b': return "<aqua>";
            case 'c': return "<red>";
            case 'd': return "<light_purple>";
            case 'e': return "<yellow>";
            case 'f': return "<white>";
            case 'k': return "<obfuscated>";
            case 'l': return "<bold>";
            case 'm': return "<strikethrough>";
            case 'n': return "<underlined>";
            case 'o': return "<italic>";
            case 'r': return "<reset>";
            default: return null;
        }
    }

    public static void send(CommandSender sender, String text) {
        sender.sendMessage(parse(text));
    }

    public static void info(CommandSender sender, String text) {
        sender.sendMessage(parse(PREFIX + "<gray>" + text));
    }

    public static void success(CommandSender sender, String text) {
        sender.sendMessage(parse(PREFIX + "<green>" + text));
    }

    public static void warn(CommandSender sender, String text) {
        sender.sendMessage(parse(PREFIX + "<yellow>" + text));
    }

    public static void error(CommandSender sender, String text) {
        sender.sendMessage(parse(PREFIX + "<red>" + text));
    }

    public static String prefix() {
        return PREFIX;
    }
}

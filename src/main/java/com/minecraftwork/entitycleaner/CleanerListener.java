package com.minecraftwork.entitycleaner;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * 事件监听:把循环清理的 BossBar 补给后进服的玩家。
 */
public class CleanerListener implements Listener {

    private final EntityCleanerPlugin plugin;

    public CleanerListener(EntityCleanerPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(PlayerJoinEvent event) {
        if (plugin.isAutoRunning() && plugin.configManager().isBossBarEnabled()) {
            plugin.commandHandler().attachBossBar(event.getPlayer());
        }
    }
}

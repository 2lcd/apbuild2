package dev.anarchyphase;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.entity.PlayerDeathEvent;

final class ChatListener implements Listener {
    private final AnarchyPhasePlugin plugin;

    ChatListener(AnarchyPhasePlugin plugin) { this.plugin = plugin; }

    private boolean near(Location a, Location b) {
        double r = plugin.getConfig().getDouble("chat.radius");
        return a.getWorld().equals(b.getWorld()) && a.distanceSquared(b) <= r * r;
    }

    @EventHandler(ignoreCancelled = true)
    public void onChat(AsyncChatEvent e) {
        if (!plugin.getConfig().getBoolean("chat.local")) return;
        Location from = e.getPlayer().getLocation();
        e.viewers().removeIf(v -> v instanceof Player p && !near(from, p.getLocation()));
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        Component message = e.deathMessage();
        if (!plugin.getConfig().getBoolean("chat.local") || message == null) return;
        e.deathMessage(null);
        Location at = e.getPlayer().getLocation();
        for (Player p : Bukkit.getOnlinePlayers()) if (near(at, p.getLocation())) p.sendMessage(message);
    }
}

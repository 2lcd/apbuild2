package dev.anarchyphase;

import org.bukkit.Location;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;

/** Records what outsiders do in claims during the phase. Only admins can read it. */
final class RaidLog implements CommandExecutor {
    private final AnarchyPhasePlugin plugin;
    private final Path file;
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    RaidLog(AnarchyPhasePlugin plugin) {
        this.plugin = plugin;
        file = new File(plugin.getDataFolder(), "raidlog.txt").toPath();
    }

    void add(Player p, String action, String what, Location l, Region r) {
        if (!plugin.getConfig().getBoolean("raid-log.enabled", true)) return;
        String line = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
                + " | " + r.name + " | " + p.getName() + " " + action + " " + what + " at "
                + l.getWorld().getName() + " " + l.getBlockX() + " " + l.getBlockY() + " " + l.getBlockZ();
        io.execute(() -> {
            try {
                Files.writeString(file, line + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException e) {
                plugin.getLogger().warning("Raid log: " + e.getMessage());
            }
        });
    }

    void shutdown() {
        io.shutdown();
        try { io.awaitTermination(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    /** /raidlog [search] [page] */
    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (!s.hasPermission("anarchyphase.admin")) { plugin.send(s, "no-permission"); return true; }
        String search = a.length > 0 && !a[0].matches("\\d+") ? a[0].toLowerCase(Locale.ROOT) : "";
        String last = a.length > 0 ? a[a.length - 1] : "";
        int page = last.matches("\\d{1,6}") ? Math.max(1, Integer.parseInt(last)) : 1;
        io.execute(() -> {
            try {
                List<String> lines = Files.exists(file) ? Files.readAllLines(file, StandardCharsets.UTF_8) : List.of();
                List<String> hits = lines.stream().filter(x -> x.toLowerCase(Locale.ROOT).contains(search)).toList();
                int end = Math.max(0, hits.size() - (page - 1) * 15);
                s.sendMessage(AnarchyPhasePlugin.color("&cRaid log, page " + page + " (" + hits.size() + " entries)"));
                hits.subList(Math.max(0, end - 15), end).forEach(x -> s.sendMessage(net.kyori.adventure.text.Component.text(x)));
            } catch (IOException e) {
                s.sendMessage(AnarchyPhasePlugin.color("&cCould not read the raid log."));
            }
        });
        return true;
    }
}

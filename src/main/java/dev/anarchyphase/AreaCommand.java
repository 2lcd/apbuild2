package dev.anarchyphase;

import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** /area create|extend|remove|rename|merge|trust|untrust|info, for the region you stand in. */
final class AreaCommand implements CommandExecutor {
    private final AnarchyPhasePlugin plugin;

    AreaCommand(AnarchyPhasePlugin plugin) { this.plugin = plugin; }

    private void info(Player p, String text) { p.sendMessage(AnarchyPhasePlugin.color("&7" + text)); }

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (!(s instanceof Player p)) return true;
        Region r = plugin.claims.at(p.getLocation());
        if (r == null || !r.atLeast(p.getUniqueId(), Region.Role.MANAGER)) { plugin.send(p, "no-permission"); return true; }
        if (plugin.phase.isActive()) { plugin.send(p, "locked-in-phase"); return true; }
        String chunk = ClaimManager.key(p.getLocation());
        String action = a.length == 0 ? "create" : a[0].toLowerCase(Locale.ROOT);
        String here = r.areas.entrySet().stream().filter(e -> e.getValue().chunks.contains(chunk))
                .map(Map.Entry::getKey).findFirst().orElse(null);
        switch (action) {
            case "create" -> {
                String name = a.length > 1 ? a[1] : "area" + (r.areas.size() + 1);
                if (here != null || !valid(name) || r.areas.containsKey(name)) { info(p, "Already an area here, or name not usable."); return true; }
                Region.Area area = new Region.Area();
                area.chunks.add(chunk);
                r.areas.put(name, area);
                info(p, "Created area " + name);
            }
            case "extend" -> {
                String name = a.length > 1 ? a[1] : neighbour(r, chunk);
                Region.Area area = name == null ? null : r.areas.get(name);
                if (area == null || here != null) { info(p, "No area to extend here."); return true; }
                area.chunks.add(chunk);
                info(p, "Extended " + name);
            }
            case "remove" -> {
                if (a.length > 1) r.areas.remove(a[1]);
                else if (here != null) {
                    r.areas.get(here).chunks.remove(chunk);
                    if (r.areas.get(here).chunks.isEmpty()) r.areas.remove(here);
                }
                info(p, "Removed.");
            }
            case "rename" -> {
                String old = a.length > 2 ? a[2] : here;
                if (a.length < 2 || old == null || !r.areas.containsKey(old) || !valid(a[1]) || r.areas.containsKey(a[1])) {
                    info(p, "/area rename <newName> [area]");
                    return true;
                }
                r.areas.put(a[1], r.areas.remove(old));
                info(p, "Renamed.");
            }
            case "merge" -> {
                // Merges all areas touching this chunk into the first one.
                List<String> near = r.areas.entrySet().stream().filter(e -> touches(e.getValue(), chunk))
                        .map(Map.Entry::getKey).sorted().toList();
                if (near.size() < 2) { info(p, "Nothing to merge here."); return true; }
                Region.Area target = r.areas.get(near.get(0));
                for (String other : near.subList(1, near.size())) {
                    Region.Area old = r.areas.remove(other);
                    target.chunks.addAll(old.chunks);
                    // Only players trusted in both keep access, so nobody gains chunks by a merge.
                    target.trusted.retainAll(old.trusted);
                }
                String name = a.length > 1 && valid(a[1]) && !r.areas.containsKey(a[1]) ? a[1] : near.get(0);
                r.areas.put(name, r.areas.remove(near.get(0)));
                info(p, "Merged into " + name);
            }
            case "trust", "untrust" -> {
                String name = a.length > 2 ? a[2] : here;
                OfflinePlayer target = a.length > 1 ? Bukkit.getOfflinePlayerIfCached(a[1]) : null;
                if (target == null || name == null || !r.areas.containsKey(name)) { info(p, "/area " + action + " <player> [area]"); return true; }
                if (action.equals("trust")) r.areas.get(name).trusted.add(target.getUniqueId());
                else r.areas.get(name).trusted.remove(target.getUniqueId());
                info(p, a[1] + " " + action + "ed in " + name);
            }
            default -> info(p, "Areas: " + (r.areas.isEmpty() ? "none" : String.join(", ", r.areas.keySet())));
        }
        plugin.claims.save();
        return true;
    }

    private boolean valid(String name) { return name.matches("[A-Za-z0-9_-]{2,24}"); }

    private boolean touches(Region.Area area, String chunk) {
        if (area.chunks.contains(chunk)) return true;
        String[] p = chunk.split(";");
        int x = Integer.parseInt(p[1]), z = Integer.parseInt(p[2]);
        for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}})
            if (area.chunks.contains(ClaimManager.key(p[0], x + d[0], z + d[1]))) return true;
        return false;
    }

    private String neighbour(Region r, String chunk) {
        return r.areas.entrySet().stream().filter(e -> touches(e.getValue(), chunk))
                .map(Map.Entry::getKey).findFirst().orElse(null);
    }
}

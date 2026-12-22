package dev.anarchyphase;

import org.bukkit.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

final class ClaimManager {
    private final AnarchyPhasePlugin plugin;
    private final Map<String, Region> byChunk = new ConcurrentHashMap<>();
    private final Map<String, Region> regions = new ConcurrentHashMap<>();

    ClaimManager(AnarchyPhasePlugin plugin) { this.plugin = plugin; }

    static String key(String world, int x, int z) { return world + ";" + x + ";" + z; }
    static String key(Location l) { return key(l.getWorld().getName(), l.getBlockX() >> 4, l.getBlockZ() >> 4); }

    Region get(String id) { return regions.get(id); }
    java.util.Collection<Region> all() { return regions.values(); }

    synchronized void disband(Region r) {
        r.chunks.forEach(byChunk::remove);
        r.chunks.clear();
        regions.remove(r.id);
    }

    Region at(Location l) { return byChunk.get(key(l)); }
    Region atKey(String key) { return byChunk.get(key); }

    int chunkCount(UUID owner, String world) {
        return regions.values().stream().filter(r -> r.owner.equals(owner) && r.world.equals(world)).mapToInt(r -> r.chunks.size()).sum();
    }

    /** Returns null if claiming is allowed, otherwise the message key. */
    String check(UUID owner, Location l) {
        var c = plugin.getConfig();
        String world = l.getWorld().getName();
        int x = l.getBlockX() >> 4, z = l.getBlockZ() >> 4;
        if (!c.getStringList("claims.worlds").contains(world) || at(l) != null) return "cannot-claim";
        Location spawn = l.getWorld().getSpawnLocation();
        int sr = c.getInt("claims.spawn-protection-radius-chunks");
        if (Math.abs(x - (spawn.getBlockX() >> 4)) <= sr && Math.abs(z - (spawn.getBlockZ() >> 4)) <= sr) return "cannot-claim";
        if (chunkCount(owner, world) >= c.getInt("claims.max-chunks")) return "limit";
        if (adjacent(owner, world, x, z).isEmpty()) {
            long own = regions.values().stream().filter(r -> r.owner.equals(owner) && r.world.equals(world)).count();
            if (own >= c.getInt("claims.max-regions")) return "limit";
            int rr = c.getInt("claims.reserve-radius");
            for (int dx = -rr; dx <= rr; dx++)
                for (int dz = -rr; dz <= rr; dz++) {
                    Region other = byChunk.get(key(world, x + dx, z + dz));
                    if (other != null && !other.owner.equals(owner)) return "cannot-claim";
                }
        }
        return null;
    }

    private List<Region> adjacent(UUID owner, String world, int x, int z) {
        List<Region> found = new ArrayList<>();
        for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
            Region r = byChunk.get(key(world, x + d[0], z + d[1]));
            if (r != null && r.owner.equals(owner) && !found.contains(r)) found.add(r);
        }
        return found;
    }

    synchronized Region claim(UUID owner, Location l) {
        String world = l.getWorld().getName();
        List<Region> near = adjacent(owner, world, l.getBlockX() >> 4, l.getBlockZ() >> 4);
        Region target;
        if (near.isEmpty()) {
            String id = UUID.randomUUID().toString();
            target = new Region(id, world, owner, "Claim-" + id.substring(0, 4));
            target.mainChunk = key(l);
            regions.put(id, target);
        } else {
            target = near.get(0);
            for (Region other : near.subList(1, near.size())) {
                for (String k : other.chunks) { target.chunks.add(k); byChunk.put(k, target); }
                other.members.forEach(target.members::putIfAbsent);
                target.vault += other.vault;
                target.netherite += other.netherite;
                other.areas.forEach((n, area) -> target.areas.put(target.areas.containsKey(n) ? n + "_" + other.id.substring(0, 4) : n, area));
                regions.remove(other.id);
            }
        }
        target.chunks.add(key(l));
        byChunk.put(key(l), target);
        return target;
    }

    synchronized void unclaim(Region r, String key) {
        r.chunks.remove(key);
        r.areas.values().forEach(a -> a.chunks.remove(key));
        r.areas.values().removeIf(a -> a.chunks.isEmpty());
        byChunk.remove(key);
        if (r.chunks.isEmpty()) regions.remove(r.id);
        else if (key.equals(r.mainChunk)) r.mainChunk = r.chunks.iterator().next();
    }

    synchronized void expire() {
        long days = plugin.getConfig().getLong("claims.expire-days");
        for (Region r : regions.values()) {
            if (Bukkit.getPlayer(r.owner) != null) r.ownerSeen = System.currentTimeMillis();
            else if (days > 0 && System.currentTimeMillis() - r.ownerSeen > days * 86_400_000L) {
                r.chunks.forEach(byChunk::remove);
                regions.remove(r.id);
            }
        }
    }

    synchronized void load() {
        var file = YamlConfiguration.loadConfiguration(new File(plugin.getDataFolder(), "claims.yml"));
        for (String id : file.getKeys(false)) {
            ConfigurationSection s = file.getConfigurationSection(id);
            Region r = new Region(id, s.getString("world"), UUID.fromString(s.getString("owner")), s.getString("name"));
            r.mainChunk = s.getString("main");
            r.raidProtection = s.getBoolean("protection");
            r.vault = s.getInt("vault");
            r.netherite = s.getInt("netherite");
            r.ownerSeen = s.getLong("seen");
            for (String k : s.getStringList("chunks")) { r.chunks.add(k); byChunk.put(k, r); }
            ConfigurationSection m = s.getConfigurationSection("members");
            if (m != null) for (String u : m.getKeys(false)) r.members.put(UUID.fromString(u), Region.Role.valueOf(m.getString(u)));
            ConfigurationSection areas = s.getConfigurationSection("areas");
            if (areas != null) for (String n : areas.getKeys(false)) {
                Region.Area area = new Region.Area();
                area.chunks.addAll(areas.getStringList(n + ".chunks"));
                areas.getStringList(n + ".trusted").forEach(u -> area.trusted.add(UUID.fromString(u)));
                r.areas.put(n, area);
            }
            regions.put(id, r);
        }
    }

    synchronized void save() {
        var file = new YamlConfiguration();
        for (Region r : regions.values()) {
            var s = file.createSection(r.id);
            s.set("world", r.world);
            s.set("owner", r.owner.toString());
            s.set("name", r.name);
            s.set("main", r.mainChunk);
            s.set("protection", r.raidProtection);
            s.set("vault", r.vault);
            s.set("netherite", r.netherite);
            s.set("seen", r.ownerSeen);
            s.set("chunks", new ArrayList<>(r.chunks));
            r.members.forEach((u, role) -> s.set("members." + u, role.name()));
            r.areas.forEach((n, area) -> {
                s.set("areas." + n + ".chunks", new ArrayList<>(area.chunks));
                s.set("areas." + n + ".trusted", area.trusted.stream().map(UUID::toString).toList());
            });
        }
        try {
            file.save(new File(plugin.getDataFolder(), "claims.yml"));
        } catch (IOException e) {
            plugin.getLogger().severe("Could not save claims: " + e.getMessage());
        }
    }
}

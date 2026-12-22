package dev.anarchyphase;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

final class RaidManager {
    private final AnarchyPhasePlugin plugin;
    final Set<UUID> raiders = ConcurrentHashMap.newKeySet();
    private final Set<String> occupied = ConcurrentHashMap.newKeySet();
    private final Set<String> captured = ConcurrentHashMap.newKeySet();
    private final Map<String, Integer> progress = new ConcurrentHashMap<>();
    private final Map<UUID, Long> interrupted = new ConcurrentHashMap<>();

    private final Map<UUID, BossBar> bars = new ConcurrentHashMap<>();

    private final Map<UUID, BossBar> defenderBars = new ConcurrentHashMap<>();

    /** Defenders still in the main chunk, with the time they were last seen there. */
    private static final class Stand {
        final String chunk;
        final Map<UUID, Long> defenders = new ConcurrentHashMap<>();
        volatile long attackerSeen = System.currentTimeMillis();
        Stand(String chunk) { this.chunk = chunk; }
    }

    private final Map<String, Stand> stands = new ConcurrentHashMap<>();

    boolean inFinalStand(UUID player) {
        return stands.values().stream().anyMatch(s -> s.defenders.containsKey(player));
    }

    void removeDefender(UUID player) {
        stands.values().forEach(s -> s.defenders.remove(player));
    }

    RaidManager(AnarchyPhasePlugin plugin) { this.plugin = plugin; }

    void reset() {
        bars.keySet().forEach(this::hideLater);
        defenderBars.keySet().forEach(this::hideDefender);
        stands.clear();
        raiders.clear(); occupied.clear(); captured.clear(); progress.clear(); interrupted.clear();
    }

    void interrupt(UUID attacker) {
        interrupted.put(attacker, System.currentTimeMillis() + plugin.getConfig().getInt("raid-protection.interrupt-seconds") * 1000L);
    }

    boolean protectionActive(Region r) {
        var c = plugin.getConfig();
        return c.getBoolean("raid-protection.enabled") && r.raidProtection && !captured.contains(r.id)
                && r.world.equals(c.getString("raid-protection.world"))
                && r.chunks.size() >= c.getInt("raid-protection.min-chunks") && funded(r);
    }

    private int netheriteValue() {
        return Math.max(1, plugin.getConfig().getInt("raid-protection.netherite-value"));
    }

    boolean funded(Region r) {
        return r.vault + (long) r.netherite * netheriteValue() >= cost(r);
    }

    int cost(Region r) {
        var c = plugin.getConfig();
        return Math.max(c.getInt("raid-protection.min-cost"), r.chunks.size() * c.getInt("raid-protection.cost-per-chunk"));
    }

    /** true = chunk is still locked for attackers. */
    boolean locked(Region r, Location l) {
        return protectionActive(r) && l.getBlockY() >= plugin.getConfig().getInt("raid-protection.min-y")
                && !occupied.contains(ClaimManager.key(l));
    }

    private boolean reachable(Region r, String key) {
        String[] p = key.split(";");
        int x = Integer.parseInt(p[1]), z = Integer.parseInt(p[2]);
        for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
            String n = ClaimManager.key(p[0], x + d[0], z + d[1]);
            if (!r.chunks.contains(n) || occupied.contains(n)) return true;
        }
        return false;
    }

    void tick() {
        // Remove bars of players who stopped raiding or left.
        for (UUID id : bars.keySet()) if (!raiders.contains(id) || Bukkit.getPlayer(id) == null) hideLater(id);
        if (!plugin.phase.isActive()) return;
        Set<String> contested = ConcurrentHashMap.newKeySet();
        for (UUID id : raiders) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) p.getScheduler().run(plugin, t -> occupy(p), null);
        }
        // Abandoned chunks lose one second of progress.
        for (UUID id : raiders) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) contested.add(ClaimManager.key(p.getLocation()));
        }
        progress.replaceAll((k, v) -> contested.contains(k) ? v : v - 1);
        progress.values().removeIf(v -> v <= 0);
        defenders();
        finalStands();
    }

    private void hideDefender(UUID id) {
        BossBar bar = defenderBars.remove(id);
        Player p = Bukkit.getPlayer(id);
        if (bar != null && p != null) p.getScheduler().run(plugin, t -> p.hideBossBar(bar), null);
    }

    /** Members see the most advanced occupation in their region. */
    private void defenders() {
        int max = Math.max(1, plugin.getConfig().getInt("raid-protection.occupy-seconds"));
        for (Player p : Bukkit.getOnlinePlayers()) {
            UUID id = p.getUniqueId();
            var top = progress.entrySet().stream().filter(e -> {
                Region r = plugin.claims.atKey(e.getKey());
                return r != null && r.belongs(id);
            }).max(Map.Entry.comparingByValue()).orElse(null);
            if (top == null) { hideDefender(id); continue; }
            Region r = plugin.claims.atKey(top.getKey());
            if (r == null) continue;
            String[] k = top.getKey().split(";");
            int percent = Math.min(100, top.getValue() * 100 / max);
            boolean main = top.getKey().equals(r.mainChunk);
            Component name = plugin.text(main ? "bar-defend-main" : "bar-defend", "region", r.name, "percent", percent,
                    "x", Integer.parseInt(k[1]) * 16 + 8, "z", Integer.parseInt(k[2]) * 16 + 8);
            BossBar.Color color = main ? BossBar.Color.YELLOW : BossBar.Color.RED;
            BossBar bar = defenderBars.computeIfAbsent(id, u -> {
                BossBar created = BossBar.bossBar(name, 0f, color, BossBar.Overlay.PROGRESS);
                p.getScheduler().run(plugin, t -> p.showBossBar(created), null);
                return created;
            });
            bar.name(name);
            bar.color(color);
            bar.progress(percent / 100f);
        }
        // Forget players who left, so the bar is shown again after rejoining.
        defenderBars.keySet().removeIf(id -> Bukkit.getPlayer(id) == null);
    }

    private void hide(Player p) {
        BossBar bar = bars.remove(p.getUniqueId());
        if (bar != null) p.hideBossBar(bar);
    }

    private void hideLater(UUID id) {
        Player p = Bukkit.getPlayer(id);
        if (p == null) bars.remove(id);
        else p.getScheduler().run(plugin, t -> hide(p), null);
    }

    private void show(Player p, String key, int percent, BossBar.Color color) {
        BossBar bar = bars.computeIfAbsent(p.getUniqueId(), id -> {
            BossBar created = BossBar.bossBar(Component.empty(), 0f, color, BossBar.Overlay.PROGRESS);
            p.showBossBar(created);
            return created;
        });
        bar.name(plugin.text(key, "percent", percent));
        bar.color(color);
        bar.progress(Math.min(1f, percent / 100f));
    }

    private void occupy(Player p) {
        Location l = p.getLocation();
        Region r = plugin.claims.at(l);
        String key = ClaimManager.key(l);
        if (p.isDead() || !raiders.contains(p.getUniqueId()) || r == null || r.belongs(p.getUniqueId())) { hide(p); return; }
        if (stands.containsKey(r.id) && key.equals(r.mainChunk)) {
            show(p, "bar-final-stand", 100, BossBar.Color.YELLOW);
            return;
        }
        if (occupied.contains(key)) { show(p, "bar-occupied", 100, BossBar.Color.GREEN); return; }
        if (!protectionActive(r) || !reachable(r, key)) { hide(p); return; }
        int max = Math.max(1, plugin.getConfig().getInt("raid-protection.occupy-seconds"));
        boolean main = key.equals(r.mainChunk);
        boolean paused = interrupted.getOrDefault(p.getUniqueId(), 0L) > System.currentTimeMillis();
        int now = paused ? progress.getOrDefault(key, 0) : progress.merge(key, 1, Integer::sum);
        show(p, main ? "bar-main" : "bar-claiming", now * 100 / max, main ? BossBar.Color.YELLOW : BossBar.Color.RED);
        if (paused) return;
        p.addPotionEffect(new org.bukkit.potion.PotionEffect(org.bukkit.potion.PotionEffectType.GLOWING, 40, 0));
        if (now < max) return;
        show(p, "bar-occupied", 100, BossBar.Color.GREEN);
        progress.remove(key);
        if (key.equals(r.mainChunk)) {
            Stand stand = new Stand(key);
            for (Player o : Bukkit.getOnlinePlayers())
                if (r.belongs(o.getUniqueId()) && !o.isDead() && ClaimManager.key(o.getLocation()).equals(key))
                    stand.defenders.put(o.getUniqueId(), System.currentTimeMillis());
            if (stand.defenders.isEmpty()) capture(r, l);
            else {
                stands.put(r.id, stand);
                Bukkit.broadcast(plugin.text("final-stand", "region", r.name));
            }
            return;
        }
        occupied.add(key);
        show(p, "bar-occupied", 100, BossBar.Color.GREEN);
        plugin.send(p, "occupied");
    }

    private void finalStands() {
        long now = System.currentTimeMillis();
        var c = plugin.getConfig();
        stands.forEach((regionId, stand) -> {
            Region r = plugin.claims.get(regionId);
            if (r == null) { stands.remove(regionId); return; }
            Location attacker = null;
            for (UUID id : raiders) {
                Player p = Bukkit.getPlayer(id);
                if (p != null && !p.isDead() && ClaimManager.key(p.getLocation()).equals(stand.chunk)) attacker = p.getLocation();
            }
            if (attacker != null) stand.attackerSeen = now;
            else if (now - stand.attackerSeen > c.getInt("raid-protection.final-stand-reset-seconds") * 1000L) {
                stands.remove(regionId);
                return;
            }
            for (UUID id : stand.defenders.keySet()) {
                Player p = Bukkit.getPlayer(id);
                if (p == null || p.isDead()) stand.defenders.remove(id);
                else if (ClaimManager.key(p.getLocation()).equals(stand.chunk)) {
                    stand.defenders.put(id, now);
                    p.getScheduler().run(plugin, t -> p.addPotionEffect(new org.bukkit.potion.PotionEffect(
                            org.bukkit.potion.PotionEffectType.GLOWING, 40, 0)), null);
                } else if (now - stand.defenders.get(id) > c.getInt("raid-protection.final-stand-return-seconds") * 1000L)
                    stand.defenders.remove(id);
            }
            if (stand.defenders.isEmpty() && attacker != null) {
                stands.remove(regionId);
                capture(r, attacker);
            }
        });
    }

    private void capture(Region r, Location l) {
        if (!captured.add(r.id)) return;
        occupied.add(r.mainChunk);
        Bukkit.getRegionScheduler().run(plugin, l, t -> {
            // The vault stake drops at the main chunk: diamonds first, then netherite.
            synchronized (r) {
                int diamonds = Math.min(r.vault, cost(r));
                int ingots = Math.min(r.netherite, (cost(r) - diamonds + netheriteValue() - 1) / netheriteValue());
                r.vault -= diamonds;
                r.netherite -= ingots;
                drop(l, Material.DIAMOND, diamonds);
                drop(l, Material.NETHERITE_INGOT, ingots);
            }
            plugin.claims.save();
        });
        Bukkit.broadcast(plugin.text("captured", "region", r.name));
    }

    private void drop(Location l, Material material, int amount) {
        while (amount > 0) {
            int stack = Math.min(amount, material.getMaxStackSize());
            l.getWorld().dropItemNaturally(l, new ItemStack(material, stack));
            amount -= stack;
        }
    }
}

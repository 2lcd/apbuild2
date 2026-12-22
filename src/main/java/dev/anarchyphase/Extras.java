package dev.anarchyphase;

import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.*;
import org.bukkit.generator.structure.Structure;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.BoundingBox;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Claim transfer, auto claim, borders, shulker respawn, pearl glitch and logout protection. */
final class Extras implements Listener, CommandExecutor {
    private record Offer(String regionId, UUID from, long expires) {}

    private final AnarchyPhasePlugin plugin;
    private final Commands commands;
    private final NamespacedKey quitTime;
    private final Map<UUID, Offer> offers = new ConcurrentHashMap<>();
    private final Set<UUID> autoClaim = ConcurrentHashMap.newKeySet();
    private final Set<UUID> borders = ConcurrentHashMap.newKeySet();

    Extras(AnarchyPhasePlugin plugin, Commands commands) {
        this.plugin = plugin;
        this.commands = commands;
        quitTime = new NamespacedKey(plugin, "quit_time");
    }

    private void info(Player p, String text) { p.sendMessage(AnarchyPhasePlugin.color("&7" + text)); }

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (!(s instanceof Player p)) return true;
        switch (cmd.getName()) {
            case "region" -> transfer(p, a);
            case "accept" -> answer(p, true);
            case "deny" -> answer(p, false);
            case "borders" -> {
                if (a.length > 0 && a[0].equalsIgnoreCase("hide")) borders.remove(p.getUniqueId());
                else if (borders.add(p.getUniqueId())) showBorders(p);
                info(p, "Borders " + (borders.contains(p.getUniqueId()) ? "shown." : "hidden."));
            }
            default -> { return false; }
        }
        return true;
    }

    boolean toggleAutoClaim(Player p) {
        if (autoClaim.remove(p.getUniqueId())) return false;
        autoClaim.add(p.getUniqueId());
        return true;
    }

    // ---------- transfer ----------

    /** /region transfer <player> [region], /region leave <region> */
    private void transfer(Player p, String[] a) {
        boolean leave = a.length == 2 && a[0].equalsIgnoreCase("leave");
        if (!leave && (a.length < 2 || !a[0].equalsIgnoreCase("transfer"))) {
            info(p, "/region transfer <player> [region], /region leave <region>");
            return;
        }
        String wanted = leave ? a[1] : a.length > 2 ? a[2] : null;
        Region r = wanted == null ? plugin.claims.at(p.getLocation()) : plugin.claims.all().stream()
                .filter(x -> x.name.equalsIgnoreCase(wanted) && x.role(p.getUniqueId()) != null).findFirst().orElse(null);
        if (r == null) { plugin.send(p, "no-permission"); return; }
        if (leave) {
            r.members.remove(p.getUniqueId());
            plugin.claims.save();
            info(p, "You left " + r.name);
            return;
        }
        Player target = Bukkit.getPlayer(a[1]);
        if (!r.owner.equals(p.getUniqueId()) || target == null || target == p) { plugin.send(p, "no-permission"); return; }
        if (plugin.phase.isActive()) { plugin.send(p, "locked-in-phase"); return; }
        offers.put(target.getUniqueId(), new Offer(r.id, p.getUniqueId(), System.currentTimeMillis() + 60_000));
        info(p, "Transfer request sent.");
        info(target, p.getName() + " wants to give you the region " + r.name + ". /accept or /deny (60s)");
    }

    private void answer(Player p, boolean accept) {
        Offer offer = offers.remove(p.getUniqueId());
        if (offer == null || offer.expires() < System.currentTimeMillis()) { info(p, "No open request."); return; }
        Player old = Bukkit.getPlayer(offer.from());
        if (!accept) {
            info(p, "Declined.");
            if (old != null) info(old, p.getName() + " declined.");
            return;
        }
        Region r = plugin.claims.get(offer.regionId());
        if (r == null || !r.owner.equals(offer.from())) { info(p, "That region is no longer available."); return; }
        if (plugin.phase.isActive()) { plugin.send(p, "locked-in-phase"); return; }
        long regions = plugin.claims.all().stream().filter(x -> x.owner.equals(p.getUniqueId()) && x.world.equals(r.world)).count();
        if (regions >= plugin.getConfig().getInt("claims.max-regions")
                || plugin.claims.chunkCount(p.getUniqueId(), r.world) + r.chunks.size() > plugin.getConfig().getInt("claims.max-chunks")) {
            plugin.send(p, "limit");
            return;
        }
        r.owner = p.getUniqueId();
        r.ownerSeen = System.currentTimeMillis();
        r.members.remove(p.getUniqueId());
        r.members.remove(offer.from());
        r.areas.values().forEach(area -> area.trusted.remove(offer.from()));
        plugin.claims.save();
        info(p, "You now own " + r.name);
        if (old != null) info(old, p.getName() + " now owns " + r.name);
    }

    // ---------- auto claim, borders ----------

    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    public void onMove(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        if (!autoClaim.contains(p.getUniqueId())
                || (e.getFrom().getBlockX() >> 4 == e.getTo().getBlockX() >> 4 && e.getFrom().getBlockZ() >> 4 == e.getTo().getBlockZ() >> 4)) return;
        p.getScheduler().run(plugin, t -> {
            if (plugin.claims.at(p.getLocation()) != null) return;
            if (!commands.tryClaim(p)) {
                autoClaim.remove(p.getUniqueId());
                info(p, "Auto claim off.");
            }
        }, null);
    }

    private void showBorders(Player p) {
        p.getScheduler().runAtFixedRate(plugin, task -> {
            if (!borders.contains(p.getUniqueId())) { task.cancel(); return; }
            Location l = p.getLocation();
            int cx = l.getBlockX() >> 4, cz = l.getBlockZ() >> 4;
            String world = l.getWorld().getName();
            int[][] sides = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
            for (int x = cx - 2; x <= cx + 2; x++)
                for (int z = cz - 2; z <= cz + 2; z++) {
                    String key = ClaimManager.key(world, x, z);
                    Region r = plugin.claims.atKey(key);
                    if (r == null) continue;
                    for (int[] d : sides) {
                        String next = ClaimManager.key(world, x + d[0], z + d[1]);
                        boolean regionEdge = plugin.claims.atKey(next) != r;
                        boolean areaEdge = r.areas.values().stream().anyMatch(a -> a.chunks.contains(key) && !a.chunks.contains(next));
                        if (!regionEdge && !areaEdge) continue;
                        Color color = !regionEdge ? Color.YELLOW : r.belongs(p.getUniqueId()) ? Color.LIME : Color.RED;
                        for (int i = 0; i <= 16; i += 2) {
                            double px = x * 16 + (d[0] == 1 ? 16 : d[0] == -1 ? 0 : i);
                            double pz = z * 16 + (d[1] == 1 ? 16 : d[1] == -1 ? 0 : i);
                            p.spawnParticle(Particle.DUST, px, l.getY() + 1, pz, 1, new Particle.DustOptions(color, 1.2f));
                        }
                    }
                }
        }, () -> borders.remove(p.getUniqueId()), 1L, 10L);
    }

    // ---------- protection ----------

    /** Stops pearls from putting an outsider inside a wall of a claim. */
    @EventHandler(ignoreCancelled = true)
    public void onPearl(PlayerTeleportEvent e) {
        if (e.getCause() != PlayerTeleportEvent.TeleportCause.ENDER_PEARL) return;
        Location to = e.getTo();
        Region r = plugin.claims.at(to);
        if (r == null || r.access(e.getPlayer().getUniqueId(), ClaimManager.key(to))) return;
        BoundingBox body = new BoundingBox(to.getX() - 0.29, to.getY() + 0.01, to.getZ() - 0.29,
                to.getX() + 0.29, to.getY() + 1.79, to.getZ() + 0.29);
        for (int x = (int) Math.floor(body.getMinX()); x <= Math.floor(body.getMaxX()); x++)
            for (int y = (int) Math.floor(body.getMinY()); y <= Math.floor(body.getMaxY()); y++)
                for (int z = (int) Math.floor(body.getMinZ()); z <= Math.floor(body.getMaxZ()); z++) {
                    var block = to.getWorld().getBlockAt(x, y, z);
                    for (BoundingBox part : block.getCollisionShape().getBoundingBoxes())
                        if (part.clone().shift(x, y, z).overlaps(body)) { e.setCancelled(true); return; }
                }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        autoClaim.remove(e.getPlayer().getUniqueId());
        borders.remove(e.getPlayer().getUniqueId());
        e.getPlayer().getPersistentDataContainer().set(quitTime, PersistentDataType.LONG, System.currentTimeMillis());
    }

    /** Logged out too long inside a foreign claim: move to the surface. */
    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        Long quit = p.getPersistentDataContainer().get(quitTime, PersistentDataType.LONG);
        double hours = plugin.getConfig().getDouble("protection.logout-surface-hours");
        if (quit == null || hours <= 0 || System.currentTimeMillis() - quit < hours * 3_600_000) return;
        Location l = p.getLocation();
        Region r = plugin.claims.at(l);
        if (r == null || r.belongs(p.getUniqueId()) || l.getWorld().getEnvironment() != World.Environment.NORMAL) return;
        l.getWorld().getChunkAtAsync(l).thenAccept(chunk -> Bukkit.getRegionScheduler().run(plugin, l, t -> {
            Location surface = l.clone();
            surface.setY(l.getWorld().getHighestBlockYAt(l) + 1);
            p.teleportAsync(surface);
        }));
    }

    @EventHandler
    public void onPlayerDeath(PlayerDeathEvent e) {
        plugin.raids.removeDefender(e.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onShulker(EntityDeathEvent e) {
        int minutes = plugin.getConfig().getInt("world.shulker-respawn-minutes");
        if (!(e.getEntity() instanceof Shulker) || minutes <= 0) return;
        Location l = e.getEntity().getLocation();
        if (l.getWorld().getEnvironment() != World.Environment.THE_END
                || l.getWorld().getStructures(l.getBlockX() >> 4, l.getBlockZ() >> 4, Structure.END_CITY).isEmpty()) return;
        respawn(l, minutes);
    }

    private void respawn(Location l, int minutes) {
        Bukkit.getRegionScheduler().runDelayed(plugin, l, t -> {
            // Try again later if nobody is around or the spot is built over.
            if (!l.getWorld().isChunkLoaded(l.getBlockX() >> 4, l.getBlockZ() >> 4) || !l.getBlock().isPassable()) respawn(l, minutes);
            else l.getWorld().spawn(l, Shulker.class);
        }, minutes * 1200L);
    }
}

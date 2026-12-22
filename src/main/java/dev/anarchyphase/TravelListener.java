package dev.anarchyphase;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.event.vehicle.VehicleExitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

final class TravelListener implements Listener {
    private final AnarchyPhasePlugin plugin;
    private record Pending(ScheduledTask task, BossBar bar) {}
    private final Map<UUID, Pending> waiting = new ConcurrentHashMap<>();

    TravelListener(AnarchyPhasePlugin plugin) { this.plugin = plugin; }

    void home(Player p) {
        Location bed = p.getRespawnLocation(false);
        if (bed == null) { plugin.send(p, "no-home"); return; }
        p.addPotionEffect(new PotionEffect(PotionEffectType.GLOWING, plugin.getConfig().getInt("travel.home-glow-seconds") * 20, 0));
        countdown(p, "Home", plugin.getConfig().getInt("travel.home-delay-seconds"), () ->
                bed.getWorld().getChunkAtAsync(bed).thenAccept(chunk ->
                        Bukkit.getRegionScheduler().run(plugin, bed, t -> {
                            if (!Tag.BEDS.isTagged(bed.getBlock().getType())) plugin.send(p, "no-home");
                            else p.getScheduler().run(plugin, x -> teleport(p, bed.clone().add(0.5, 0.6, 0.5)), null);
                        })));
    }

    /** A pearl that was in the air for a while comes from a stasis chamber. */
    @EventHandler(ignoreCancelled = true)
    public void onStasis(ProjectileHitEvent e) {
        var c = plugin.getConfig();
        int delay = c.getInt("travel.stasis-delay-seconds");
        if (delay <= 0 || !(e.getEntity() instanceof EnderPearl pearl) || !(pearl.getShooter() instanceof Player p)
                || pearl.getTicksLived() < c.getInt("travel.stasis-min-pearl-age-seconds") * 20) return;
        Location to = pearl.getLocation();
        e.setCancelled(true);
        pearl.remove();
        p.getScheduler().run(plugin, t -> {
            p.addPotionEffect(new PotionEffect(PotionEffectType.GLOWING, c.getInt("travel.home-glow-seconds") * 20, 0));
            countdown(p, "Stasis", delay, () -> {
                to.setYaw(p.getLocation().getYaw());
                to.setPitch(p.getLocation().getPitch());
                teleport(p, to);
            });
        }, null);
    }

    /** Boss bar that stays visible for the whole waiting time. A new request replaces the old one. */
    private void countdown(Player p, String type, int seconds, Runnable done) {
        cancel(p);
        if (seconds <= 0) { done.run(); return; }
        BossBar bar = BossBar.bossBar(label("countdown", type, seconds), 1f, BossBar.Color.RED, BossBar.Overlay.PROGRESS);
        p.showBossBar(bar);
        int[] left = {seconds};
        ScheduledTask task = p.getScheduler().runAtFixedRate(plugin, t -> {
            if (p.isDead()) { cancel(p); return; }
            boolean paused = plugin.combat.isTagged(p);
            if (!paused) left[0]--;
            if (left[0] <= 0) { cancel(p); done.run(); return; }
            bar.name(label(paused ? "countdown-paused" : "countdown", type, left[0]));
            bar.progress((float) left[0] / seconds);
        }, () -> waiting.remove(p.getUniqueId()), 20L, 20L);
        if (task != null) waiting.put(p.getUniqueId(), new Pending(task, bar));
    }

    private Component label(String key, String type, int seconds) {
        return plugin.text(key, "type", type, "seconds", seconds);
    }

    private void cancel(Player p) {
        Pending old = waiting.remove(p.getUniqueId());
        if (old == null) return;
        old.task().cancel();
        p.hideBossBar(old.bar());
    }

    private void teleport(Player p, Location to) {
        if (p.getVehicle() instanceof AbstractHorse horse) {
            horse.eject();
            horse.teleportAsync(to).thenAccept(ok -> p.teleportAsync(to).thenAccept(done ->
                    horse.getScheduler().runDelayed(plugin, t -> horse.addPassenger(p), null, 2L)));
        } else p.teleportAsync(to);
        plugin.send(p, "teleported");
    }

    @SuppressWarnings("deprecation")
    @EventHandler(ignoreCancelled = true)
    public void onHorseDamage(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof AbstractHorse horse) || horse.getEquipment() == null) return;
        String armor = horse.getEquipment().getItem(EquipmentSlot.BODY).getType().name();
        double reduction = plugin.getConfig().getDouble("travel.horse-armor-reduction." + armor, -1);
        if (reduction < 0 || !e.isApplicable(EntityDamageEvent.DamageModifier.ARMOR)) return;
        e.setDamage(EntityDamageEvent.DamageModifier.ARMOR, 0);
        e.setDamage(EntityDamageEvent.DamageModifier.BASE, e.getDamage(EntityDamageEvent.DamageModifier.BASE) * (1 - reduction));
    }

    @EventHandler(ignoreCancelled = true)
    public void onEnter(VehicleEnterEvent e) {
        if (e.getVehicle() instanceof Minecart cart && e.getEntered() instanceof Player)
            cart.setMaxSpeed(plugin.getConfig().getDouble("travel.player-minecart-blocks-per-second") / 20.0);
    }

    @EventHandler(ignoreCancelled = true)
    public void onExit(VehicleExitEvent e) {
        if (e.getVehicle() instanceof Minecart cart && e.getExited() instanceof Player) cart.setMaxSpeed(0.4);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPortal(PlayerPortalEvent e) {
        var c = plugin.getConfig();
        if (!c.getBoolean("travel.nether-one-to-one") || e.getCause() != PlayerPortalEvent.TeleportCause.NETHER_PORTAL) return;
        boolean toNether = e.getFrom().getWorld().getName().equals(c.getString("travel.overworld"));
        World target = Bukkit.getWorld(c.getString(toNether ? "travel.nether" : "travel.overworld", "world"));
        if (target == null) return;
        Location to = e.getFrom().clone();
        to.setWorld(target);
        if (toNether) to.setY(Math.max(5, Math.min(120, to.getY())));
        e.setTo(to);
    }
}

package dev.anarchyphase;

import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.Block;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.player.*;
import org.bukkit.event.world.PortalCreateEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

final class ProtectionListener implements Listener {
    private final AnarchyPhasePlugin plugin;
    private final NamespacedKey speedKey;

    ProtectionListener(AnarchyPhasePlugin plugin) {
        this.plugin = plugin;
        speedKey = new NamespacedKey(plugin, "raid_speed");
    }

    private Region foreign(Player p, Location l) {
        Region r = plugin.claims.at(l);
        return r == null || r.access(p.getUniqueId(), ClaimManager.key(l)) || (plugin.getConfig().getBoolean("protection.admin-bypass") && p.hasPermission("anarchyphase.admin")) ? null : r;
    }

    private boolean mayRaid(Player p, Region r, Location l) {
        // Claims without raid protection can be raided without /raid.
        boolean allowed = plugin.raids.raiders.contains(p.getUniqueId()) || !plugin.raids.protectionActive(r);
        return plugin.phase.isActive() && allowed && !r.belongs(p.getUniqueId()) && !plugin.raids.locked(r, l);
    }

    private void deny(Player p, Cancellable e) {
        e.setCancelled(true);
        plugin.send(p, "protected");
    }

    private void alert(Player p, Region r) {
        var c = plugin.getConfig();
        if (ThreadLocalRandom.current().nextDouble() >= c.getDouble("protection.alert-chance")) return;
        p.addPotionEffect(new PotionEffect(PotionEffectType.GLOWING, c.getInt("protection.alert-glow-seconds") * 20, 0));
        plugin.discord.alert(r);
        for (Player o : Bukkit.getOnlinePlayers())
            if (r.role(o.getUniqueId()) != null) plugin.send(o, "alert", "region", r.name);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Location l = e.getBlock().getLocation();
        Region r = foreign(e.getPlayer(), l);
        if (r == null) return;
        if (!mayRaid(e.getPlayer(), r, l)) deny(e.getPlayer(), e);
        else {
            plugin.log.add(e.getPlayer(), "broke", e.getBlock().getType().name(), l, r);
            alert(e.getPlayer(), r);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        Location l = e.getBlock().getLocation();
        Region r = foreign(e.getPlayer(), l);
        if (r == null) return;
        String type = e.getBlock().getType().name();
        if (approach(e.getPlayer(), type)) {
            plugin.log.add(e.getPlayer(), "placed", type, l, r);
            return;
        }
        if (!mayRaid(e.getPlayer(), r, l) || plugin.getConfig().getStringList("protection.attacker-forbidden-place").contains(type))
            deny(e.getPlayer(), e);
        else {
            plugin.log.add(e.getPlayer(), "placed", type, l, r);
            alert(e.getPlayer(), r);
        }
    }

    /** Helper blocks raiders may place even in locked chunks. */
    private boolean approach(Player p, String type) {
        return plugin.phase.isActive() && plugin.raids.raiders.contains(p.getUniqueId())
                && plugin.getConfig().getStringList("raid-protection.allowed-attacker-place").contains(type);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent e) {
        Location l = e.getBlock().getLocation();
        Region r = foreign(e.getPlayer(), l);
        if (r == null) return;
        String liquid = e.getBucket() == Material.LAVA_BUCKET ? "LAVA" : "WATER";
        if (!approach(e.getPlayer(), liquid) && !(liquid.equals("WATER") && mayRaid(e.getPlayer(), r, l))) deny(e.getPlayer(), e);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent e) {
        if (foreign(e.getPlayer(), e.getBlock().getLocation()) != null) deny(e.getPlayer(), e);
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        Block b = e.getClickedBlock();
        if (b == null) return;
        Region r = foreign(e.getPlayer(), b.getLocation());
        if (r == null) return;
        if (e.getAction() == Action.PHYSICAL) { e.setCancelled(true); return; }
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        boolean mechanism = Tag.DOORS.isTagged(b.getType()) || Tag.TRAPDOORS.isTagged(b.getType())
                || Tag.FENCE_GATES.isTagged(b.getType()) || Tag.BUTTONS.isTagged(b.getType()) || b.getType() == Material.LEVER;
        boolean container = b.getState() instanceof org.bukkit.block.Container;
        if (mechanism || (container && !mayRaid(e.getPlayer(), r, b.getLocation()))) deny(e.getPlayer(), e);
        else if (container) plugin.log.add(e.getPlayer(), "opened", b.getType().name(), b.getLocation(), r);
    }

    @EventHandler(ignoreCancelled = true)
    public void onEntityInteract(PlayerInteractEntityEvent e) {
        if (e.getRightClicked() instanceof Player) return;
        if (!plugin.phase.isActive() && foreign(e.getPlayer(), e.getRightClicked().getLocation()) != null) deny(e.getPlayer(), e);
    }

    @EventHandler(ignoreCancelled = true)
    public void onEntityDamage(EntityDamageByEntityEvent e) {
        if (e.getEntity() instanceof Player || e.getEntity() instanceof Monster || plugin.phase.isActive()
                || plugin.combat.isDummy(e.getEntity())) return;
        Entity d = e.getDamager();
        if (d instanceof Projectile pr && pr.getShooter() instanceof Player shooter) d = shooter;
        if (d instanceof Player p && foreign(p, e.getEntity().getLocation()) != null) deny(p, e);
    }

    @EventHandler(ignoreCancelled = true)
    public void onHanging(HangingBreakByEntityEvent e) {
        if (!plugin.phase.isActive() && e.getRemover() instanceof Player p && foreign(p, e.getEntity().getLocation()) != null) deny(p, e);
    }

    private void filterExplosion(List<Block> blocks) {
        var c = plugin.getConfig();
        blocks.removeIf(b -> {
            Region r = plugin.claims.at(b.getLocation());
            if (r == null) return false;
            if (!plugin.phase.isActive()) return !c.getBoolean("protection.explosions-break-claims-outside-phase");
            if (plugin.raids.locked(r, b.getLocation())) return true;
            boolean door = Tag.DOORS.isTagged(b.getType()) || Tag.TRAPDOORS.isTagged(b.getType());
            double chance = c.getDouble("protection." + (door ? "door-explosion-block-chance-in-phase" : "explosion-block-chance-in-phase"));
            return ThreadLocalRandom.current().nextDouble() >= chance;
        });
    }

    @EventHandler public void onExplode(EntityExplodeEvent e) { filterExplosion(e.blockList()); }
    @EventHandler public void onBlockExplode(BlockExplodeEvent e) { filterExplosion(e.blockList()); }

    @EventHandler(ignoreCancelled = true)
    public void onWither(EntityChangeBlockEvent e) {
        if (e.getEntity() instanceof Wither && plugin.claims.at(e.getBlock().getLocation()) != null) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBurn(BlockBurnEvent e) {
        if (plugin.claims.at(e.getBlock().getLocation()) != null) e.setCancelled(true);
    }

    private boolean crosses(Block from, Block to) {
        Region target = plugin.claims.at(to.getLocation());
        if (target == null) return false;
        Region source = plugin.claims.at(from.getLocation());
        return source == null || !Objects.equals(source.owner, target.owner);
    }

    @EventHandler(ignoreCancelled = true)
    public void onFlow(BlockFromToEvent e) {
        if (crosses(e.getBlock(), e.getToBlock())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onExtend(BlockPistonExtendEvent e) {
        for (Block b : e.getBlocks())
            if (crosses(e.getBlock(), b.getRelative(e.getDirection()))) { e.setCancelled(true); return; }
        if (crosses(e.getBlock(), e.getBlock().getRelative(e.getDirection()))) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onRetract(BlockPistonRetractEvent e) {
        for (Block b : e.getBlocks()) if (crosses(e.getBlock(), b)) { e.setCancelled(true); return; }
    }

    @EventHandler(ignoreCancelled = true)
    public void onPortal(PortalCreateEvent e) {
        if (e.getEntity() instanceof Player p)
            for (var state : e.getBlocks())
                if (foreign(p, state.getLocation()) != null) { deny(p, e); return; }
    }

    @EventHandler(ignoreCancelled = true)
    public void onChorus(PlayerTeleportEvent e) {
        if (e.getCause() == PlayerTeleportEvent.TeleportCause.CONSUMABLE_EFFECT && !plugin.phase.isActive()
                && foreign(e.getPlayer(), e.getTo()) != null) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        if (e.getFrom().getBlockX() >> 4 == e.getTo().getBlockX() >> 4 && e.getFrom().getBlockZ() >> 4 == e.getTo().getBlockZ() >> 4) return;
        announce(e.getPlayer(), e.getFrom(), e.getTo());
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    public void onTeleportNotice(PlayerTeleportEvent e) {
        announce(e.getPlayer(), e.getFrom(), e.getTo());
    }

    private String areaAt(Region r, Location l) {
        if (r == null) return null;
        String chunk = ClaimManager.key(l);
        return r.areas.entrySet().stream().filter(a -> a.getValue().chunks.contains(chunk))
                .map(java.util.Map.Entry::getKey).sorted().findFirst().orElse(null);
    }

    /** Action bar text when entering or leaving a region or area, without the chat prefix. */
    private void announce(Player p, Location fromLocation, Location toLocation) {
        Region from = plugin.claims.at(fromLocation), to = plugin.claims.at(toLocation);
        String oldArea = areaAt(from, fromLocation), area = areaAt(to, toLocation);
        if (from != to) {
            if (to == null) notice(p, "leave-region", from.name, oldArea);
            else notice(p, area == null ? "enter-region" : "enter-region-area", to.name, area);
        } else if (!Objects.equals(oldArea, area)) {
            if (area == null) notice(p, "leave-area", to.name, oldArea);
            else notice(p, "enter-area", to.name, area);
        }
    }

    private void notice(Player p, String key, String region, String area) {
        String text = plugin.getConfig().getString("messages." + key, key)
                .replace("{region}", region).replace("{area}", String.valueOf(area));
        p.sendActionBar(AnarchyPhasePlugin.color(text));
    }

    /** Every breakable block takes protection.mine-seconds, whatever the block or tool. */
    private void updateSpeed(Player p, Block block) {
        var speed = p.getAttribute(Attribute.BLOCK_BREAK_SPEED);
        AttributeModifier current = speed.getModifier(speedKey);
        double amount = 0;
        double seconds = plugin.getConfig().getDouble("protection.mine-seconds");
        if (seconds > 0 && plugin.phase.isActive() && block != null && block.getType().getHardness() > 0
                && (foreign(p, block.getLocation()) != null || plugin.raids.inFinalStand(p.getUniqueId()))) {
            double normal = block.getBreakSpeed(p) / (current == null ? 1 : 1 + current.getAmount());
            double wanted = 1.0 / (seconds * 20);
            if (normal > 0) amount = wanted / normal - 1;
        }
        if (current != null && Math.abs(current.getAmount() - amount) < 0.0001) return;
        if (current != null) speed.removeModifier(speedKey);
        if (amount != 0)
            speed.addTransientModifier(new AttributeModifier(speedKey, amount, AttributeModifier.Operation.MULTIPLY_SCALAR_1));
    }

    /** Applied while looking at a block, so fast tools cannot instantly break it first. */
    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        p.getScheduler().runAtFixedRate(plugin, t -> updateSpeed(p, p.getTargetBlockExact(6)), null, 1L, 2L);
    }

    @EventHandler
    public void onStartMining(BlockDamageEvent e) {
        updateSpeed(e.getPlayer(), e.getBlock());
    }
}

package dev.anarchyphase;

import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.*;
import org.bukkit.entity.minecart.ExplosiveMinecart;
import org.bukkit.event.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.ItemStack;
import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

final class CombatListener implements Listener {
    private record Dummy(Villager entity, ItemStack[] items, double startHealth) {}

    private final AnarchyPhasePlugin plugin;
    private final Map<UUID, Long> tagged = new ConcurrentHashMap<>();
    private final Map<UUID, Dummy> dummies = new ConcurrentHashMap<>();
    private final Set<String> killed = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Double> pendingDamage = new ConcurrentHashMap<>();
    private final File file;

    CombatListener(AnarchyPhasePlugin plugin) {
        this.plugin = plugin;
        file = new File(plugin.getDataFolder(), "combat.yml");
        var saved = YamlConfiguration.loadConfiguration(file);
        killed.addAll(saved.getStringList("killed"));
        var damage = saved.getConfigurationSection("damage");
        if (damage != null) for (String id : damage.getKeys(false)) pendingDamage.put(UUID.fromString(id), damage.getDouble(id));
    }

    boolean isTagged(Player p) {
        return tagged.getOrDefault(p.getUniqueId(), 0L) > System.currentTimeMillis();
    }

    private synchronized void saveKilled() {
        var y = new YamlConfiguration();
        y.set("killed", new ArrayList<>(killed));
        pendingDamage.forEach((id, d) -> y.set("damage." + id, d));
        try { y.save(file); } catch (IOException e) { plugin.getLogger().severe(e.getMessage()); }
    }

    boolean isDummy(Entity entity) {
        return dummies.values().stream().anyMatch(d -> d.entity().equals(entity));
    }

    private void storeDamage(UUID id, Dummy d) {
        double taken = d.startHealth() - d.entity().getHealth();
        if (taken > 0) pendingDamage.merge(id, taken, Double::sum);
    }

    void shutdown() {
        // NPCs are not persistent, so keep the damage they took.
        dummies.forEach((id, d) -> {
            try { storeDamage(id, d); } catch (RuntimeException e) { plugin.getLogger().warning(e.getMessage()); }
        });
        dummies.clear();
        saveKilled();
    }

    private void tag(Player p) {
        if (!isTagged(p)) plugin.send(p, "tagged");
        tagged.put(p.getUniqueId(), System.currentTimeMillis() + plugin.getConfig().getInt("combat.tag-seconds") * 1000L);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent e) {
        var c = plugin.getConfig();
        Entity damager = e instanceof EntityDamageByEntityEvent by ? by.getDamager() : null;
        if (e.getEntity() instanceof Player) {
            if (damager instanceof EnderCrystal) e.setDamage(e.getDamage() * c.getDouble("pvp.crystal-damage-multiplier"));
            if (e.getCause() == EntityDamageEvent.DamageCause.BLOCK_EXPLOSION)
                e.setDamage(e.getDamage() * c.getDouble("pvp.anchor-damage-multiplier"));
            double tnt = c.getDouble("pvp.max-tnt-minecart-damage");
            if (damager instanceof ExplosiveMinecart && tnt > 0) e.setDamage(Math.min(e.getDamage(), tnt));
        }
        Player attacker = damager instanceof Player p ? p
                : damager instanceof Projectile pr && pr.getShooter() instanceof Player s ? s : null;
        if (attacker == null || attacker == e.getEntity()) return;
        String weapon = attacker.getInventory().getItemInMainHand().getType().name();
        if (isDummy(e.getEntity()) && weapon.equals("MACE") && c.getBoolean("pvp.disable-mace")) { e.setCancelled(true); return; }
        if (e.getEntity() instanceof Player victim) {
            if (weapon.equals("MACE") && c.getBoolean("pvp.disable-mace")) { e.setCancelled(true); return; }
            double spear = c.getDouble("pvp.max-spear-damage");
            if (weapon.endsWith("_SPEAR") && spear > 0) e.setDamage(Math.min(e.getDamage(), spear));
            tag(victim);
            tag(attacker);
            plugin.raids.interrupt(victim.getUniqueId());
        }
    }

    @EventHandler
    public void onResurrect(EntityResurrectEvent e) {
        if (e.getEntity() instanceof Player && plugin.getConfig().getBoolean("pvp.disable-totems")) e.setCancelled(true);
    }

    @EventHandler
    public void onGlide(EntityToggleGlideEvent e) {
        if (e.isGliding() && plugin.getConfig().getBoolean("pvp.disable-elytra")) e.setCancelled(true);
    }

    @EventHandler
    public void onRiptide(PlayerRiptideEvent e) {
        Player p = e.getPlayer();
        if (isTagged(p) || p.getLocation().getY() > p.getWorld().getSeaLevel())
            p.setCooldown(Material.TRIDENT, plugin.getConfig().getInt("pvp.riptide-cooldown-seconds") * 20);
    }

    @EventHandler(ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        if (!isTagged(e.getPlayer())) return;
        String cmd = e.getMessage().substring(1).split(" ")[0].toLowerCase(Locale.ROOT);
        cmd = cmd.substring(cmd.indexOf(':') + 1);
        if (plugin.getConfig().getStringList("combat.blocked-commands").contains(cmd)) {
            e.setCancelled(true);
            plugin.send(e.getPlayer(), "combat");
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        int seconds = plugin.getConfig().getInt("combat.npc-seconds");
        if (!isTagged(p) || p.isDead() || seconds <= 0
                || e.getReason() == PlayerQuitEvent.QuitReason.KICKED) return;
        Location l = p.getLocation();
        Villager v = l.getWorld().spawn(l, Villager.class, npc -> {
            npc.customName(net.kyori.adventure.text.Component.text(p.getName()));
            npc.setCustomNameVisible(true);
            npc.setAI(false);
            npc.setPersistent(false);
            var maxHealth = npc.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
            maxHealth.setBaseValue(Math.max(maxHealth.getBaseValue(), p.getHealth()));
            npc.setHealth(p.getHealth());
            // Same armor as the player, so the damage matches.
            npc.getEquipment().setArmorContents(p.getInventory().getArmorContents());
        });
        l.getChunk().addPluginChunkTicket(plugin);
        ItemStack[] items = Arrays.stream(p.getInventory().getContents())
                .map(i -> i == null ? null : i.clone()).toArray(ItemStack[]::new);
        dummies.put(p.getUniqueId(), new Dummy(v, items, p.getHealth()));
        v.getScheduler().runDelayed(plugin, t -> remove(p.getUniqueId()), null, seconds * 20L);
    }

    private void remove(UUID id) {
        Dummy d = dummies.remove(id);
        if (d == null) return;
        storeDamage(id, d);
        saveKilled();
        d.entity().getLocation().getChunk().removePluginChunkTicket(plugin);
        d.entity().remove();
    }

    @EventHandler
    public void onDeath(EntityDeathEvent e) {
        for (var entry : dummies.entrySet()) {
            if (!entry.getValue().entity().equals(e.getEntity())) continue;
            dummies.remove(entry.getKey());
            e.getDrops().clear();
            for (ItemStack item : entry.getValue().items())
                if (item != null && !item.getType().isAir()) e.getDrops().add(item);
            e.getEntity().getLocation().getChunk().removePluginChunkTicket(plugin);
            killed.add(entry.getKey().toString());
            saveKilled();
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        UUID id = p.getUniqueId();
        Dummy d = dummies.get(id);
        if (d != null) d.entity().getScheduler().run(plugin, t -> {
            remove(id);
            p.getScheduler().run(plugin, x -> applyDamage(p), null);
        }, null);
        else applyDamage(p);
        if (killed.remove(id.toString())) {
            p.getInventory().clear();
            p.setHealth(0);
            saveKilled();
        }
    }

    private void applyDamage(Player p) {
        Double damage = pendingDamage.remove(p.getUniqueId());
        if (damage == null || p.isDead()) return;
        p.setHealth(Math.max(0, p.getHealth() - damage));
        saveKilled();
    }

    @EventHandler
    public void onPlayerDeath(PlayerDeathEvent e) {
        tagged.remove(e.getPlayer().getUniqueId());
    }
}

package dev.anarchyphase;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/** Saddle in the middle, eight diamonds around it. Holds one tamed horse. */
final class PortableStable implements Listener {
    private final AnarchyPhasePlugin plugin;
    private final NamespacedKey marker, horseData;

    PortableStable(AnarchyPhasePlugin plugin) {
        this.plugin = plugin;
        marker = new NamespacedKey(plugin, "portable_stable");
        horseData = new NamespacedKey(plugin, "stored_horse");
        if (!plugin.getConfig().getBoolean("portable-stable.enabled")) return;
        ShapedRecipe recipe = new ShapedRecipe(marker, stable(null, null));
        recipe.shape("DDD", "DSD", "DDD");
        recipe.setIngredient('D', Material.DIAMOND);
        recipe.setIngredient('S', Material.SADDLE);
        Bukkit.addRecipe(recipe);
    }

    private ItemStack stable(byte[] horse, String horseName) {
        ItemStack item = new ItemStack(Material.SADDLE);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text("Portable Stable", NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false));
        meta.lore(java.util.List.of(Component.text(horse == null ? "Empty - right-click your horse" : "Contains: " + horseName,
                NamedTextColor.GRAY)));
        meta.setEnchantmentGlintOverride(true);
        meta.getPersistentDataContainer().set(marker, PersistentDataType.BOOLEAN, true);
        if (horse != null) meta.getPersistentDataContainer().set(horseData, PersistentDataType.BYTE_ARRAY, horse);
        item.setItemMeta(meta);
        return item;
    }

    private boolean isStable(ItemStack item) {
        return item != null && item.getType() == Material.SADDLE && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(marker);
    }

    private byte[] stored(ItemStack item) {
        return item.getItemMeta().getPersistentDataContainer().get(horseData, PersistentDataType.BYTE_ARRAY);
    }

    private void store(Player p, AbstractHorse horse, EquipmentSlot hand) {
        if (!(horse instanceof Horse || horse instanceof SkeletonHorse || horse instanceof ZombieHorse)) return;
        if (plugin.combat.isTagged(p)) { plugin.send(p, "combat"); return; }
        if (!horse.isValid() || !horse.isTamed() || horse.getOwner() == null
                || !horse.getOwner().getUniqueId().equals(p.getUniqueId()) || horse.isLeashed()) {
            plugin.send(p, "stable-not-yours");
            return;
        }
        horse.eject();
        @SuppressWarnings("deprecation")
        byte[] data = Bukkit.getUnsafe().serializeEntity(horse);
        String name = horse.customName() == null ? horse.getType().getKey().getKey()
                : net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(horse.customName());
        horse.remove();
        p.getInventory().setItem(hand, stable(data, name));
    }

    @SuppressWarnings("deprecation")
    private void release(Player p, ItemStack item, Location at, EquipmentSlot hand) {
        if (plugin.combat.isTagged(p)) { plugin.send(p, "combat"); return; }
        if (!at.getBlock().isPassable() || !at.clone().add(0, 1, 0).getBlock().isPassable()) {
            plugin.send(p, "stable-no-space");
            return;
        }
        try {
            Entity horse = Bukkit.getUnsafe().deserializeEntity(stored(item), at.getWorld());
            if (horse.spawnAt(at)) p.getInventory().setItem(hand, stable(null, null));
        } catch (IllegalArgumentException e) {
            plugin.getLogger().severe("Could not release a horse: " + e.getMessage());
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onHorse(PlayerInteractEntityEvent e) {
        Player p = e.getPlayer();
        ItemStack item = p.getInventory().getItem(e.getHand());
        if (!isStable(item)) return;
        e.setCancelled(true);
        if (e.getRightClicked() instanceof AbstractHorse horse && stored(item) == null) store(p, horse, e.getHand());
    }

    @EventHandler
    public void onUse(PlayerInteractEvent e) {
        ItemStack item = e.getItem();
        if (e.getHand() == null || !isStable(item)
                || (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK)) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        if (stored(item) == null) {
            if (p.getVehicle() instanceof AbstractHorse horse) store(p, horse, e.getHand());
        } else if (e.getClickedBlock() != null) {
            release(p, item, e.getClickedBlock().getRelative(e.getBlockFace()).getLocation().add(0.5, 0, 0.5), e.getHand());
        }
    }

    /** A stable must not be crafted into another one, that would delete the horse. */
    @EventHandler
    public void onCraft(PrepareItemCraftEvent e) {
        for (ItemStack item : e.getInventory().getMatrix())
            if (isStable(item)) e.getInventory().setResult(null);
    }

    /** No ender chests (horses must stay raidable) and no horse saddle slots. */
    @EventHandler(ignoreCancelled = true)
    public void onClick(InventoryClickEvent e) {
        InventoryType top = e.getView().getTopInventory().getType();
        if (top != InventoryType.ENDER_CHEST && !(e.getView().getTopInventory().getHolder(false) instanceof AbstractHorse)) return;
        boolean filled = false;
        for (ItemStack item : new ItemStack[]{e.getCurrentItem(), e.getCursor(),
                e.getHotbarButton() >= 0 ? e.getWhoClicked().getInventory().getItem(e.getHotbarButton()) : null,
                e.getClick() == ClickType.SWAP_OFFHAND ? e.getWhoClicked().getInventory().getItemInOffHand() : null}) {
            if (!isStable(item)) continue;
            // Taking it out of an ender chest by shift-click or cursor is still fine for empty ones.
            filled |= top != InventoryType.ENDER_CHEST || stored(item) != null;
        }
        if (filled) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getType() == InventoryType.ENDER_CHEST && isStable(e.getOldCursor())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onDispense(BlockDispenseEvent e) {
        if (isStable(e.getItem())) e.setCancelled(true);
    }
}

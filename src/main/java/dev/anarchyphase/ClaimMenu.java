package dev.anarchyphase;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import java.util.*;
import java.util.function.Consumer;

/** /claim menu. All clicks are cancelled; items only move through the code below. */
final class ClaimMenu implements Listener {
    private static final int BACK = 49;
    private static final Region.Role MANAGER = Region.Role.MANAGER, COOWNER = Region.Role.COOWNER;

    private static final class Menu implements InventoryHolder {
        final Map<Integer, Consumer<ClickType>> actions = new HashMap<>();
        Consumer<InventoryClickEvent> bottom;
        Inventory inventory;
        @Override public Inventory getInventory() { return inventory; }
    }

    private final AnarchyPhasePlugin plugin;

    ClaimMenu(AnarchyPhasePlugin plugin) { this.plugin = plugin; }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder(false) instanceof Menu menu)) return;
        e.setCancelled(true);
        if (e.getClick() == ClickType.DOUBLE_CLICK) return;
        if (e.getRawSlot() >= e.getView().getTopInventory().getSize()) {
            if (menu.bottom != null) menu.bottom.accept(e);
        } else {
            var action = menu.actions.get(e.getRawSlot());
            if (action != null) action.accept(e.getClick());
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder(false) instanceof Menu) e.setCancelled(true);
    }

    // ---------- helpers ----------

    private Menu menu(String title) {
        Menu m = new Menu();
        m.inventory = Bukkit.createInventory(m, 54, Component.text(title));
        return m;
    }

    private Component line(String s) {
        return AnarchyPhasePlugin.color(s).decoration(TextDecoration.ITALIC, false);
    }

    private ItemStack icon(Material material, String name, String... lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(line(name));
        meta.lore(Arrays.stream(lore).map(this::line).toList());
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack head(UUID id, String... lore) {
        ItemStack item = icon(Material.PLAYER_HEAD, "&f" + name(id), lore);
        SkullMeta meta = (SkullMeta) item.getItemMeta();
        meta.setOwningPlayer(Bukkit.getOfflinePlayer(id));
        item.setItemMeta(meta);
        return item;
    }

    private String name(UUID id) {
        String name = Bukkit.getOfflinePlayer(id).getName();
        return name == null ? id.toString().substring(0, 8) : name;
    }

    private void button(Menu m, int slot, ItemStack item, Consumer<ClickType> action) {
        m.inventory.setItem(slot, item);
        if (action != null) m.actions.put(slot, action);
    }

    private void open(Player p, Menu m) {
        p.getScheduler().run(plugin, t -> p.openInventory(m.inventory), null);
    }

    private void back(Player p, Menu m, Runnable target) {
        button(m, BACK, icon(Material.ARROW, "&fBack"), c -> target.run());
    }

    /** The region if it still exists and the player still has the needed role, else null. */
    private Region get(Player p, String id, Region.Role min) {
        Region r = plugin.claims.get(id);
        if (r != null && r.atLeast(p.getUniqueId(), min)) return r;
        plugin.send(p, "no-permission");
        p.getScheduler().run(plugin, t -> p.closeInventory(), null);
        return null;
    }

    private boolean locked(Player p) {
        if (!plugin.phase.isActive()) return false;
        plugin.send(p, "locked-in-phase");
        return true;
    }

    private Set<UUID> everyone(Region r) {
        Set<UUID> ids = new LinkedHashSet<>(r.members.keySet());
        r.areas.values().forEach(a -> ids.addAll(a.trusted));
        return ids;
    }

    // ---------- screens ----------

    void regions(Player p) {
        Menu m = menu("Owned/Managed Regions");
        List<Region> mine = plugin.claims.all().stream().filter(r -> r.atLeast(p.getUniqueId(), MANAGER))
                .sorted(Comparator.comparing((Region r) -> r.name)).limit(45).toList();
        for (int i = 0; i < mine.size(); i++) {
            Region r = mine.get(i);
            // Slot 4 is reserved for the book.
            int slot = i < 4 ? i : i + 5;
            button(m, slot, icon(Material.GRASS_BLOCK, "&a" + r.name, info(p, r)), c -> region(p, r.id));
        }
        var config = plugin.getConfig();
        List<String> usage = new ArrayList<>();
        for (String world : config.getStringList("claims.worlds")) {
            long regions = plugin.claims.all().stream().filter(r -> r.owner.equals(p.getUniqueId()) && r.world.equals(world)).count();
            usage.add("&7" + world);
            usage.add("&7Chunks: &f" + plugin.claims.chunkCount(p.getUniqueId(), world) + "/" + config.getInt("claims.max-chunks"));
            usage.add("&7Regions: &f" + regions + "/" + config.getInt("claims.max-regions"));
        }
        button(m, 4, icon(Material.BOOK, "&aUsage", usage.toArray(String[]::new)), null);
        button(m, BACK, icon(Material.BARRIER, "&cClose"), c -> p.getScheduler().run(plugin, t -> p.closeInventory(), null));
        open(p, m);
    }

    private String[] info(Player p, Region r) {
        long coowners = r.members.values().stream().filter(x -> x == COOWNER).count();
        long managers = r.members.values().stream().filter(x -> x == MANAGER).count();
        long trusted = r.members.values().stream().filter(x -> x == Region.Role.TRUSTED).count();
        String[] main = r.mainChunk.split(";");
        return new String[]{"&7Role: &f" + r.role(p.getUniqueId()), "&7Owner: &f" + name(r.owner),
                "&7Chunks: &f" + r.chunks.size(), "&7Co-Owners: &f" + coowners, "&7Managers: &f" + managers,
                "&7Trusted: &f" + trusted, "&7World: &f" + r.world,
                "&7Main chunk: &fX " + (Integer.parseInt(main[1]) * 16 + 8) + " Z " + (Integer.parseInt(main[2]) * 16 + 8)};
    }

    private void region(Player p, String id) {
        Region r = get(p, id, MANAGER);
        if (r == null) return;
        Menu m = menu("Region: " + r.name);
        button(m, 13, icon(Material.GRASS_BLOCK, "&a" + r.name, info(p, r)), null);
        button(m, 28, head(r.owner, "&7Manage trusted players"), c -> members(p, id));
        button(m, 30, icon(Material.GOLDEN_HELMET, "&6Co-Owners & Managers"), c -> roles(p, id));
        button(m, 32, icon(Material.COBBLESTONE, "&fAreas", "&7Areas: &f" + r.areas.size()), c -> areas(p, id));
        button(m, 34, icon(Material.NETHERITE_CHESTPLATE, "&5Raid Protection", raidInfo(r)), c -> raid(p, id));
        if (r.owner.equals(p.getUniqueId()))
            button(m, 53, icon(Material.TNT, "&cDisband region", "&7Shift-click to confirm"), c -> disband(p, id, c));
        back(p, m, () -> regions(p));
        open(p, m);
    }

    private void disband(Player p, String id, ClickType click) {
        Region r = get(p, id, Region.Role.OWNER);
        if (r == null || !click.isShiftClick() || locked(p)) return;
        synchronized (r) {
            give(p, Material.matchMaterial(plugin.getConfig().getString("claims.cost-material", "DIAMOND")),
                    r.chunks.size() * plugin.getConfig().getInt("claims.refund-per-chunk"));
            give(p, Material.DIAMOND, r.vault);
            give(p, Material.NETHERITE_INGOT, r.netherite);
            r.vault = 0;
            r.netherite = 0;
            plugin.claims.disband(r);
        }
        plugin.claims.save();
        regions(p);
    }

    private void members(Player p, String id) {
        Region r = get(p, id, MANAGER);
        if (r == null) return;
        Menu m = menu("Members: " + r.name);
        int slot = 0;
        for (UUID member : everyone(r)) {
            if (slot >= 45) break;
            var role = r.role(member);
            button(m, slot++, head(member, "&7Role: &f" + (role == null ? "areas only" : role), "&aClick to manage"),
                    c -> member(p, id, member));
        }
        button(m, 53, icon(Material.EMERALD, "&aAdd online player"), c -> add(p, id));
        back(p, m, () -> region(p, id));
        open(p, m);
    }

    private void add(Player p, String id) {
        Region r = get(p, id, MANAGER);
        if (r == null) return;
        Menu m = menu("Add player");
        int slot = 0;
        for (Player other : Bukkit.getOnlinePlayers()) {
            UUID target = other.getUniqueId();
            if (slot >= 45 || r.owner.equals(target) || everyone(r).contains(target)) continue;
            button(m, slot++, head(target), c -> member(p, id, target));
        }
        back(p, m, () -> members(p, id));
        open(p, m);
    }

    private ItemStack trustIcon(String name, boolean trusted, int chunks) {
        return icon(trusted ? Material.YELLOW_CONCRETE : Material.PURPLE_CONCRETE, "&f" + name,
                "&7Access: " + (trusted ? "&aTrusted" : "&cNot trusted"), "&7Chunks: &f" + chunks, "&eClick to toggle");
    }

    private void member(Player p, String id, UUID target) {
        Region r = get(p, id, MANAGER);
        if (r == null) return;
        Menu m = menu("Member: " + name(target));
        button(m, 0, trustIcon("Whole region: " + r.name, r.role(target) != null, r.chunks.size()), c -> {
            Region now = get(p, id, MANAGER);
            if (now == null || now.owner.equals(target)) return;
            var role = now.role(target);
            if (role == null) now.members.put(target, Region.Role.TRUSTED);
            else if (role.ordinal() < now.role(p.getUniqueId()).ordinal()) now.members.remove(target);
            else { plugin.send(p, "no-permission"); return; }
            plugin.claims.save();
            member(p, id, target);
        });
        int slot = 1;
        for (String area : new TreeSet<>(r.areas.keySet())) {
            if (slot >= 45) break;
            Region.Area a = r.areas.get(area);
            button(m, slot++, trustIcon(area, a.trusted.contains(target), a.chunks.size()), c -> {
                toggleArea(p, id, area, target);
                member(p, id, target);
            });
        }
        back(p, m, () -> members(p, id));
        open(p, m);
    }

    private void toggleArea(Player p, String id, String area, UUID target) {
        Region r = get(p, id, MANAGER);
        if (r == null || r.owner.equals(target) || locked(p)) return;
        Region.Area a = r.areas.get(area);
        if (a == null) return;
        if (!a.trusted.remove(target)) a.trusted.add(target);
        plugin.claims.save();
    }

    private void roles(Player p, String id) {
        Region r = get(p, id, MANAGER);
        if (r == null) return;
        Menu m = menu("Co-Owners & Managers");
        int slot = 0;
        for (UUID member : r.members.keySet()) {
            if (slot >= 45) break;
            button(m, slot++, head(member, "&7Role: &f" + r.role(member), "&aLeft-click: promote", "&cRight-click: demote"),
                    c -> {
                        Region now = get(p, id, MANAGER);
                        if (now == null) return;
                        var mine = now.role(p.getUniqueId());
                        var theirs = now.members.get(member);
                        if (theirs == null || theirs.ordinal() >= mine.ordinal()) { plugin.send(p, "no-permission"); return; }
                        int next = Math.max(0, Math.min(2, theirs.ordinal() + (c.isRightClick() ? -1 : 1)));
                        if (next >= mine.ordinal()) { plugin.send(p, "no-permission"); return; }
                        now.members.put(member, Region.Role.values()[next]);
                        plugin.claims.save();
                        roles(p, id);
                    });
        }
        back(p, m, () -> region(p, id));
        open(p, m);
    }

    private void areas(Player p, String id) {
        Region r = get(p, id, MANAGER);
        if (r == null) return;
        Menu m = menu("Areas: " + r.name);
        int slot = 0;
        for (String area : new TreeSet<>(r.areas.keySet())) {
            if (slot >= 45) break;
            Region.Area a = r.areas.get(area);
            button(m, slot++, icon(Material.YELLOW_CONCRETE, "&e" + area, "&7Chunks: &f" + a.chunks.size(),
                    "&7Trusted in area: &f" + a.trusted.size(), "&aClick to manage"), c -> area(p, id, area));
        }
        back(p, m, () -> region(p, id));
        open(p, m);
    }

    private void area(Player p, String id, String area) {
        Region r = get(p, id, MANAGER);
        if (r == null) return;
        Region.Area a = r.areas.get(area);
        if (a == null) { areas(p, id); return; }
        Menu m = menu("Area: " + area);
        button(m, 13, icon(Material.PAPER, "&e" + area, "&7Chunks: &f" + a.chunks.size(), "&7Trusted: &f" + a.trusted.size()), null);
        button(m, 29, head(r.owner, "&7Manage who is allowed here"), c -> access(p, id, area));
        button(m, 33, icon(Material.TNT, "&cDisband area", "&7Shift-click to confirm"), c -> {
            Region now = get(p, id, MANAGER);
            if (now == null || !c.isShiftClick() || locked(p)) return;
            now.areas.remove(area);
            plugin.claims.save();
            areas(p, id);
        });
        back(p, m, () -> areas(p, id));
        open(p, m);
    }

    private void access(Player p, String id, String area) {
        Region r = get(p, id, MANAGER);
        if (r == null) return;
        Region.Area a = r.areas.get(area);
        if (a == null) { areas(p, id); return; }
        Menu m = menu("Access: " + area);
        Set<UUID> candidates = everyone(r);
        Bukkit.getOnlinePlayers().forEach(o -> candidates.add(o.getUniqueId()));
        candidates.remove(r.owner);
        int slot = 0;
        for (UUID target : candidates) {
            if (slot >= 45) break;
            boolean trusted = a.trusted.contains(target);
            button(m, slot++, head(target, trusted ? "&aAllowed" : "&cNot allowed", "&eClick to toggle"), c -> {
                toggleArea(p, id, area, target);
                access(p, id, area);
            });
        }
        back(p, m, () -> area(p, id, area));
        open(p, m);
    }

    private String[] raidInfo(Region r) {
        return new String[]{"&7Status: " + (!r.raidProtection ? "&cOff" : plugin.raids.funded(r) ? "&aActive" : "&cNot enough in vault"),
                "&7Required: &f" + plugin.raids.cost(r) + " diamonds",
                "&7Needs at least &f" + plugin.getConfig().getInt("raid-protection.min-chunks") + " chunks",
                "&7Stored Diamonds: &f" + r.vault, "&7Stored Netherite: &f" + r.netherite};
    }

    private void raid(Player p, String id) {
        Region r = get(p, id, MANAGER);
        if (r == null) return;
        Menu m = menu("Raid Protection: " + r.name);
        button(m, 13, icon(Material.NETHERITE_CHESTPLATE, "&5Raid Protection", raidInfo(r)), null);
        button(m, 29, icon(Material.COMPASS, "&fProtection: " + (r.raidProtection ? "&aON" : "&cOFF"),
                "&7Main chunk is where you claimed first", "&eClick to toggle (co-owners)"), c -> {
            Region now = get(p, id, COOWNER);
            if (now == null || locked(p)) return;
            now.raidProtection = !now.raidProtection;
            plugin.claims.save();
            raid(p, id);
        });
        button(m, 31, icon(Material.ENDER_CHEST, "&bRegion Vault", "&7Stored Diamonds: &f" + r.vault,
                "&7Stored Netherite: &f" + r.netherite, "&eClick to open"), c -> vault(p, id));
        back(p, m, () -> region(p, id));
        open(p, m);
    }

    private void vault(Player p, String id) {
        Region r = get(p, id, MANAGER);
        if (r == null) return;
        Menu m = menu("Region Vault: " + r.name);
        String[] help = {"&7Click diamonds or netherite ingots", "&7in your inventory to deposit them.",
                "&7Click here to withdraw (co-owners):", "&7left = up to 64, right = 1"};
        button(m, 20, icon(Material.DIAMOND, "&bDiamonds: &f" + r.vault, help), c -> withdraw(p, id, Material.DIAMOND, c));
        button(m, 24, icon(Material.NETHERITE_INGOT, "&8Netherite: &f" + r.netherite, help),
                c -> withdraw(p, id, Material.NETHERITE_INGOT, c));
        m.bottom = e -> deposit(p, id, e);
        back(p, m, () -> raid(p, id));
        open(p, m);
    }

    private void deposit(Player p, String id, InventoryClickEvent e) {
        ItemStack item = e.getCurrentItem();
        if (item == null || (item.getType() != Material.DIAMOND && item.getType() != Material.NETHERITE_INGOT)) return;
        // Renamed or custom items are not accepted.
        if (!item.isSimilar(new ItemStack(item.getType()))) return;
        Region r = get(p, id, MANAGER);
        if (r == null || locked(p)) return;
        int amount = e.getClick().isRightClick() ? 1 : item.getAmount();
        synchronized (r) {
            if (item.getType() == Material.DIAMOND) r.vault += amount;
            else r.netherite += amount;
            item.setAmount(item.getAmount() - amount);
        }
        plugin.claims.save();
        vault(p, id);
    }

    private void withdraw(Player p, String id, Material material, ClickType click) {
        Region r = get(p, id, COOWNER);
        if (r == null || locked(p)) return;
        synchronized (r) {
            boolean diamond = material == Material.DIAMOND;
            int amount = Math.min(click.isRightClick() ? 1 : 64, diamond ? r.vault : r.netherite);
            if (diamond) r.vault -= amount;
            else r.netherite -= amount;
            give(p, material, amount);
        }
        plugin.claims.save();
        vault(p, id);
    }

    private void give(Player p, Material material, int amount) {
        while (amount > 0) {
            int stack = Math.min(amount, material.getMaxStackSize());
            p.getInventory().addItem(new ItemStack(material, stack)).values()
                    .forEach(i -> p.getWorld().dropItemNaturally(p.getLocation(), i));
            amount -= stack;
        }
    }
}

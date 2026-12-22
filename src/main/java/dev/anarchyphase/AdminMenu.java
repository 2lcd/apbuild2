package dev.anarchyphase;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** /admin: edits every setting of config.yml in a menu. */
final class AdminMenu implements Listener, CommandExecutor {
    private static final class Menu implements InventoryHolder {
        final Map<Integer, Consumer<ClickType>> actions = new HashMap<>();
        Inventory inventory;
        @Override public Inventory getInventory() { return inventory; }
    }

    private final AnarchyPhasePlugin plugin;
    /** Players who are about to type a new value in chat. */
    private final Map<UUID, String> typing = new ConcurrentHashMap<>();

    AdminMenu(AnarchyPhasePlugin plugin) { this.plugin = plugin; }

    private boolean allowed(Player p) { return p.hasPermission("anarchyphase.admin"); }

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (s instanceof Player p && allowed(p)) show(p, "");
        else plugin.send(s, "no-permission");
        return true;
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder(false) instanceof Menu menu)) return;
        e.setCancelled(true);
        if (e.getClick() == ClickType.DOUBLE_CLICK || !(e.getWhoClicked() instanceof Player p) || !allowed(p)) return;
        var action = menu.actions.get(e.getRawSlot());
        if (action != null) action.accept(e.getClick());
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder(false) instanceof Menu) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent e) {
        String path = typing.remove(e.getPlayer().getUniqueId());
        if (path == null) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        String raw = PlainTextComponentSerializer.plainText().serialize(e.message()).trim();
        p.getScheduler().run(plugin, t -> {
            if (!allowed(p)) return;
            if (!raw.equalsIgnoreCase("cancel")) set(p, path, raw);
            show(p, parent(path));
        }, null);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) { typing.remove(e.getPlayer().getUniqueId()); }

    private static String parent(String path) {
        int dot = path.lastIndexOf('.');
        return dot < 0 ? "" : path.substring(0, dot);
    }

    private ItemStack icon(Material material, String name, String... lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text(name, NamedTextColor.YELLOW).decoration(TextDecoration.ITALIC, false));
        // Plain text, so colour codes in messages stay visible.
        meta.lore(Arrays.stream(lore)
                .map(l -> (Component) Component.text(l, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false)).toList());
        item.setItemMeta(meta);
        return item;
    }

    private void button(Menu m, int slot, ItemStack item, Consumer<ClickType> action) {
        m.inventory.setItem(slot, item);
        m.actions.put(slot, action);
    }

    private static List<String> wrap(String text) {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < text.length() && lines.size() < 6; i += 40)
            lines.add(text.substring(i, Math.min(text.length(), i + 40)));
        return lines;
    }

    private void show(Player p, String path) {
        Menu m = new Menu();
        m.inventory = Bukkit.createInventory(m, 54, Component.text(path.isEmpty() ? "Admin" : path));
        var defaults = plugin.getConfig().getDefaults();
        ConfigurationSection section = path.isEmpty() ? defaults : defaults.getConfigurationSection(path);
        int slot = 0;
        for (String key : section.getKeys(false)) {
            if (slot >= 45) break;
            String full = path.isEmpty() ? key : path + "." + key;
            if (defaults.isConfigurationSection(full)) {
                button(m, slot++, icon(Material.CHEST, key, "Click to open"), c -> show(p, full));
                continue;
            }
            Object value = plugin.getConfig().get(full);
            List<String> lore = new ArrayList<>(wrap("Now: " + value));
            Material material;
            if (value instanceof Boolean) {
                material = (Boolean) value ? Material.LIME_DYE : Material.GRAY_DYE;
                lore.add("Click: toggle");
            } else if (value instanceof Number) {
                material = Material.REPEATER;
                lore.add("Left: +1, right: -1 (shift: 10)");
                lore.add("Middle or F: type a value");
            } else {
                material = full.startsWith("phase.schedule.") ? Material.CLOCK : value instanceof List ? Material.BOOK : Material.NAME_TAG;
                lore.add("Click: type a new value");
            }
            lore.add("Drop key (Q): reset to default");
            button(m, slot++, icon(material, key, lore.toArray(String[]::new)), c -> edit(p, full, c));
        }
        if (path.isEmpty()) {
            boolean active = plugin.phase.isActive();
            button(m, 45, icon(Material.RED_DYE, "Start phase now", "Phase is " + (active ? "active" : "inactive")), c -> force(p, true));
            button(m, 46, icon(Material.BARRIER, "Stop phase"), c -> force(p, false));
            button(m, 47, icon(Material.CLOCK, "Follow the schedule"), c -> force(p, null));
            button(m, 53, icon(Material.COMPASS, "Reload config.yml"), c -> {
                plugin.reloadConfig();
                show(p, "");
            });
        } else button(m, 49, icon(Material.ARROW, "Back"), c -> show(p, parent(path)));
        p.getScheduler().run(plugin, t -> p.openInventory(m.inventory), null);
    }

    private void force(Player p, Boolean value) {
        plugin.phase.force(value);
        // The phase switches on the next tick, so reopen a little later.
        p.getScheduler().runDelayed(plugin, t -> show(p, ""), null, 25L);
    }

    private void edit(Player p, String path, ClickType click) {
        Object value = plugin.getConfig().get(path);
        if (click == ClickType.DROP || click == ClickType.CONTROL_DROP) {
            save(path, plugin.getConfig().getDefaults().get(path));
        } else if (value instanceof Boolean b) {
            save(path, !b);
        } else if (value instanceof Number n && (click.isLeftClick() || click.isRightClick())) {
            int step = (click.isRightClick() ? -1 : 1) * (click.isShiftClick() ? 10 : 1);
            // Small decimals such as chances move in tenths.
            double next = value instanceof Double ? Math.round((n.doubleValue() + step * 0.1) * 100) / 100.0 : n.intValue() + step;
            if (next >= 0) set(p, path, value instanceof Double ? String.valueOf(next) : String.valueOf((int) next));
        } else {
            typing.put(p.getUniqueId(), path);
            p.getScheduler().run(plugin, t -> p.closeInventory(), null);
            p.sendMessage(AnarchyPhasePlugin.color("&eType the new value for &f" + path + "&e in chat, or &fcancel&e."));
            if (value instanceof List) p.sendMessage(AnarchyPhasePlugin.color(
                    "&7Separate entries with commas, [] = empty. Times look like 20:00-20:30"));
            return;
        }
        show(p, parent(path));
    }

    private void save(String path, Object value) {
        plugin.getConfig().set(path, value);
        plugin.saveConfig();
    }

    /** Checks the typed text against the type of the default value before saving. */
    private void set(Player p, String path, String raw) {
        Object old = plugin.getConfig().getDefaults().get(path);
        try {
            Object value;
            if (old instanceof List<?> list) {
                List<String> parts = raw.equals("[]") ? List.of()
                        : Arrays.stream(raw.split(",")).map(String::trim).filter(x -> !x.isEmpty()).toList();
                if (path.startsWith("phase.schedule.")) for (String range : parts) {
                    String[] times = range.split("-");
                    if (times.length != 2) throw new IllegalArgumentException();
                    LocalTime.parse(times[0].trim());
                    LocalTime.parse(times[1].trim());
                }
                value = !list.isEmpty() && list.get(0) instanceof Integer ? parts.stream().map(Integer::parseInt).toList() : parts;
            } else if (old instanceof Integer) {
                value = Integer.parseInt(raw);
                if ((Integer) value < 0) throw new IllegalArgumentException();
            } else if (old instanceof Double) {
                value = Double.parseDouble(raw);
                if (!((Double) value >= 0)) throw new IllegalArgumentException();
            } else {
                if (path.equals("phase.timezone")) ZoneId.of(raw);
                if (path.equals("claims.cost-material") && Material.matchMaterial(raw) == null) throw new IllegalArgumentException();
                value = raw;
            }
            save(path, value);
            p.sendMessage(AnarchyPhasePlugin.color("&a" + path + " saved."));
        } catch (RuntimeException e) {
            p.sendMessage(AnarchyPhasePlugin.color("&cInvalid value, nothing changed."));
        }
    }
}

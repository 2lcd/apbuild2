package dev.anarchyphase;

import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;

/** /sell, /order, /service and /trade. Items are exchanged directly between players. */
final class TradeCommand implements CommandExecutor {
    private record Listing(String type, UUID owner, String name, String text) {}

    private final AnarchyPhasePlugin plugin;
    private final File file;
    private final List<Listing> listings = new ArrayList<>();

    TradeCommand(AnarchyPhasePlugin plugin) {
        this.plugin = plugin;
        file = new File(plugin.getDataFolder(), "trades.yml");
        for (Map<?, ?> m : YamlConfiguration.loadConfiguration(file).getMapList("listings"))
            listings.add(new Listing((String) m.get("type"), UUID.fromString((String) m.get("owner")),
                    (String) m.get("name"), (String) m.get("text")));
    }

    private void save() {
        var y = new YamlConfiguration();
        y.set("listings", listings.stream().map(l -> Map.of("type", l.type(), "owner", l.owner().toString(),
                "name", l.name(), "text", l.text())).toList());
        try { y.save(file); } catch (IOException e) { plugin.getLogger().severe("Trades: " + e.getMessage()); }
    }

    private void info(Player p, String text) { p.sendMessage(AnarchyPhasePlugin.color("&7" + text)); }

    @Override
    public synchronized boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (!(s instanceof Player p)) return true;
        switch (cmd.getName()) {
            case "sell", "order" -> item(p, cmd.getName(), a);
            case "service" -> service(p, a);
            default -> view(p, a);
        }
        return true;
    }

    private void item(Player p, String type, String[] a) {
        ItemStack hand = p.getInventory().getItemInMainHand();
        boolean useHand = a.length == 0 || a[0].equalsIgnoreCase("hand");
        if (a.length == 0 && type.equals("order")) { info(p, "/order <item|hand> <amount|shulker> [price] [currency]"); return; }
        String item;
        if (useHand) {
            if (hand.getType().isAir()) { info(p, "Hold an item first."); return; }
            item = describe(hand);
        } else {
            Material m = Material.matchMaterial(a[0]);
            if (m == null || !m.isItem()) { info(p, "Unknown item."); return; }
            item = m.getKey().getKey();
        }
        String amount = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : String.valueOf(hand.getAmount());
        if (a.length == 1 && !useHand) { info(p, "Please add an amount."); return; }
        if (!amount.equals("shulker") && !amount.matches("[1-9]\\d{0,5}")) { info(p, "Invalid amount."); return; }
        String price = price(a, 2);
        if (price == null) { info(p, "Invalid price or currency."); return; }
        add(p, type, amount + "x " + item + " for " + price);
    }

    private void service(Player p, String[] a) {
        if (a.length == 0) { info(p, "/service <service[,service...]> [price|team] [currency]"); return; }
        List<String> known = plugin.getConfig().getStringList("trade.services");
        List<String> chosen = Arrays.stream(a[0].toLowerCase(Locale.ROOT).split(",")).distinct().toList();
        if (!new HashSet<>(known).containsAll(chosen)) { info(p, "Services: " + String.join(", ", known)); return; }
        String price = a.length > 1 && a[1].equalsIgnoreCase("team") ? "looking for a team" : price(a, 1);
        if (price == null) { info(p, "Invalid price or currency."); return; }
        add(p, "service", String.join(", ", chosen) + " - " + price);
    }

    /** null = invalid */
    private String price(String[] a, int index) {
        if (a.length <= index) return "negotiable";
        String currency = a.length > index + 1 ? a[index + 1] : "diamond";
        Material m = Material.matchMaterial(currency);
        if (m == null && currency.equalsIgnoreCase("netherite")) m = Material.NETHERITE_INGOT;
        if (!a[index].matches("[1-9]\\d{0,5}") || m == null) return null;
        return a[index] + " " + m.getKey().getKey();
    }

    private String describe(ItemStack item) {
        var enchants = new HashMap<>(item.getEnchantments());
        if (item.getItemMeta() instanceof EnchantmentStorageMeta stored) enchants.putAll(stored.getStoredEnchants());
        String list = enchants.entrySet().stream().map(e -> e.getKey().getKey().getKey() + " " + e.getValue())
                .sorted().collect(Collectors.joining(", "));
        return item.getType().getKey().getKey() + (list.isEmpty() ? "" : " (" + list + ")");
    }

    private void add(Player p, String type, String text) {
        long own = listings.stream().filter(l -> l.owner().equals(p.getUniqueId())).count();
        if (own >= plugin.getConfig().getInt("trade.max-listings")) { info(p, "Listing limit reached. Use /trade remove."); return; }
        listings.add(new Listing(type, p.getUniqueId(), p.getName(), text));
        save();
        info(p, "Listed: " + text);
    }

    private void view(Player p, String[] a) {
        String mode = a.length == 0 ? "" : a[0].toLowerCase(Locale.ROOT);
        if (mode.equals("remove")) {
            // /trade remove shows your listings, /trade remove <number> deletes one.
            List<Listing> own = listings.stream().filter(l -> l.owner().equals(p.getUniqueId())).toList();
            if (a.length > 1 && a[1].matches("\\d{1,3}")) {
                int i = Integer.parseInt(a[1]) - 1;
                if (i >= 0 && i < own.size()) { listings.remove(own.get(i)); save(); info(p, "Removed."); return; }
            }
            for (int i = 0; i < own.size(); i++) p.sendMessage(Component.text((i + 1) + ". " + own.get(i).text()));
            info(p, "/trade remove <number>");
            return;
        }
        String type = switch (mode) {
            case "selling" -> "sell";
            case "orders" -> "order";
            case "services" -> "service";
            case "search" -> "";
            default -> null;
        };
        if (type == null) { info(p, "/trade selling|orders|services [page], /trade search <text>, /trade remove"); return; }
        String search = mode.equals("search") ? String.join(" ", Arrays.copyOfRange(a, 1, a.length)).toLowerCase(Locale.ROOT) : "";
        int page = !mode.equals("search") && a.length > 1 && a[1].matches("\\d{1,4}") ? Math.max(1, Integer.parseInt(a[1])) : 1;
        List<Listing> hits = listings.stream()
                .filter(l -> (type.isEmpty() || l.type().equals(type)) && l.text().toLowerCase(Locale.ROOT).contains(search)).toList();
        info(p, hits.size() + " listings, page " + page);
        hits.stream().skip((page - 1) * 10L).limit(10)
                .forEach(l -> p.sendMessage(Component.text("[" + l.type() + "] " + l.name() + ": " + l.text())));
    }
}

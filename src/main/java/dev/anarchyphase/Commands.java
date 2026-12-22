package dev.anarchyphase;

import net.kyori.adventure.text.Component;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

final class Commands implements CommandExecutor {
    private final AnarchyPhasePlugin plugin;
    private final TravelListener travel;
    private final Map<UUID, UUID> replies = new ConcurrentHashMap<>();

    Commands(AnarchyPhasePlugin plugin, TravelListener travel) {
        this.plugin = plugin;
        this.travel = travel;
    }

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (cmd.getName().equals("ap")) { admin(s, a); return true; }
        if (!(s instanceof Player p)) return true;
        switch (cmd.getName()) {
            case "claim" -> claim(p, a);
            case "unclaim" -> unclaim(p);
            case "trust", "untrust", "promote", "demote" -> member(p, cmd.getName(), a);
            case "raid" -> {
                if (plugin.combat.isTagged(p)) plugin.send(p, "combat");
                else if (plugin.raids.raiders.remove(p.getUniqueId())) plugin.send(p, "raid-off");
                else if (plugin.phase.isActive()) {
                    plugin.raids.raiders.add(p.getUniqueId());
                    plugin.send(p, "raid-on");
                } else info(p, "You can only raid during AnarchyPhase.");
            }
            case "home" -> travel.home(p);
            case "msg" -> {
                if (a.length < 2) return false;
                message(p, Bukkit.getPlayer(a[0]), String.join(" ", Arrays.copyOfRange(a, 1, a.length)));
            }
            case "r" -> {
                UUID other = replies.get(p.getUniqueId());
                if (a.length > 0) message(p, other == null ? null : Bukkit.getPlayer(other), String.join(" ", a));
            }
            default -> { return false; }
        }
        return true;
    }

    private void info(CommandSender s, String text) {
        s.sendMessage(AnarchyPhasePlugin.color("&7" + text));
    }

    private void message(Player from, Player to, String text) {
        if (to == null) { info(from, "Player not found."); return; }
        from.sendMessage(Component.text("[You -> " + to.getName() + "] " + text));
        to.sendMessage(Component.text("[" + from.getName() + " -> You] " + text));
        replies.put(from.getUniqueId(), to.getUniqueId());
        replies.put(to.getUniqueId(), from.getUniqueId());
    }

    private void admin(CommandSender s, String[] a) {
        if (a.length == 0) {
            info(s, "AnarchyPhase: " + (plugin.phase.isActive() ? "active" : "inactive"));
            return;
        }
        if (!s.hasPermission("anarchyphase.admin")) { plugin.send(s, "no-permission"); return; }
        switch (a[0]) {
            case "reload" -> { plugin.reloadConfig(); info(s, "Config reloaded."); }
            case "phase" -> {
                String mode = a.length > 1 ? a[1] : "auto";
                plugin.phase.force(mode.equals("on") ? Boolean.TRUE : mode.equals("off") ? Boolean.FALSE : null);
                info(s, "Phase mode: " + mode);
            }
            case "set" -> {
                // /ap set <path> <value>; lists use commas, empty list is []
                if (a.length < 3 || !plugin.getConfig().contains(a[1]) || plugin.getConfig().isConfigurationSection(a[1])) {
                    info(s, "Unknown path. Example: /ap set phase.schedule.monday 18:00-19:00,22:00-23:00");
                    return;
                }
                Object old = plugin.getConfig().get(a[1]);
                String raw = String.join(" ", Arrays.copyOfRange(a, 2, a.length));
                Object value;
                try {
                    if (old instanceof List<?> list) {
                        boolean numbers = !list.isEmpty() && list.get(0) instanceof Integer;
                        value = raw.equals("[]") ? List.of() : Arrays.stream(raw.split(",")).map(String::trim)
                                .map(x -> numbers ? (Object) Integer.parseInt(x) : x).toList();
                    } else if (old instanceof Boolean) value = Boolean.parseBoolean(raw);
                    else if (old instanceof Integer) value = Integer.parseInt(raw);
                    else if (old instanceof Double) value = Double.parseDouble(raw);
                    else value = raw;
                } catch (NumberFormatException e) {
                    info(s, "Not a valid number.");
                    return;
                }
                plugin.getConfig().set(a[1], value);
                plugin.saveConfig();
                info(s, a[1] + " = " + value);
            }
            default -> info(s, "/ap [reload | phase on|off|auto | set <path> <value>]");
        }
    }

    private Material money() {
        return Material.matchMaterial(plugin.getConfig().getString("claims.cost-material", "DIAMOND"));
    }

    private boolean pay(Player p, int amount) {
        if (amount <= 0) return true;
        if (!p.getInventory().containsAtLeast(new ItemStack(money()), amount)) {
            plugin.send(p, "no-money", "amount", amount, "material", money().name());
            return false;
        }
        p.getInventory().removeItem(new ItemStack(money(), amount));
        return true;
    }

    private void give(Player p, int amount) {
        while (amount > 0) {
            int stack = Math.min(amount, money().getMaxStackSize());
            p.getInventory().addItem(new ItemStack(money(), stack)).values()
                    .forEach(i -> p.getWorld().dropItemNaturally(p.getLocation(), i));
            amount -= stack;
        }
    }

    private void claim(Player p, String[] a) {
        UUID id = p.getUniqueId();
        boolean locked = plugin.phase.isActive() && plugin.getConfig().getBoolean("claims.block-during-phase", true);
        if (locked && (a.length == 0 || a[0].equals("deposit"))) { plugin.send(p, "locked-in-phase"); return; }
        if (a.length == 0) { tryClaim(p); return; }
        if (a[0].equals("auto")) {
            info(p, "Auto claim " + (plugin.extras.toggleAutoClaim(p) ? "on." : "off."));
            return;
        }
        if (a[0].equals("menu")) { plugin.menu.regions(p); return; }
        Region r = plugin.claims.at(p.getLocation());
        if (r == null || r.role(id) == null) { plugin.send(p, "no-permission"); return; }
        boolean coowner = r.atLeast(id, Region.Role.COOWNER);
        switch (a[0]) {
            case "info" -> info(p, r.name + " | Chunks " + r.chunks.size() + " | Vault " + r.vault
                    + " | Raid Protection " + (r.raidProtection ? "on" : "off") + " (cost " + plugin.raids.cost(r) + ")");
            case "leave" -> { r.members.remove(id); info(p, "You left the region."); }
            case "rename" -> {
                if (!coowner || a.length < 2 || !a[1].matches("[A-Za-z0-9_-]{2,24}")) { plugin.send(p, "no-permission"); return; }
                r.name = a[1];
                info(p, "Renamed.");
            }
            case "mainchunk" -> {
                if (!coowner || plugin.phase.isActive()) { plugin.send(p, "no-permission"); return; }
                r.mainChunk = ClaimManager.key(p.getLocation());
                info(p, "Main chunk set.");
            }
            case "protection" -> {
                if (!coowner || plugin.phase.isActive()) { plugin.send(p, "no-permission"); return; }
                r.raidProtection = !r.raidProtection;
                info(p, "Raid Protection " + (r.raidProtection ? "on" : "off"));
            }
            case "deposit", "withdraw" -> {
                boolean in = a[0].equals("deposit");
                int n = 0;
                try { if (a.length > 1) n = Integer.parseInt(a[1]); } catch (NumberFormatException ignored) { }
                if (n <= 0 || !r.atLeast(id, in ? Region.Role.MANAGER : Region.Role.COOWNER)
                        || (!in && (plugin.phase.isActive() || n > r.vault))) { plugin.send(p, "no-permission"); return; }
                if (in) { if (!pay(p, n)) return; r.vault += n; }
                else { r.vault -= n; give(p, n); }
                info(p, "Vault: " + r.vault);
            }
            default -> info(p, "/claim [auto|menu|info|rename|leave|mainchunk|protection|deposit|withdraw]");
        }
        plugin.claims.save();
    }

    /** Claims the chunk the player stands in. */
    boolean tryClaim(Player p) {
        if (plugin.phase.isActive() && plugin.getConfig().getBoolean("claims.block-during-phase", true)) {
            plugin.send(p, "locked-in-phase");
            return false;
        }
        String problem = plugin.claims.check(p.getUniqueId(), p.getLocation());
        if (problem != null) { plugin.send(p, problem); return false; }
        if (!pay(p, plugin.getConfig().getInt("claims.cost-per-chunk"))) return false;
        Region r = plugin.claims.claim(p.getUniqueId(), p.getLocation());
        plugin.claims.save();
        plugin.send(p, "claimed", "region", r.name);
        return true;
    }

    private void unclaim(Player p) {
        Region r = plugin.claims.at(p.getLocation());
        if (r == null || !r.owner.equals(p.getUniqueId()) || plugin.phase.isActive()) { plugin.send(p, "no-permission"); return; }
        if (r.chunks.size() == 1) {
            give(p, r.vault);
            if (r.netherite > 0) p.getInventory().addItem(new ItemStack(Material.NETHERITE_INGOT, r.netherite)).values()
                    .forEach(i -> p.getWorld().dropItemNaturally(p.getLocation(), i));
            r.vault = 0;
            r.netherite = 0;
        }
        plugin.claims.unclaim(r, ClaimManager.key(p.getLocation()));
        give(p, plugin.getConfig().getInt("claims.refund-per-chunk"));
        plugin.claims.save();
        plugin.send(p, "unclaimed");
    }

    private void member(Player p, String action, String[] a) {
        Region r = plugin.claims.at(p.getLocation());
        if (a.length < 1 || r == null || !r.atLeast(p.getUniqueId(), Region.Role.MANAGER)) { plugin.send(p, "no-permission"); return; }
        OfflinePlayer target = Bukkit.getOfflinePlayerIfCached(a[0]);
        if (target == null || r.owner.equals(target.getUniqueId())) { info(p, "Player not found."); return; }
        Region.Role mine = r.role(p.getUniqueId()), theirs = r.role(target.getUniqueId());
        if (theirs != null && theirs.ordinal() >= mine.ordinal()) { plugin.send(p, "no-permission"); return; }
        Region.Role next = switch (action) {
            case "trust" -> theirs == null ? Region.Role.TRUSTED : theirs;
            case "promote" -> theirs == null ? null : Region.Role.values()[Math.min(theirs.ordinal() + 1, 2)];
            case "demote" -> theirs == null ? null : Region.Role.values()[Math.max(theirs.ordinal() - 1, 0)];
            default -> null;
        };
        if (action.equals("untrust")) r.members.remove(target.getUniqueId());
        else if (next == null || next.ordinal() >= mine.ordinal()) { plugin.send(p, "no-permission"); return; }
        else r.members.put(target.getUniqueId(), next);
        plugin.claims.save();
        info(p, a[0] + ": " + (r.role(target.getUniqueId()) == null ? "removed" : r.role(target.getUniqueId())));
    }
}

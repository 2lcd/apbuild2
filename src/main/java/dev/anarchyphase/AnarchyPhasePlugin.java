package dev.anarchyphase;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

public final class AnarchyPhasePlugin extends JavaPlugin {
    PhaseManager phase;
    ClaimManager claims;
    CombatListener combat;
    RaidManager raids;
    RaidLog log;
    ClaimMenu menu;
    DiscordAlerts discord;
    Extras extras;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        phase = new PhaseManager(this);
        claims = new ClaimManager(this);
        claims.load();
        combat = new CombatListener(this);
        raids = new RaidManager(this);
        log = new RaidLog(this);
        menu = new ClaimMenu(this);
        getServer().getPluginManager().registerEvents(menu, this);
        TravelListener travel = new TravelListener(this);
        Commands commands = new Commands(this, travel);
        for (var listener : new org.bukkit.event.Listener[]{combat, travel, new ProtectionListener(this), new ChatListener(this)})
            getServer().getPluginManager().registerEvents(listener, this);
        for (String name : getDescription().getCommands().keySet()) getCommand(name).setExecutor(commands);
        TradeCommand trade = new TradeCommand(this);
        for (String name : new String[]{"trade", "sell", "order", "service"}) getCommand(name).setExecutor(trade);
        getCommand("area").setExecutor(new AreaCommand(this));
        getCommand("raidlog").setExecutor(log);
        AdminMenu admin = new AdminMenu(this);
        getServer().getPluginManager().registerEvents(admin, this);
        getCommand("admin").setExecutor(admin);
        discord = new DiscordAlerts(this);
        getCommand("discord").setExecutor(discord);
        extras = new Extras(this, commands);
        getServer().getPluginManager().registerEvents(extras, this);
        for (String name : new String[]{"region", "accept", "deny", "borders"}) getCommand(name).setExecutor(extras);
        getServer().getPluginManager().registerEvents(new PortableStable(this), this);
        getServer().getGlobalRegionScheduler().runAtFixedRate(this, t -> {
            phase.tick();
            raids.tick();
        }, 20L, 20L);
        getServer().getGlobalRegionScheduler().runAtFixedRate(this, t -> {
            claims.expire();
            claims.save();
        }, 1200L, 1200L);
    }

    @Override
    public void onDisable() {
        if (combat != null) combat.shutdown();
        if (claims != null) claims.save();
        if (log != null) log.shutdown();
    }

    /** Message from config.yml; placeholders as pairs: "name", value, ... */
    Component text(String key, Object... vars) {
        String s = getConfig().getString("messages." + key, key);
        for (int i = 0; i + 1 < vars.length; i += 2) s = s.replace("{" + vars[i] + "}", String.valueOf(vars[i + 1]));
        return color(getConfig().getString("messages.prefix", "") + s);
    }

    static Component color(String s) {
        return LegacyComponentSerializer.legacyAmpersand().deserialize(s);
    }

    void send(CommandSender to, String key, Object... vars) {
        to.sendMessage(text(key, vars));
    }
}

package dev.anarchyphase;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/** Private raid alerts through a Discord bot. The token lives in discord-token.txt, never in config.yml. */
final class DiscordAlerts implements CommandExecutor {
    private record Pending(String discordId, String code, long expires, int tries) {}

    private final AnarchyPhasePlugin plugin;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final Map<UUID, String> links = new ConcurrentHashMap<>();
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();
    private final Map<UUID, Long> codeSent = new ConcurrentHashMap<>();
    private final Map<String, Long> alerted = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final File file;
    private final String token;

    DiscordAlerts(AnarchyPhasePlugin plugin) {
        this.plugin = plugin;
        file = new File(plugin.getDataFolder(), "discord-links.yml");
        var saved = YamlConfiguration.loadConfiguration(file);
        for (String id : saved.getKeys(false)) links.put(UUID.fromString(id), saved.getString(id));
        String read = "";
        try {
            Path path = plugin.getDataFolder().toPath().resolve("discord-token.txt");
            Files.createDirectories(path.getParent());
            if (!Files.exists(path)) Files.createFile(path);
            read = Files.readString(path).trim();
        } catch (IOException e) {
            plugin.getLogger().warning("Discord token: " + e.getMessage());
        }
        token = read;
    }

    private synchronized void save() {
        var y = new YamlConfiguration();
        links.forEach((id, discord) -> y.set(id.toString(), discord));
        try { y.save(file); } catch (IOException e) { plugin.getLogger().severe("Discord links: " + e.getMessage()); }
    }

    private void info(CommandSender s, String text) { s.sendMessage(AnarchyPhasePlugin.color("&7" + text)); }

    /** /discord link <user id> | verify <code> | unlink */
    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (!(s instanceof Player p)) return true;
        UUID id = p.getUniqueId();
        String action = a.length == 0 ? "" : a[0].toLowerCase(Locale.ROOT);
        if (token.isEmpty()) { info(p, "Discord alerts are not set up on this server."); return true; }
        if (action.equals("link") && a.length == 2 && a[1].matches("\\d{17,20}")) {
            if (codeSent.getOrDefault(id, 0L) > System.currentTimeMillis()) { info(p, "Please wait a minute."); return true; }
            codeSent.put(id, System.currentTimeMillis() + 60_000);
            String code = String.format("%06d", random.nextInt(1_000_000));
            pending.put(id, new Pending(a[1], code, System.currentTimeMillis() + 300_000, 0));
            dm(a[1], "Minecraft player " + p.getName() + " wants to link this account. Code: " + code
                    + "\nIf this wasn't you, ignore this message.").thenAccept(ok -> p.getScheduler().run(plugin,
                    t -> info(p, ok ? "Check your Discord DMs, then use /discord verify <code>."
                            : "Could not DM you. Share a server with the bot and allow direct messages."), null));
        } else if (action.equals("verify") && a.length == 2) {
            Pending wait = pending.remove(id);
            if (wait == null || wait.expires() < System.currentTimeMillis()) info(p, "No valid code. Use /discord link again.");
            else if (wait.code().equals(a[1])) {
                links.put(id, wait.discordId());
                save();
                info(p, "Discord linked. Raid alerts will arrive as DMs.");
            } else {
                if (wait.tries() < 2) pending.put(id, new Pending(wait.discordId(), wait.code(), wait.expires(), wait.tries() + 1));
                info(p, "Wrong code.");
            }
        } else if (action.equals("unlink")) {
            links.remove(id);
            save();
            info(p, "Discord unlinked.");
        } else info(p, "/discord link <your Discord user ID>, /discord verify <code>, /discord unlink");
        return true;
    }

    /** Alerts every linked member of the region, online or not. */
    void alert(Region r) {
        if (token.isEmpty()) return;
        long now = System.currentTimeMillis();
        long cooldown = plugin.getConfig().getInt("discord.alert-cooldown-seconds") * 1000L;
        Set<UUID> members = new HashSet<>(r.members.keySet());
        members.add(r.owner);
        r.areas.values().forEach(a -> members.addAll(a.trusted));
        String message = plugin.getConfig().getString("discord.message", "Raid alert in {region}!").replace("{region}", r.name);
        for (UUID member : members) {
            String discordId = links.get(member);
            String key = member + ":" + r.id;
            if (discordId == null || now - alerted.getOrDefault(key, 0L) < cooldown) continue;
            alerted.put(key, now);
            dm(discordId, message);
        }
    }

    private CompletableFuture<Boolean> dm(String userId, String text) {
        JsonObject open = new JsonObject();
        open.addProperty("recipient_id", userId);
        return post("/users/@me/channels", open).thenCompose(response -> {
            if (response.statusCode() != 200) return CompletableFuture.completedFuture(response);
            String channel = JsonParser.parseString(response.body()).getAsJsonObject().get("id").getAsString();
            JsonObject message = new JsonObject();
            message.addProperty("content", text);
            return post("/channels/" + channel + "/messages", message);
        }).thenApply(response -> {
            if (response.statusCode() == 200) return true;
            plugin.getLogger().warning("Discord DM failed with status " + response.statusCode());
            return false;
        }).exceptionally(e -> {
            plugin.getLogger().warning("Discord DM failed: " + e.getMessage());
            return false;
        });
    }

    private CompletableFuture<HttpResponse<String>> post(String path, JsonObject body) {
        HttpRequest request = HttpRequest.newBuilder(URI.create("https://discord.com/api/v10" + path))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bot " + token)
                .header("Content-Type", "application/json")
                .header("User-Agent", "DiscordBot (https://github.com/PaperMC/Paper, 1.0)")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
        return http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
    }
}

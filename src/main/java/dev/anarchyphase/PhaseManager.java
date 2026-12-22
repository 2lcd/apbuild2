package dev.anarchyphase;

import org.bukkit.Bukkit;
import java.time.*;
import java.util.Locale;

final class PhaseManager {
    private final AnarchyPhasePlugin plugin;
    private volatile Boolean forced;
    private volatile boolean active;
    private long lastWarnedMinute = -1;

    PhaseManager(AnarchyPhasePlugin plugin) {
        this.plugin = plugin;
        active = scheduled(now());
    }

    boolean isActive() { return active; }

    void force(Boolean value) { forced = value; }

    private ZonedDateTime now() {
        return ZonedDateTime.now(ZoneId.of(plugin.getConfig().getString("phase.timezone", "Europe/Berlin")));
    }

    private boolean scheduled(ZonedDateTime time) {
        LocalTime t = time.toLocalTime();
        return matches(time.getDayOfWeek(), t, false) || matches(time.getDayOfWeek().minus(1), t, true);
    }

    private boolean matches(DayOfWeek day, LocalTime t, boolean fromYesterday) {
        for (String range : plugin.getConfig().getStringList("phase.schedule." + day.name().toLowerCase(Locale.ROOT))) {
            try {
                String[] p = range.split("-");
                LocalTime start = LocalTime.parse(p[0].trim()), end = LocalTime.parse(p[1].trim());
                boolean overnight = end.isBefore(start);
                if (fromYesterday) {
                    if (overnight && t.isBefore(end)) return true;
                } else if (!t.isBefore(start) && (overnight || t.isBefore(end))) return true;
            } catch (RuntimeException e) {
                plugin.getLogger().warning("Invalid time window: " + range);
            }
        }
        return false;
    }

    void tick() {
        ZonedDateTime now = now();
        boolean next = forced != null ? forced : scheduled(now);
        if (next != active) {
            active = next;
            if (!next) plugin.raids.reset();
            Bukkit.broadcast(plugin.text(next ? "phase-start" : "phase-end"));
        }
        long minute = now.toEpochSecond() / 60;
        if (!active && forced == null && minute != lastWarnedMinute) {
            lastWarnedMinute = minute;
            for (int m : plugin.getConfig().getIntegerList("phase.warn-minutes-before"))
                if (scheduled(now.plusMinutes(m)) && !scheduled(now.plusMinutes(m - 1)))
                    Bukkit.broadcast(plugin.text("phase-warn", "minutes", m));
        }
    }
}

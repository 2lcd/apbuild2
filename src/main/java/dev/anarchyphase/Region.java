package dev.anarchyphase;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

final class Region {
    enum Role { TRUSTED, MANAGER, COOWNER, OWNER }

    static final class Area {
        final Set<String> chunks = ConcurrentHashMap.newKeySet();
        final Set<UUID> trusted = ConcurrentHashMap.newKeySet();
    }

    final Map<String, Area> areas = new ConcurrentHashMap<>();
    final String id, world;
    volatile UUID owner;
    volatile String name, mainChunk;
    volatile boolean raidProtection;
    volatile int vault, netherite;
    volatile long ownerSeen = System.currentTimeMillis();
    final Set<String> chunks = ConcurrentHashMap.newKeySet();
    final Map<UUID, Role> members = new ConcurrentHashMap<>();

    Region(String id, String world, UUID owner, String name) {
        this.id = id;
        this.world = world;
        this.owner = owner;
        this.name = name;
    }

    Role role(UUID player) {
        return owner.equals(player) ? Role.OWNER : members.get(player);
    }

    /** Region role or trust in any area: such players are never attackers. */
    boolean belongs(UUID player) {
        return role(player) != null || areas.values().stream().anyMatch(a -> a.trusted.contains(player));
    }

    /** In area chunks plain trust is not enough; managers and up may go everywhere. */
    boolean access(UUID player, String chunk) {
        if (atLeast(player, Role.MANAGER)) return true;
        boolean inArea = false;
        for (Area a : areas.values()) {
            if (!a.chunks.contains(chunk)) continue;
            if (a.trusted.contains(player)) return true;
            inArea = true;
        }
        return !inArea && role(player) != null;
    }

    boolean atLeast(UUID player, Role min) {
        Role r = role(player);
        return r != null && r.ordinal() >= min.ordinal();
    }
}

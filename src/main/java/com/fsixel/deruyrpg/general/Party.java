package com.fsixel.deruyrpg.general;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.*;

/** 파티 한 팀. 첫 멤버 = 파티장. */
final class Party {
    final int id;
    UUID leader;
    final LinkedHashSet<UUID> members = new LinkedHashSet<>();
    final Set<UUID> ready = new HashSet<>();
    /** 초대받은 사람 → 만료 시각 */
    final Map<UUID, Long> invites = new HashMap<>();
    /** 접속 끊긴 시각 */
    final Map<UUID, Long> offlineSince = new HashMap<>();

    Party(int id, UUID leader) {
        this.id = id;
        this.leader = leader;
        members.add(leader);
    }

    void broadcast(Component msg) {
        for (UUID u : members) {
            Player p = Bukkit.getPlayer(u);
            if (p != null) p.sendMessage(msg);
        }
    }

    void clearReady() {
        ready.clear();
    }

    String name(UUID u) {
        String n = Bukkit.getOfflinePlayer(u).getName();
        return n != null ? n : u.toString().substring(0, 8);
    }
}

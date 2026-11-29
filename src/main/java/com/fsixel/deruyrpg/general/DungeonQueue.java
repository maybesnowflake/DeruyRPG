package com.fsixel.deruyrpg.general;

import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.Nullable;

import java.util.*;

/**
 * 던전 대기열: 동시 던전 상한(general.yml dungeon.max-concurrent)을 넘으면 순서대로 대기.
 * 1초마다 빈 자리가 있으면 맨 앞 파티를 보냄. 보내기 직전에 조건(접속·허브·준비)을 다시 확인.
 */
final class DungeonQueue {

    record Ticket(int partyId, String chapterId, long since) {
    }

    private final General g;
    private final DungeonTransport transport;
    private final Deque<Ticket> queue = new ArrayDeque<>();
    private final BukkitTask task;

    DungeonQueue(General g, DungeonTransport transport) {
        this.g = g;
        this.transport = transport;
        this.task = Bukkit.getScheduler().runTaskTimer(g.plugin, this::tick, 20, 20);
    }

    void shutdown() {
        task.cancel();
        queue.clear();
    }

    @Nullable Ticket ticketOf(int partyId) {
        for (Ticket t : queue) if (t.partyId() == partyId) return t;
        return null;
    }

    int position(int partyId) {
        int i = 1;
        for (Ticket t : queue) {
            if (t.partyId() == partyId) return i;
            i++;
        }
        return -1;
    }

    /** @return 실패 사유 또는 null */
    @Nullable String enqueue(Party party, String chapterId) {
        if (ticketOf(party.id) != null) return "이미 대기열에 있습니다";
        queue.add(new Ticket(party.id, chapterId, System.currentTimeMillis()));
        int pos = position(party.id);
        int max = Math.max(1, g.cfg.getInt("dungeon.max-concurrent", 2));
        if (transport.activeRuns() >= max || pos > 1) {
            party.broadcast(General.msg("[던전] 대기열 " + pos + "번째 — 자리가 나면 자동으로 입장합니다 (/party cancel 로 취소)", NamedTextColor.YELLOW));
        }
        tick();
        return null;
    }

    void cancel(int partyId) {
        queue.removeIf(t -> t.partyId() == partyId);
    }

    private void tick() {
        int max = Math.max(1, g.cfg.getInt("dungeon.max-concurrent", 2));
        while (!queue.isEmpty() && transport.activeRuns() < max) {
            Ticket t = queue.poll();
            Party party = g.parties.byId(t.partyId());
            if (party == null) continue;
            String why = g.parties.checkReady(party, true); // 전송 직전 재확인 (접속·허브·준비)
            if (why != null) {
                party.broadcast(General.msg("[던전] 입장 취소: " + why, NamedTextColor.RED));
                continue;
            }
            String err = transport.send(t.chapterId(), new ArrayList<>(party.members));
            if (err != null) {
                party.broadcast(General.msg("[던전] 입장 실패: " + err, NamedTextColor.RED));
            } else {
                party.clearReady();
            }
            notifyPositions();
        }
    }

    private void notifyPositions() {
        int i = 1;
        for (Ticket t : queue) {
            Party p = g.parties.byId(t.partyId());
            if (p != null) {
                for (UUID u : p.members) {
                    Player pl = Bukkit.getPlayer(u);
                    if (pl != null) pl.sendActionBar(General.msg("던전 대기열 " + i + "번째", NamedTextColor.YELLOW));
                }
            }
            i++;
        }
    }
}

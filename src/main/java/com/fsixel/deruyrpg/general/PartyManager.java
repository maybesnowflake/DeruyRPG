package com.fsixel.deruyrpg.general;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;

/**
 * 파티: /party create · invite · accept · deny · leave · kick · promote · disband · ready · dungeon · cancel · info, /pc 파티 채팅.
 * 던전 신청: 파티장만, 전원 접속·허브·준비 완료. 혼자면 파티 자동 생성.
 */
final class PartyManager implements Listener, CommandExecutor, TabCompleter {

    private final General g;
    private final Map<Integer, Party> parties = new HashMap<>();
    private final Map<UUID, Party> byMember = new HashMap<>();
    private int nextId = 1;

    PartyManager(General g) {
        this.g = g;
        Bukkit.getScheduler().runTaskTimer(g.plugin, this::sweep, 200, 200);
    }

    @Nullable Party byId(int id) {
        return parties.get(id);
    }

    @Nullable Party of(UUID u) {
        return byMember.get(u);
    }

    private int maxSize() {
        return Math.max(1, Math.min(6, g.cfg.getInt("party.max-size", 6)));
    }

    private Party create(Player leader) {
        Party p = new Party(nextId++, leader.getUniqueId());
        parties.put(p.id, p);
        byMember.put(leader.getUniqueId(), p);
        return p;
    }

    private void join(Party party, Player p) {
        party.members.add(p.getUniqueId());
        party.invites.remove(p.getUniqueId());
        byMember.put(p.getUniqueId(), party);
        memberChanged(party);
        party.broadcast(General.msg("[파티] " + p.getName() + " 참가 (" + party.members.size() + "/" + maxSize() + ")", NamedTextColor.AQUA));
    }

    private void remove(Party party, UUID u, String why) {
        if (!party.members.remove(u)) return;
        byMember.remove(u);
        party.ready.remove(u);
        party.offlineSince.remove(u);
        Player p = Bukkit.getPlayer(u);
        if (p != null) p.sendMessage(General.msg("[파티] 파티에서 나왔습니다" + (why.isEmpty() ? "" : " (" + why + ")"), NamedTextColor.GRAY));
        if (party.members.isEmpty()) {
            disband(party, null);
            return;
        }
        if (party.leader.equals(u)) {
            party.leader = party.members.iterator().next();
            party.broadcast(General.msg("[파티] 새 파티장: " + party.name(party.leader), NamedTextColor.AQUA));
        }
        party.broadcast(General.msg("[파티] " + party.name(u) + " 나감" + (why.isEmpty() ? "" : " (" + why + ")"), NamedTextColor.GRAY));
        memberChanged(party);
    }

    private void disband(Party party, @Nullable String msg) {
        if (msg != null) party.broadcast(General.msg("[파티] " + msg, NamedTextColor.GRAY));
        for (UUID u : party.members) byMember.remove(u);
        parties.remove(party.id);
        g.queue.cancel(party.id);
    }

    /** 인원이 바뀌면 준비·대기열 초기화 (확인 안 된 사람이 끌려가지 않게). */
    private void memberChanged(Party party) {
        party.clearReady();
        if (g.queue.ticketOf(party.id) != null) {
            g.queue.cancel(party.id);
            party.broadcast(General.msg("[파티] 인원이 바뀌어 던전 대기열에서 빠졌습니다 — 다시 준비 후 신청", NamedTextColor.YELLOW));
        }
    }

    /**
     * 던전 보낼 수 있는지. requireReady = 신청 시점(전원 /party ready 필요, 혼자면 생략).
     *
     * @return 사유 또는 null
     */
    @Nullable String checkReady(Party party, boolean requireReady) {
        for (UUID u : party.members) {
            Player p = Bukkit.getPlayer(u);
            if (p == null) return party.name(u) + " 접속 안 함";
            if (g.inDungeon(p)) return p.getName() + " 이미 던전 중";
            if (g.arena.busy(p)) return p.getName() + " 아레나 경기·대기 중";
            if (!g.worlds.isHub(p.getWorld())) return p.getName() + " 허브에 없음 (/hub)";
            if (requireReady && party.members.size() > 1 && !party.ready.contains(u)) return p.getName() + " 준비 안 함 (/party ready)";
        }
        return null;
    }

    /** 던전 끝난 뒤: 준비 초기화. */
    void afterDungeon(List<UUID> members) {
        for (UUID u : members) {
            Party p = of(u);
            if (p != null) p.clearReady();
        }
    }

    /** 오프라인 유예 지난 파티원 제외, 만료된 초대 정리. */
    private void sweep() {
        long now = System.currentTimeMillis();
        long grace = g.cfg.getLong("party.offline-grace-seconds", 300) * 1000;
        for (Party party : new ArrayList<>(parties.values())) {
            party.invites.values().removeIf(t -> t < now);
            for (UUID u : new ArrayList<>(party.members)) {
                Long since = party.offlineSince.get(u);
                if (since != null && now - since > grace && Bukkit.getPlayer(u) == null) remove(party, u, "접속 끊김");
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Party party = of(e.getPlayer().getUniqueId());
        if (party == null) return;
        party.offlineSince.put(e.getPlayer().getUniqueId(), System.currentTimeMillis());
        party.ready.remove(e.getPlayer().getUniqueId());
        if (g.queue.ticketOf(party.id) != null) {
            g.queue.cancel(party.id);
            party.broadcast(General.msg("[파티] " + e.getPlayer().getName() + " 접속 끊김 — 던전 대기열 취소", NamedTextColor.YELLOW));
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Party party = of(e.getPlayer().getUniqueId());
        if (party != null) party.offlineSince.remove(e.getPlayer().getUniqueId());
    }

    // ================================================================== 명령어

    @Override
    public boolean onCommand(@NotNull CommandSender s, @NotNull Command cmd, @NotNull String label, @NotNull String[] args) {
        if (!(s instanceof Player p)) return true;
        if (cmd.getName().equals("pc")) {
            chat(p, String.join(" ", args));
            return true;
        }
        String sub = args.length == 0 ? "info" : args[0].toLowerCase(Locale.ROOT);
        Party party = of(p.getUniqueId());
        boolean leader = party != null && party.leader.equals(p.getUniqueId());
        switch (sub) {
            case "create" -> {
                if (party != null) err(p, "이미 파티에 있습니다");
                else {
                    create(p);
                    ok(p, "파티를 만들었습니다 — /party invite <이름>");
                }
            }
            case "invite" -> {
                if (args.length < 2) {
                    err(p, "/party invite <이름>");
                    return true;
                }
                Player t = Bukkit.getPlayerExact(args[1]);
                if (t == null || t.equals(p)) {
                    err(p, "접속 중인 다른 플레이어만 초대할 수 있습니다");
                    return true;
                }
                if (party == null) party = create(p);
                else if (!party.leader.equals(p.getUniqueId())) {
                    err(p, "파티장만 초대할 수 있습니다");
                    return true;
                }
                if (of(t.getUniqueId()) != null) {
                    err(p, t.getName() + "은(는) 이미 파티에 있습니다");
                    return true;
                }
                if (party.members.size() + party.invites.size() >= maxSize()) {
                    err(p, "파티가 가득 찼습니다 (최대 " + maxSize() + ")");
                    return true;
                }
                party.invites.put(t.getUniqueId(), System.currentTimeMillis() + g.cfg.getLong("party.invite-seconds", 60) * 1000);
                t.sendMessage(General.msg("[파티] " + p.getName() + "님의 파티 초대 ", NamedTextColor.AQUA)
                        .append(Component.text("[수락]", NamedTextColor.GREEN).clickEvent(ClickEvent.runCommand("/party accept " + p.getName())))
                        .append(Component.text(" "))
                        .append(Component.text("[거절]", NamedTextColor.RED).clickEvent(ClickEvent.runCommand("/party deny " + p.getName()))));
                ok(p, t.getName() + "님을 초대했습니다");
            }
            case "accept", "deny" -> {
                if (party != null) {
                    err(p, "이미 파티에 있습니다 (/party leave)");
                    return true;
                }
                Party target = null;
                for (Party q : parties.values()) {
                    Long exp = q.invites.get(p.getUniqueId());
                    if (exp == null || exp < System.currentTimeMillis()) continue;
                    if (args.length >= 2 && !q.name(q.leader).equalsIgnoreCase(args[1])) continue;
                    target = q;
                    break;
                }
                if (target == null) {
                    err(p, "받은 초대가 없거나 만료됐습니다");
                    return true;
                }
                if (sub.equals("deny")) {
                    target.invites.remove(p.getUniqueId());
                    target.broadcast(General.msg("[파티] " + p.getName() + " 초대 거절", NamedTextColor.GRAY));
                    return true;
                }
                if (target.members.size() >= maxSize()) {
                    err(p, "파티가 가득 찼습니다");
                    return true;
                }
                if (g.inDungeon(p)) {
                    err(p, "던전 중에는 파티에 들어갈 수 없습니다");
                    return true;
                }
                join(target, p);
            }
            case "leave" -> {
                if (party == null) err(p, "파티에 없습니다");
                else remove(party, p.getUniqueId(), "");
            }
            case "kick" -> {
                if (!leader || args.length < 2) {
                    err(p, "파티장만: /party kick <이름>");
                    return true;
                }
                UUID t = find(party, args[1]);
                if (t == null || t.equals(p.getUniqueId())) err(p, "파티원이 아닙니다");
                else remove(party, t, "추방");
            }
            case "promote" -> {
                if (!leader || args.length < 2) {
                    err(p, "파티장만: /party promote <이름>");
                    return true;
                }
                UUID t = find(party, args[1]);
                if (t == null) err(p, "파티원이 아닙니다");
                else {
                    party.leader = t;
                    party.broadcast(General.msg("[파티] 새 파티장: " + party.name(t), NamedTextColor.AQUA));
                }
            }
            case "disband" -> {
                if (!leader) err(p, "파티장만 해산할 수 있습니다");
                else disband(party, "파티가 해산됐습니다");
            }
            case "ready" -> {
                if (party == null) {
                    err(p, "파티에 없습니다");
                    return true;
                }
                boolean now = party.ready.add(p.getUniqueId());
                if (!now) {
                    party.ready.remove(p.getUniqueId());
                    if (g.queue.ticketOf(party.id) != null) { // 준비 취소 = 입장 동의 철회
                        g.queue.cancel(party.id);
                        party.broadcast(General.msg("[파티] " + p.getName() + " 준비 취소 — 던전 대기열에서 빠졌습니다", NamedTextColor.YELLOW));
                    }
                }
                party.broadcast(General.msg("[파티] " + p.getName() + (now ? " 준비 완료" : " 준비 취소") + " (" + party.ready.size() + "/" + party.members.size() + ")", NamedTextColor.AQUA));
            }
            case "dungeon" -> {
                if (args.length < 2) {
                    err(p, "/party dungeon <챕터> (예: jungle)");
                    return true;
                }
                if (party == null) party = create(p); // 혼자도 가능
                else if (!party.leader.equals(p.getUniqueId())) {
                    err(p, "파티장만 던전을 신청할 수 있습니다");
                    return true;
                }
                String why = checkReady(party, true);
                if (why != null) {
                    err(p, why);
                    return true;
                }
                String err = g.queue.enqueue(party, args[1].toLowerCase(Locale.ROOT));
                if (err != null) err(p, err);
            }
            case "cancel" -> {
                if (party == null || g.queue.ticketOf(party.id) == null) err(p, "대기열에 없습니다");
                else {
                    g.queue.cancel(party.id);
                    party.broadcast(General.msg("[파티] 던전 대기열 취소", NamedTextColor.GRAY));
                }
            }
            default -> info(p, party);
        }
        return true;
    }

    private @Nullable UUID find(Party party, String name) {
        for (UUID u : party.members) if (party.name(u).equalsIgnoreCase(name)) return u;
        return null;
    }

    private void info(Player p, @Nullable Party party) {
        if (party == null) {
            p.sendMessage(General.msg("/party create · invite <이름> · accept · leave · ready · dungeon <챕터> · cancel · kick · promote · disband  |  /pc <말>", NamedTextColor.YELLOW));
            return;
        }
        StringBuilder sb = new StringBuilder("[파티 #" + party.id + "] ");
        for (UUID u : party.members) {
            sb.append(party.name(u)).append(u.equals(party.leader) ? "(장)" : "")
                    .append(Bukkit.getPlayer(u) == null ? "(오프라인)" : party.ready.contains(u) ? "✔" : "").append("  ");
        }
        int pos = g.queue.position(party.id);
        if (pos > 0) sb.append("· 던전 대기열 ").append(pos).append("번째");
        p.sendMessage(General.msg(sb.toString().trim(), NamedTextColor.AQUA));
    }

    private void chat(Player p, String text) {
        Party party = of(p.getUniqueId());
        if (party == null) {
            err(p, "파티에 없습니다");
            return;
        }
        if (text.isBlank()) return;
        party.broadcast(Component.text("[파티] ", NamedTextColor.AQUA).append(Component.text(p.getName() + ": " + text, NamedTextColor.WHITE)));
    }

    private static void ok(Player p, String m) {
        p.sendMessage(General.msg("[파티] " + m, NamedTextColor.AQUA));
    }

    private static void err(Player p, String m) {
        p.sendMessage(General.msg("[파티] " + m, NamedTextColor.RED));
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender s, @NotNull Command cmd, @NotNull String label, @NotNull String[] args) {
        if (cmd.getName().equals("pc")) return List.of();
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            out.addAll(List.of("create", "invite", "accept", "deny", "leave", "kick", "promote", "disband", "ready", "dungeon", "cancel", "info"));
        } else if (args.length == 2 && args[0].equalsIgnoreCase("dungeon")) {
            out.addAll(g.plugin.dungeons().chapterIds());
        } else {
            return null; // 플레이어 이름
        }
        String last = args[args.length - 1].toLowerCase(Locale.ROOT);
        out.removeIf(x -> !x.startsWith(last));
        return out;
    }
}

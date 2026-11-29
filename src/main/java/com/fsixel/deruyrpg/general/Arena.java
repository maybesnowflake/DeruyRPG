package com.fsixel.deruyrpg.general;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.attribute.Attribute;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.potion.PotionEffect;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;

/**
 * PvP 아레나 (맵은 나중 — 좌표만 /arena set <이름> a|b). docs/GENERAL_IMPL.md 확정 규칙:
 * - /duel <이름> = 비랭크 결투, /arena queue = 랭크 (레이팅 근접 매칭, ELO K=32, 시작 1000)
 * - 3판 2선승, 라운드 90초(시간 초과 시 남은 체력 비율), 치명타는 취소 → 라운드 패배 (아이템 손실 없음)
 * - 라운드 사이 3초 잠금 + 양쪽 상태 초기화(체력·효과·흡수·불·쿨다운·피버·마나) 후 재배치
 * - 같은 상대와 30분 안 재경기는 레이팅·의뢰 미반영, 경기 후 재대기 30초
 * - 접속 끊김·이탈 = 즉시 패배 1회 확정, 경기 중 다른 명령(/hub 등) 차단 → /arena forfeit
 * - 경기 중인 두 사람끼리만 PvP·스킬 허용 (General.pvpBetween)
 */
final class Arena implements Listener, CommandExecutor, TabCompleter {

    private static final int K = 32, START = 1000, BEST_OF_WINS = 2, ROUND_SECONDS = 90, LOCK_SECONDS = 3;
    private static final long REPEAT_MS = 30 * 60_000, REQUEUE_MS = 30_000, DUEL_EXPIRE_MS = 30_000;
    private static final Set<String> ALLOWED_CMDS = Set.of("arena", "duel", "pc", "msg", "tell", "w", "r", "m");

    enum State { LOCK, FIGHT, END }

    private static final class Saved {
        final Location loc;
        final double health;
        final int food;
        final float sat;
        final Collection<PotionEffect> effects;
        final GameMode mode;

        Saved(Player p) {
            loc = p.getLocation();
            health = p.getHealth();
            food = p.getFoodLevel();
            sat = p.getSaturation();
            effects = new ArrayList<>(p.getActivePotionEffects());
            mode = p.getGameMode();
        }

        void restore(Player p) {
            p.setGameMode(mode);
            for (PotionEffect pe : p.getActivePotionEffects()) p.removePotionEffect(pe.getType());
            p.addPotionEffects(effects);
            var max = p.getAttribute(Attribute.MAX_HEALTH);
            p.setHealth(Math.min(max != null ? max.getValue() : 20, Math.max(1, health)));
            p.setFoodLevel(food);
            p.setSaturation(sat);
            p.setFireTicks(0);
            p.teleport(loc);
        }
    }

    final class Match {
        final String arena;
        final UUID a, b;
        final boolean ranked;
        final Map<UUID, Integer> wins = new HashMap<>();
        final Map<UUID, Saved> saved = new HashMap<>();
        State state = State.LOCK;
        long roundEndsAt;
        int round, ties;
        final long startedAt = System.currentTimeMillis();

        Match(String arena, Player pa, Player pb, boolean ranked) {
            this.arena = arena;
            this.a = pa.getUniqueId();
            this.b = pb.getUniqueId();
            this.ranked = ranked;
            saved.put(a, new Saved(pa));
            saved.put(b, new Saved(pb));
        }

        UUID other(UUID u) {
            return u.equals(a) ? b : a;
        }
    }

    private final General g;
    private final Map<UUID, Match> byPlayer = new HashMap<>();
    private final Set<String> busyArenas = new HashSet<>();
    private final LinkedHashMap<UUID, Long> queue = new LinkedHashMap<>();
    private final Map<UUID, Long> requeueAt = new HashMap<>();
    /** 결투 신청: 받는 사람 → (보낸 사람 → 만료) */
    private final Map<UUID, Map<UUID, Long>> duels = new HashMap<>();
    /** 최근 랭크전 상대 쌍 → 시각 */
    private final Map<String, Long> recentPairs = new HashMap<>();

    Arena(General g) {
        this.g = g;
        Bukkit.getScheduler().runTaskTimer(g.plugin, this::tick, 20, 20);
    }

    // ================================================================== 조회

    boolean ready() {
        return !arenaNames().isEmpty();
    }

    /** 한쪽이라도 경기 중인데 같은 경기가 아니면 외부 개입 (이로운 물약 포함 차단). */
    boolean interferes(Player a, Player b) {
        Match ma = byPlayer.get(a.getUniqueId()), mb = byPlayer.get(b.getUniqueId());
        return (ma != null || mb != null) && ma != mb;
    }

    boolean busyMatch(Player p) {
        return byPlayer.containsKey(p.getUniqueId());
    }

    boolean busy(Player p) {
        return byPlayer.containsKey(p.getUniqueId()) || queue.containsKey(p.getUniqueId());
    }

    /** 두 사람 사이 PvP 허용 여부: 같은 경기 FIGHT 중이면 true, 한쪽이라도 경기 중이면 false, 아니면 null(월드 규칙). */
    @Nullable Boolean pvpOverride(Player x, Player y) {
        Match mx = byPlayer.get(x.getUniqueId()), my = byPlayer.get(y.getUniqueId());
        if (mx == null && my == null) return null;
        return mx != null && mx == my && mx.state == State.FIGHT;
    }

    private List<String> arenaNames() {
        List<String> out = new ArrayList<>();
        ConfigurationSection s = g.state.getConfigurationSection("arenas");
        if (s == null) return out;
        for (String n : s.getKeys(false)) if (g.getLoc("arenas." + n + ".a") != null && g.getLoc("arenas." + n + ".b") != null) out.add(n);
        return out;
    }

    private @Nullable String freeArena() {
        for (String n : arenaNames()) if (!busyArenas.contains(n)) return n;
        return null;
    }

    private int rating(UUID u) {
        return g.store.get(u).getInt("arena.rating", START);
    }

    private static String pairKey(UUID x, UUID y) {
        return x.compareTo(y) < 0 ? x + ":" + y : y + ":" + x;
    }

    // ================================================================== 경기 진행

    private boolean canEnter(Player p, @Nullable CommandSender report) {
        String why = g.inDungeon(p) ? "던전 중" : byPlayer.containsKey(p.getUniqueId()) ? "경기 중" : p.isDead() ? "사망 상태" : null;
        if (why != null && report != null) report.sendMessage(General.msg("[아레나] " + p.getName() + ": " + why, NamedTextColor.RED));
        return why == null;
    }

    private void begin(String arena, Player pa, Player pb, boolean ranked) {
        queue.remove(pa.getUniqueId());
        queue.remove(pb.getUniqueId());
        Match m = new Match(arena, pa, pb, ranked);
        busyArenas.add(arena);
        byPlayer.put(m.a, m);
        byPlayer.put(m.b, m);
        for (Player p : List.of(pa, pb)) {
            p.sendMessage(General.msg("[아레나] " + (ranked ? "랭크전" : "결투") + " — " + pa.getName() + " vs " + pb.getName() + " (3판 2선승)", NamedTextColor.GOLD));
        }
        startRound(m);
    }

    private void reset(Player p, Location to) {
        p.setGameMode(GameMode.SURVIVAL);
        for (PotionEffect pe : p.getActivePotionEffects()) p.removePotionEffect(pe.getType());
        var max = p.getAttribute(Attribute.MAX_HEALTH);
        p.setHealth(max != null ? max.getValue() : 20);
        p.setAbsorptionAmount(0);
        p.setFoodLevel(20);
        p.setSaturation(10);
        p.setFireTicks(0);
        p.setFallDistance(0);
        g.plugin.cooldowns().clear(p);
        g.plugin.fever().clear(p);
        g.plugin.mana().set(p, g.plugin.mana().max(p));
        p.teleport(to);
    }

    private void startRound(Match m) {
        Player pa = Bukkit.getPlayer(m.a), pb = Bukkit.getPlayer(m.b);
        if (pa == null || pb == null) return;
        m.round++;
        m.state = State.LOCK;
        reset(pa, g.getLoc("arenas." + m.arena + ".a"));
        reset(pb, g.getLoc("arenas." + m.arena + ".b"));
        String score = m.wins.getOrDefault(m.a, 0) + " : " + m.wins.getOrDefault(m.b, 0);
        for (Player p : List.of(pa, pb)) {
            p.showTitle(Title.title(Component.text(m.round + "라운드", NamedTextColor.GOLD), Component.text(score + " · " + LOCK_SECONDS + "초 뒤 시작", NamedTextColor.GRAY)));
        }
        Bukkit.getScheduler().runTaskLater(g.plugin, () -> {
            if (byPlayer.get(m.a) != m || m.state != State.LOCK) return;
            m.state = State.FIGHT;
            m.roundEndsAt = System.currentTimeMillis() + ROUND_SECONDS * 1000L;
            for (UUID u : List.of(m.a, m.b)) {
                Player p = Bukkit.getPlayer(u);
                if (p != null) {
                    p.showTitle(Title.title(Component.text("시작!", NamedTextColor.RED), Component.empty()));
                    p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 1f, 1.6f);
                }
            }
        }, LOCK_SECONDS * 20L);
    }

    private void roundWon(Match m, UUID winner, String why) {
        if (m.state != State.FIGHT) return;
        m.state = State.LOCK;
        int w = m.wins.merge(winner, 1, Integer::sum);
        for (UUID u : List.of(m.a, m.b)) {
            Player p = Bukkit.getPlayer(u);
            if (p != null) p.sendMessage(General.msg("[아레나] " + m.round + "라운드 — " + Bukkit.getOfflinePlayer(winner).getName() + " 승 (" + why + ")", NamedTextColor.YELLOW));
        }
        if (w >= BEST_OF_WINS) end(m, winner, "");
        else if (m.round >= 5) end(m, null, "무승부 (라운드 한도)");
        else Bukkit.getScheduler().runTaskLater(g.plugin, () -> {
            if (byPlayer.get(m.a) == m) startRound(m);
        }, 40);
    }

    /** 경기 종료: winner null = 무승부·중단 (레이팅 변화 없음). */
    private void end(Match m, @Nullable UUID winner, String note) {
        if (m.state == State.END) return;
        m.state = State.END;
        byPlayer.remove(m.a);
        byPlayer.remove(m.b);
        busyArenas.remove(m.arena);
        long now = System.currentTimeMillis();
        String result = winner == null ? "무승부" + (note.isEmpty() ? "" : " · " + note) : Bukkit.getOfflinePlayer(winner).getName() + " 승리" + (note.isEmpty() ? "" : " · " + note);
        String change = "";
        if (m.ranked && winner != null) {
            UUID loser = m.other(winner);
            String key = pairKey(m.a, m.b);
            Long last = recentPairs.get(key);
            boolean counts = last == null || now - last > REPEAT_MS;
            recentPairs.put(key, now);
            PlayerStore.Data dw = g.store.get(winner), dl = g.store.get(loser);
            dw.set("arena.wins", dw.getInt("arena.wins", 0) + 1);
            dl.set("arena.losses", dl.getInt("arena.losses", 0) + 1);
            if (counts) {
                int rw = rating(winner), rl = rating(loser);
                double ew = 1 / (1 + Math.pow(10, (rl - rw) / 400.0));
                int delta = (int) Math.round(K * (1 - ew));
                dw.set("arena.rating", rw + delta);
                dl.set("arena.rating", Math.max(0, rl - delta));
                change = " · 레이팅 ±" + delta;
                g.ranks.arenaRecord(winner, rw + delta);
                g.ranks.arenaRecord(loser, Math.max(0, rl - delta));
                Player wp = Bukkit.getPlayer(winner);
                if (wp != null) g.quests.onArenaWin(wp);
            } else {
                change = " · 같은 상대 30분 내 재경기 — 레이팅 미반영";
            }
        }
        for (UUID u : List.of(m.a, m.b)) {
            requeueAt.put(u, now + REQUEUE_MS);
            Player p = Bukkit.getPlayer(u);
            if (p == null) continue;
            m.saved.get(u).restore(p);
            p.showTitle(Title.title(Component.text(winner == null ? "무승부" : winner.equals(u) ? "승리!" : "패배", winner != null && winner.equals(u) ? NamedTextColor.GOLD : NamedTextColor.GRAY),
                    Component.text(m.wins.getOrDefault(m.a, 0) + " : " + m.wins.getOrDefault(m.b, 0) + change, NamedTextColor.GRAY)));
            p.sendMessage(General.msg("[아레나] " + result + change, NamedTextColor.GOLD));
        }
    }

    /** 기권: 상대 승 확정 (랭크면 레이팅 반영). */
    void forfeit(Player p, String why) {
        Match m = byPlayer.get(p.getUniqueId());
        if (m == null) return;
        end(m, m.other(p.getUniqueId()), p.getName() + " " + why);
    }

    private void tick() {
        long now = System.currentTimeMillis();
        // 라운드 시간 초과: 남은 체력 비율 높은 쪽
        for (Match m : new HashSet<>(byPlayer.values())) {
            if (m.state != State.END && now - m.startedAt > 10 * 60_000) { // 경기 전체 10분 상한 → 아레나 반환
                end(m, null, "경기 시간 초과");
                continue;
            }
            if (m.state != State.FIGHT || now < m.roundEndsAt) continue;
            Player pa = Bukkit.getPlayer(m.a), pb = Bukkit.getPlayer(m.b);
            if (pa == null || pb == null) continue;
            double ra = pa.getHealth() / maxHp(pa), rb = pb.getHealth() / maxHp(pb);
            if (Math.abs(ra - rb) < 0.01 && ++m.ties >= 2) { // 동률 재경기는 1번까지
                end(m, null, "시간 초과 동률");
                continue;
            }
            if (Math.abs(ra - rb) < 0.01) {
                m.state = State.LOCK;
                for (Player p : List.of(pa, pb)) p.sendMessage(General.msg("[아레나] 시간 초과 · 체력 동률 — 라운드 다시", NamedTextColor.YELLOW));
                Bukkit.getScheduler().runTaskLater(g.plugin, () -> {
                    if (byPlayer.get(m.a) == m) {
                        m.round--;
                        startRound(m);
                    }
                }, 40);
            } else {
                roundWon(m, ra > rb ? m.a : m.b, "시간 초과 · 남은 체력");
            }
        }
        // 랭크 매칭: 레이팅 차이 허용폭이 기다린 시간만큼 넓어짐
        List<UUID> waiting = new ArrayList<>(queue.keySet());
        for (int i = 0; i < waiting.size(); i++) {
            UUID x = waiting.get(i);
            if (!queue.containsKey(x)) continue;
            String arena = freeArena();
            if (arena == null) break;
            for (int j = i + 1; j < waiting.size(); j++) {
                UUID y = waiting.get(j);
                if (!queue.containsKey(y)) continue;
                long waited = (now - Math.min(queue.get(x), queue.get(y))) / 1000;
                if (Math.abs(rating(x) - rating(y)) > 100 + 10 * waited) continue;
                Player px = Bukkit.getPlayer(x), py = Bukkit.getPlayer(y);
                if (px == null || py == null || !canEnter(px, null) || !canEnter(py, null)) continue;
                begin(arena, px, py, true);
                break;
            }
        }
        duels.values().forEach(m -> m.values().removeIf(t -> t < now));
    }

    private static double maxHp(Player p) {
        var a = p.getAttribute(Attribute.MAX_HEALTH);
        return a != null ? a.getValue() : 20;
    }

    // ================================================================== 이벤트

    /** 경기 중: 잠금 중엔 피해 없음, 치명타는 취소 → 라운드 패배. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player p)) return;
        Match m = byPlayer.get(p.getUniqueId());
        if (m == null) return;
        if (m.state != State.FIGHT) {
            e.setCancelled(true);
            return;
        }
        // 엔티티가 준 피해는 상대 선수(직접·투사체·소환물 주인)만 인정 — 발사기·몹·외부인 개입 차단
        if (e instanceof org.bukkit.event.entity.EntityDamageByEntityEvent ed && !fromOpponent(ed.getDamager(), m.other(p.getUniqueId()))) {
            e.setCancelled(true);
            return;
        }
        if (e.getFinalDamage() >= p.getHealth()) {
            e.setCancelled(true);
            roundWon(m, m.other(p.getUniqueId()), p.getName() + " 쓰러짐");
        }
    }

    private static boolean fromOpponent(org.bukkit.entity.Entity d, UUID opp) {
        if (d.getUniqueId().equals(opp)) return true;
        if (d instanceof org.bukkit.entity.Projectile pr && pr.getShooter() instanceof org.bukkit.entity.Entity sh) return sh.getUniqueId().equals(opp);
        if (d instanceof org.bukkit.entity.Tameable t && t.getOwner() != null) return t.getOwner().getUniqueId().equals(opp);
        if (d instanceof org.bukkit.entity.AreaEffectCloud c && c.getSource() instanceof org.bukkit.entity.Entity sh) return sh.getUniqueId().equals(opp);
        return false;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID u = e.getPlayer().getUniqueId();
        queue.remove(u);
        duels.remove(u);
        if (byPlayer.containsKey(u)) forfeit(e.getPlayer(), "접속 끊김 (기권)");
    }

    /** 경기 영역: 두 시작점 중간 기준, 반경 = 둘 사이 거리 절반 + 12 (최소 24). */
    private boolean inside(Match m, Location l) {
        Location a = g.getLoc("arenas." + m.arena + ".a"), b = g.getLoc("arenas." + m.arena + ".b");
        if (a == null || b == null || l.getWorld() == null || !l.getWorld().equals(a.getWorld())) return false;
        double r = Math.max(24, a.distance(b) / 2 + 12);
        Location mid = a.clone().add(b).multiply(0.5);
        return l.distanceSquared(mid) <= r * r;
    }

    /** 엔더 진주·후렴과 등 비명령 이동으로 경기장 밖으로 나가는 것 차단. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTeleport(org.bukkit.event.player.PlayerTeleportEvent e) {
        Match m = byPlayer.get(e.getPlayer().getUniqueId());
        if (m == null || m.state == State.END || e.getTo() == null) return;
        if (!inside(m, e.getTo())) {
            e.setCancelled(true);
            e.getPlayer().sendActionBar(General.msg("경기장 밖으로 나갈 수 없습니다 (/arena forfeit)", NamedTextColor.RED));
        }
    }

    /** 걸어서 경계를 넘으면 자기 시작점으로 되돌림. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMove(org.bukkit.event.player.PlayerMoveEvent e) {
        if (!e.hasChangedBlock()) return;
        Match m = byPlayer.get(e.getPlayer().getUniqueId());
        if (m == null || m.state == State.END || inside(m, e.getTo())) return;
        Location home = g.getLoc("arenas." + m.arena + "." + (e.getPlayer().getUniqueId().equals(m.a) ? "a" : "b"));
        if (home != null) e.setTo(home);
        e.getPlayer().sendActionBar(General.msg("경기장 밖으로 나갈 수 없습니다 (/arena forfeit)", NamedTextColor.RED));
    }

    /** 경기·대기 중 다른 명령 차단 (이탈 경로 통일). */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        if (!byPlayer.containsKey(e.getPlayer().getUniqueId())) return;
        String cmd = e.getMessage().substring(1).split(" ")[0].toLowerCase(Locale.ROOT);
        if (cmd.contains(":")) cmd = cmd.substring(cmd.indexOf(':') + 1);
        if (ALLOWED_CMDS.contains(cmd) || e.getPlayer().hasPermission("deruyrpg.admin")) return;
        e.setCancelled(true);
        e.getPlayer().sendMessage(General.msg("경기 중에는 쓸 수 없습니다 — 나가려면 /arena forfeit (패배)", NamedTextColor.RED));
    }

    void shutdown() {
        for (Match m : new HashSet<>(byPlayer.values())) end(m, null, "서버 종료");
        queue.clear();
    }

    // ================================================================== 명령어

    @Override
    public boolean onCommand(@NotNull CommandSender s, @NotNull Command cmd, @NotNull String label, @NotNull String[] args) {
        if (cmd.getName().equals("duel")) return duel(s, args);
        String sub = args.length == 0 ? "info" : args[0].toLowerCase(Locale.ROOT);
        Player p = s instanceof Player pl ? pl : null;
        switch (sub) {
            case "set" -> {
                if (p == null || !s.hasPermission("deruyrpg.admin") || args.length < 3 || !List.of("a", "b").contains(args[2].toLowerCase(Locale.ROOT))) {
                    s.sendMessage(General.msg("/arena set <이름> <a|b> (관리자, 그 자리에서)", NamedTextColor.RED));
                    return true;
                }
                g.setLoc("arenas." + args[1] + "." + args[2].toLowerCase(Locale.ROOT), p.getLocation());
                g.saveState();
                s.sendMessage(General.msg("아레나 " + args[1] + " 시작점 " + args[2] + " 저장" + (arenaNames().contains(args[1]) ? " (사용 가능)" : " (a·b 둘 다 필요)"), NamedTextColor.GREEN));
            }
            case "remove" -> {
                if (!s.hasPermission("deruyrpg.admin") || args.length < 2) return true;
                g.state.set("arenas." + args[1], null);
                g.saveState();
                s.sendMessage(General.msg("아레나 " + args[1] + " 삭제", NamedTextColor.GREEN));
            }
            case "queue" -> {
                if (p == null) return true;
                if (!ready()) {
                    s.sendMessage(General.msg("[아레나] 아직 준비된 아레나가 없습니다", NamedTextColor.RED));
                } else if (requeueAt.getOrDefault(p.getUniqueId(), 0L) > System.currentTimeMillis()) {
                    s.sendMessage(General.msg("[아레나] 잠시 후 다시 대기할 수 있습니다", NamedTextColor.GRAY));
                } else if (canEnter(p, s) && queue.putIfAbsent(p.getUniqueId(), System.currentTimeMillis()) == null) {
                    s.sendMessage(General.msg("[아레나] 랭크 대기 중 (레이팅 " + rating(p.getUniqueId()) + ") — /arena leave 로 취소", NamedTextColor.AQUA));
                }
            }
            case "leave" -> {
                if (p != null && queue.remove(p.getUniqueId()) != null) s.sendMessage(General.msg("[아레나] 대기 취소", NamedTextColor.GRAY));
            }
            case "forfeit" -> {
                if (p != null) forfeit(p, "기권");
            }
            case "top" -> g.ranks.arenaTop(s);
            default -> {
                if (p != null) {
                    PlayerStore.Data d = g.store.get(p.getUniqueId());
                    s.sendMessage(General.msg("[아레나] 레이팅 " + rating(p.getUniqueId()) + " · " + d.getInt("arena.wins", 0) + "승 " + d.getInt("arena.losses", 0) + "패"
                            + (queue.containsKey(p.getUniqueId()) ? " · 대기 중" : ""), NamedTextColor.AQUA));
                }
                s.sendMessage(General.msg("/arena queue · leave · forfeit · top  |  /duel <이름> (비랭크)  |  아레나: " + arenaNames(), NamedTextColor.GRAY));
            }
        }
        return true;
    }

    private boolean duel(CommandSender s, String[] args) {
        if (!(s instanceof Player p)) return true;
        if (args.length == 0) {
            s.sendMessage(General.msg("/duel <이름> · /duel accept [이름] · /duel deny", NamedTextColor.GRAY));
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        if (sub.equals("accept") || sub.equals("deny")) {
            Map<UUID, Long> inbox = duels.getOrDefault(p.getUniqueId(), Map.of());
            UUID from = null;
            for (var en : inbox.entrySet()) {
                if (en.getValue() < now) continue;
                if (args.length >= 2 && !String.valueOf(Bukkit.getOfflinePlayer(en.getKey()).getName()).equalsIgnoreCase(args[1])) continue;
                from = en.getKey();
            }
            if (from == null) {
                s.sendMessage(General.msg("받은 결투 신청이 없거나 만료됐습니다", NamedTextColor.RED));
                return true;
            }
            duels.get(p.getUniqueId()).remove(from);
            Player f = Bukkit.getPlayer(from);
            if (sub.equals("deny") || f == null) {
                if (f != null) f.sendMessage(General.msg("[결투] " + p.getName() + " 거절", NamedTextColor.GRAY));
                return true;
            }
            String arena = freeArena();
            if (arena == null) {
                s.sendMessage(General.msg("[결투] 비어 있는 아레나가 없습니다", NamedTextColor.RED));
                return true;
            }
            if (!canEnter(p, s) || !canEnter(f, s)) return true;
            begin(arena, f, p, false);
            return true;
        }
        Player t = Bukkit.getPlayerExact(args[0]);
        if (t == null || t.equals(p)) {
            s.sendMessage(General.msg("접속 중인 다른 플레이어만", NamedTextColor.RED));
            return true;
        }
        if (!ready()) {
            s.sendMessage(General.msg("[결투] 아직 준비된 아레나가 없습니다", NamedTextColor.RED));
            return true;
        }
        if (!canEnter(p, s)) return true;
        duels.computeIfAbsent(t.getUniqueId(), k -> new HashMap<>()).put(p.getUniqueId(), now + DUEL_EXPIRE_MS);
        t.sendMessage(General.msg("[결투] " + p.getName() + "님의 결투 신청 (비랭크, 3판 2선승) ", NamedTextColor.AQUA)
                .append(Component.text("[수락]", NamedTextColor.GREEN).clickEvent(ClickEvent.runCommand("/duel accept " + p.getName())))
                .append(Component.text(" "))
                .append(Component.text("[거절]", NamedTextColor.RED).clickEvent(ClickEvent.runCommand("/duel deny " + p.getName()))));
        s.sendMessage(General.msg("[결투] " + t.getName() + "님에게 신청했습니다 (30초)", NamedTextColor.AQUA));
        return true;
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender s, @NotNull Command cmd, @NotNull String label, @NotNull String[] args) {
        if (cmd.getName().equals("duel")) return args.length == 1 ? null : List.of();
        if (args.length == 1) {
            List<String> l = new ArrayList<>(List.of("queue", "leave", "forfeit", "top", "info"));
            if (s.hasPermission("deruyrpg.admin")) l.addAll(List.of("set", "remove"));
            return l;
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("set")) return List.of("a", "b");
        return List.of();
    }
}

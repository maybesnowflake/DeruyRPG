package com.fsixel.deruyrpg.general;

import com.fsixel.deruyrpg.boss.moss.MossWarden;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 필드 레이드 "이끼 수문장 원정" (docs/GENERAL_IMPL.md 확정 규칙).
 * - 출현 3분 전 모집: 장소 64칸 안에서 /raid join → 명단 인원으로 보스 체력 보정 (늦게 온 사람은 보정 X, 보상 O)
 * - 기본 보상 = 참여 기준: 보스 48칸 안에서 활동(이동·공격·스킬) 60초 이상, 사망 후도 인정, 레이드당 1회
 * - 상위 3명 보너스만 피해 기준, 피해는 실제로 깎인 체력까지만 집계
 */
final class FieldRaid implements Listener, CommandExecutor, TabCompleter {

    private static final long JOIN_WINDOW_MS = 3 * 60_000;
    private static final double JOIN_RANGE = 64, ACTIVE_RANGE = 48;
    private static final long ACTIVE_NEEDED_MS = 60_000, IDLE_MS = 30_000;

    private final General g;
    private @Nullable MossWarden boss;
    private long endsAt;
    /** 모집 중이면 출현 시각, 아니면 0 */
    private long spawnAt;
    private final Set<UUID> roster = new LinkedHashSet<>();
    private final Map<UUID, Double> dealt = new HashMap<>();
    private final Map<UUID, Long> activeMs = new HashMap<>();
    private final Map<UUID, Long> lastAction = new HashMap<>();
    private final Map<UUID, Location> lastPos = new HashMap<>();
    private final Set<String> fired = new HashSet<>();

    FieldRaid(General g) {
        this.g = g;
        Bukkit.getScheduler().runTaskTimer(g.plugin, this::tick, 100, 100); // 5초마다
    }

    private ZoneId zone() {
        try {
            return ZoneId.of(g.cfg.getString("timezone", "Asia/Seoul"));
        } catch (Exception e) {
            return ZoneId.systemDefault();
        }
    }

    private @Nullable Location spot() {
        return g.getLoc("raid.location");
    }

    boolean active() {
        return boss != null && boss.isAlive();
    }

    /** 레이드가 켜져 있고 장소가 정해졌는지 (주간 의뢰 출제 조건). */
    boolean enabled() {
        return g.cfg.getBoolean("raid.enabled", false) && spot() != null;
    }

    private void tick() {
        long now = System.currentTimeMillis();
        if (boss != null) {
            sampleActivity(now);
            if (!boss.isAlive()) finish(true);
            else if (now > endsAt) finish(false);
            return;
        }
        if (spawnAt > 0) {
            if (now >= spawnAt) spawn();
            return;
        }
        if (!enabled()) return;
        ZonedDateTime zn = ZonedDateTime.now(zone());
        for (String t : g.cfg.getStringList("raid.times")) {
            LocalTime at;
            try {
                at = LocalTime.parse(t.trim(), DateTimeFormatter.ofPattern("H:mm"));
            } catch (Exception e) {
                continue;
            }
            ZonedDateTime when = zn.with(at).withSecond(0).withNano(0);
            ZonedDateTime open = when.minusMinutes(3);
            String key = zn.toLocalDate() + " " + t;
            if (!zn.isBefore(open) && zn.isBefore(when) && fired.add(key)) {
                openRecruit(when.toInstant().toEpochMilli());
            }
        }
    }

    private void openRecruit(long at) {
        Location l = spot();
        if (l == null) return;
        spawnAt = at;
        roster.clear();
        Bukkit.broadcast(Component.text("[원정] " + Math.max(1, (at - System.currentTimeMillis()) / 60000) + "분 뒤 야생 " + l.getBlockX() + ", " + l.getBlockZ()
                + " 에 이끼 수문장 출현 — 근처(64칸)에서 ", NamedTextColor.GOLD)
                .append(Component.text("[/raid join]", NamedTextColor.GREEN).clickEvent(ClickEvent.runCommand("/raid join")))
                .append(Component.text(" 으로 참가 신청 (신청 인원으로 보스 체력이 정해짐)", NamedTextColor.GOLD)));
    }

    /** @return 실패 사유 */
    @Nullable String start(boolean immediate) {
        if (boss != null || spawnAt > 0) return "이미 진행 중";
        Location at = spot();
        if (at == null || at.getWorld() == null) return "레이드 위치 없음 (/raid set)";
        openRecruit(System.currentTimeMillis() + (immediate ? 30_000 : JOIN_WINDOW_MS));
        return null;
    }

    private void spawn() {
        spawnAt = 0;
        Location at = spot();
        if (at == null || at.getWorld() == null) return;
        int n = 0;
        for (UUID u : roster) {
            Player p = Bukkit.getPlayer(u);
            if (p != null && p.getWorld().equals(at.getWorld()) && p.getLocation().distanceSquared(at) <= JOIN_RANGE * JOIN_RANGE) n++;
        }
        int base = Math.max(1, g.cfg.getInt("raid.base-players", 6));
        double k = Math.max(0.6, Math.min(g.cfg.getDouble("raid.max-scale", 5), 1 + g.cfg.getDouble("raid.scale-per-player", 0.15) * (Math.max(n, 1) - base)));
        boss = g.plugin.bosses().spawn(at, false, false, k);
        endsAt = System.currentTimeMillis() + g.cfg.getLong("raid.minutes", 15) * 60_000;
        dealt.clear();
        activeMs.clear();
        lastAction.clear();
        lastPos.clear();
        Bukkit.broadcast(Component.text("[원정] 이끼 수문장 출현! 신청 " + n + "명 기준 · " + g.cfg.getLong("raid.minutes", 15) + "분 제한 — 늦게 와도 참여 보상 가능", NamedTextColor.GOLD));
        for (Player p : at.getWorld().getPlayers()) p.playSound(p.getLocation(), Sound.EVENT_RAID_HORN, 0.8f, 1f);
    }

    /** 5초마다: 보스 근처에서 최근 30초 안에 활동한 사람(사망·관전 포함)에게 활동 시간 +5초. */
    private void sampleActivity(long now) {
        MossWarden b = boss;
        if (b == null) return;
        Location c = b.hitbox().getLocation();
        for (Player p : c.getWorld().getPlayers()) {
            if (p.getLocation().distanceSquared(c) > ACTIVE_RANGE * ACTIVE_RANGE) continue;
            UUID u = p.getUniqueId();
            Location prev = lastPos.put(u, p.getLocation());
            if (prev != null && prev.getWorld() == p.getWorld() && prev.distanceSquared(p.getLocation()) > 1) lastAction.put(u, now);
            boolean dead = p.isDead() || p.getGameMode() == GameMode.SPECTATOR;
            if (dead || now - lastAction.getOrDefault(u, 0L) <= IDLE_MS) activeMs.merge(u, 5000L, Long::sum);
        }
    }

    private void finish(boolean killed) {
        MossWarden b = boss;
        boss = null;
        if (!killed) {
            if (b != null) b.remove();
            Bukkit.broadcast(Component.text("[원정] 이끼 수문장이 숲으로 물러났습니다... (시간 초과)", NamedTextColor.GRAY));
            return;
        }
        List<Map.Entry<UUID, Double>> order = new ArrayList<>(dealt.entrySet());
        order.sort((x, y) -> Double.compare(y.getValue(), x.getValue()));
        Set<UUID> top3 = new HashSet<>();
        for (int i = 0; i < Math.min(3, order.size()); i++) top3.add(order.get(i).getKey());
        int ess = g.cfg.getInt("raid.reward-essence", 2), em = g.cfg.getInt("raid.reward-emerald", 32), topBonus = g.cfg.getInt("raid.top-bonus-essence", 2);
        int rewarded = 0;
        for (var en : activeMs.entrySet()) {
            if (en.getValue() < ACTIVE_NEEDED_MS) continue;
            Player p = Bukkit.getPlayer(en.getKey());
            if (p == null) continue;
            boolean top = top3.contains(p.getUniqueId());
            int e = ess + (top ? topBonus : 0);
            General.give(p, g.essence("jungle", e));
            if (em > 0) General.give(p, new ItemStack(Material.EMERALD, em));
            g.ranks.unlock(p, "raid_moss", "수문장 토벌대");
            g.quests.onRaid(p);
            p.showTitle(Title.title(Component.text("원정 성공!", NamedTextColor.GOLD),
                    Component.text("참여 보상 · 정수 " + e + (top ? " (피해 상위 3)" : "") + (em > 0 ? " · 에메랄드 " + em : ""), NamedTextColor.GRAY)));
            rewarded++;
        }
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < Math.min(3, order.size()); i++) names.append(i + 1).append(". ").append(Bukkit.getOfflinePlayer(order.get(i).getKey()).getName()).append("  ");
        Bukkit.broadcast(Component.text("[원정] 이끼 수문장 토벌! 보상 " + rewarded + "명 · 피해 " + names.toString().trim(), NamedTextColor.GOLD));
    }

    /** 피해 집계: 실제로 깎인 체력까지만 (과잉 피해 제외). */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        MossWarden b = boss;
        if (b == null || !e.getEntity().equals(b.hitbox())) return; // 이 보스 본체만 (다른 보스·졸개 제외)
        Player p = e.getDamager() instanceof Player pl ? pl
                : e.getDamager() instanceof Projectile pr && pr.getShooter() instanceof Player pl2 ? pl2 : null;
        if (p == null) return;
        double real = Math.min(e.getFinalDamage(), b.hitbox().getHealth());
        if (real > 0) dealt.merge(p.getUniqueId(), real, Double::sum);
        lastAction.put(p.getUniqueId(), System.currentTimeMillis());
    }

    /** 스킬·아이템 사용도 활동 (회복·보호 역할 포함). */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onUse(PlayerInteractEvent e) {
        if (boss != null) lastAction.put(e.getPlayer().getUniqueId(), System.currentTimeMillis());
    }

    void shutdown() {
        if (boss != null) boss.remove();
        boss = null;
        spawnAt = 0;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender s, @NotNull Command cmd, @NotNull String label, @NotNull String[] args) {
        boolean admin = s.hasPermission("deruyrpg.admin");
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        Location at = spot();
        switch (sub) {
            case "join" -> {
                if (!(s instanceof Player p)) return true;
                if (spawnAt == 0) {
                    s.sendMessage(General.msg("[원정] 지금은 모집 중이 아닙니다 (출현 3분 전부터)", NamedTextColor.GRAY));
                } else if (at == null || !p.getWorld().equals(at.getWorld()) || p.getLocation().distanceSquared(at) > JOIN_RANGE * JOIN_RANGE) {
                    s.sendMessage(General.msg("[원정] 장소 64칸 안에서 신청하세요 (야생 " + (at != null ? at.getBlockX() + ", " + at.getBlockZ() : "?") + ")", NamedTextColor.RED));
                } else if (roster.add(p.getUniqueId())) {
                    s.sendMessage(General.msg("[원정] 참가 신청 완료 (" + roster.size() + "명)", NamedTextColor.GREEN));
                }
                return true;
            }
            case "set" -> {
                if (admin && s instanceof Player p) {
                    g.setLoc("raid.location", p.getLocation());
                    g.saveState();
                    s.sendMessage(General.msg("레이드 위치 저장 (general.yml raid.enabled · raid.times 확인)", NamedTextColor.GREEN));
                }
                return true;
            }
            case "start" -> {
                if (admin) {
                    String err = start(true);
                    s.sendMessage(err != null ? General.msg(err, NamedTextColor.RED) : General.msg("30초 모집 후 출현", NamedTextColor.GREEN));
                }
                return true;
            }
            case "stop" -> {
                if (admin) {
                    spawnAt = 0;
                    if (boss != null) finish(false);
                }
                return true;
            }
            default -> {
            }
        }
        if (active()) {
            long left = Math.max(0, (endsAt - System.currentTimeMillis()) / 1000);
            s.sendMessage(General.msg("[원정] 진행 중 — 야생 " + (at != null ? at.getBlockX() + ", " + at.getBlockZ() : "?") + " · 남은 " + left / 60 + "분 " + left % 60 + "초", NamedTextColor.GOLD));
        } else if (spawnAt > 0) {
            s.sendMessage(General.msg("[원정] 모집 중 (" + roster.size() + "명) — " + Math.max(0, (spawnAt - System.currentTimeMillis()) / 1000) + "초 뒤 출현 · /raid join", NamedTextColor.GOLD));
        } else {
            s.sendMessage(General.msg("[원정] 시각: " + g.cfg.getStringList("raid.times") + (g.cfg.getBoolean("raid.enabled", false) ? "" : " (꺼짐)")
                    + (at != null ? " · 장소 야생 " + at.getBlockX() + ", " + at.getBlockZ() : " · 장소 미설정"), NamedTextColor.GOLD));
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender s, @NotNull Command cmd, @NotNull String label, @NotNull String[] args) {
        if (args.length != 1) return List.of();
        return s.hasPermission("deruyrpg.admin") ? List.of("join", "set", "start", "stop") : List.of("join");
    }
}

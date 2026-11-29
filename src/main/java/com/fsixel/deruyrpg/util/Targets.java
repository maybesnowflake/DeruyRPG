package com.fsixel.deruyrpg.util;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scoreboard.Team;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * 대상 찾기.
 * 아군 = 같은 스코어보드 팀(/team). 팀이 없으면 자기 자신만 아군.
 * 스킬 연출용 소환물은 Targets.markSummon() 으로 표시하면 대상에서 빠짐.
 */
public final class Targets {

    public static final NamespacedKey SUMMON_KEY = new NamespacedKey("deruyrpg", "summon");

    private Targets() {}

    public static void markSummon(Entity e) {
        e.getPersistentDataContainer().set(SUMMON_KEY, PersistentDataType.BYTE, (byte) 1);
    }

    public static boolean isSummon(Entity e) {
        return e.getPersistentDataContainer().has(SUMMON_KEY, PersistentDataType.BYTE);
    }

    /** 플레이어를 스킬 대상으로 삼아도 되는 월드인지 (일반 모드가 설정, 기본 허용). */
    public static java.util.function.Predicate<org.bukkit.World> pvpAllowed = w -> true;
    /** 두 플레이어 사이 PvP 허용 (아레나 경기 등 개인 규칙 포함, 일반 모드가 설정). 기본 = 대상 월드 규칙. */
    public static java.util.function.BiPredicate<Player, Player> pvpPair = (a, b) -> pvpAllowed.test(b.getWorld());

    /** 두 플레이어가 서로 지원(회복·버프)해도 되는지 (아레나 경기 경계, 일반 모드가 설정). 기본 허용. */
    public static java.util.function.BiPredicate<Player, Player> allyPair = (a, b) -> true;

    public static boolean isAlly(Player self, Entity other) {
        if (other.equals(self)) return true;
        if (!(other instanceof Player op)) return false;
        if (!allyPair.test(self, op)) return false; // 아레나 경기 밖에서 경기 참가자 지원 금지
        // 메인 스코어보드(/team) 기준 — TAB 같은 플러그인이 개인 스코어보드를 줘도 팀 판정 유지
        Team team = org.bukkit.Bukkit.getScoreboardManager().getMainScoreboard().getEntryTeam(self.getName());
        if (team == null) team = self.getScoreboard().getEntryTeam(self.getName());
        return team != null && team.hasEntry(op.getName());
    }

    /** 공격 가능한 대상인지 (자신·아군·소환물·관전자·크리에이티브·갑옷거치대 제외). */
    public static boolean isEnemy(Player self, Entity e) {
        if (!(e instanceof LivingEntity le) || le.isDead()) return false;
        if (e instanceof Player p && !pvpPair.test(self, p)) return false; // PvP 규칙 (월드별 + 아레나, 일반 모드)
        if (e instanceof ArmorStand || isSummon(e)) return false;
        if (isAlly(self, e)) return false;
        if (e instanceof Player p && (p.getGameMode() == GameMode.SPECTATOR || p.getGameMode() == GameMode.CREATIVE)) {
            return false;
        }
        return true;
    }

    /** 반경 안의 적. */
    public static List<LivingEntity> enemiesAround(Player self, Location center, double radius) {
        List<LivingEntity> out = new ArrayList<>();
        for (Entity e : center.getWorld().getNearbyEntities(center, radius, radius, radius)) {
            if (isEnemy(self, e) && e.getLocation().distanceSquared(center) <= radius * radius) {
                out.add((LivingEntity) e);
            }
        }
        return out;
    }

    /** 반경 안의 아군 (자신 포함). */
    public static List<Player> alliesAround(Player self, Location center, double radius) {
        List<Player> out = new ArrayList<>();
        for (Player p : center.getWorld().getPlayers()) {
            if (isAlly(self, p) && p.getLocation().distanceSquared(center) <= radius * radius) out.add(p);
        }
        return out;
    }

    /**
     * 플레이어 앞 직사각형 범위의 적. (가로 width × 앞으로 length 칸, 높이 height)
     * 예: 창 3×5 → frontBox(p, 3, 5, 2)
     */
    public static List<LivingEntity> frontBox(Player self, double width, double length, double height) {
        Location eye = self.getLocation();
        Vector forward = eye.getDirection().setY(0);
        if (forward.lengthSquared() < 1e-6) forward = new Vector(0, 0, 1);
        forward.normalize();
        Vector right = new Vector(-forward.getZ(), 0, forward.getX());

        List<LivingEntity> out = new ArrayList<>();
        double r = Math.max(width, length) + 1;
        for (Entity e : self.getWorld().getNearbyEntities(eye, r, height + 1, r)) {
            if (!isEnemy(self, e)) continue;
            Vector rel = e.getLocation().toVector().subtract(eye.toVector());
            double f = rel.dot(forward);
            double s = rel.dot(right);
            double y = rel.getY();
            if (f >= 0 && f <= length && Math.abs(s) <= width / 2.0 && y >= -1 && y <= height) {
                out.add((LivingEntity) e);
            }
        }
        return out;
    }

    /** 시선 방향 첫 번째 적 (블록에 막힘). */
    public static @Nullable LivingEntity lookTarget(Player self, double range) {
        RayTraceResult r = self.getWorld().rayTrace(self.getEyeLocation(), self.getEyeLocation().getDirection(),
                range, org.bukkit.FluidCollisionMode.NEVER, true, 0.4, e -> isEnemy(self, e));
        return r != null && r.getHitEntity() instanceof LivingEntity le ? le : null;
    }

    /** 시선 방향 첫 번째 아군 플레이어. */
    public static @Nullable Player lookAlly(Player self, double range) {
        RayTraceResult r = self.getWorld().rayTrace(self.getEyeLocation(), self.getEyeLocation().getDirection(),
                range, org.bukkit.FluidCollisionMode.NEVER, true, 0.4,
                e -> e instanceof Player p && !p.equals(self) && isAlly(self, p));
        return r != null && r.getHitEntity() instanceof Player p ? p : null;
    }

    /**
     * 스킬로 강제 이동(넉백·끌어오기·띄우기)시켜도 되는지. 넉백 저항 1 이상이거나 CC 면역이면 false.
     * 직접 setVelocity 로 적을 움직이는 곳은 반드시 이걸 먼저 확인할 것.
     */
    public static boolean canMove(LivingEntity target) {
        if (Cc.isImmune(target)) return false;
        var kr = target.getAttribute(org.bukkit.attribute.Attribute.KNOCKBACK_RESISTANCE);
        return kr == null || kr.getValue() < 1.0;
    }

    /** 스킬로 적의 속도를 직접 바꿀 때 사용 — 넉백 면역(canMove false)이면 무시. 바뀌었으면 true. */
    public static boolean velocity(LivingEntity target, Vector v) {
        if (!canMove(target)) return false;
        if (!Double.isFinite(v.getX()) || !Double.isFinite(v.getY()) || !Double.isFinite(v.getZ())) return false; // NaN 방어
        target.setVelocity(v);
        return true;
    }

    /** 대상을 center 쪽으로 당김 (strength ≈ 0.3~1.5). 넉백 면역이면 무시. */
    public static void pull(LivingEntity target, Location center, double strength) {
        if (!canMove(target)) return;
        Vector v = center.toVector().subtract(target.getLocation().toVector());
        if (v.lengthSquared() < 1e-6) return;
        target.setVelocity(v.normalize().multiply(strength).setY(0.25));
    }

    /** 대상을 from 에서 밀어냄. 넉백 면역이면 무시. */
    public static void push(LivingEntity target, Location from, double strength, double up) {
        if (!canMove(target)) return;
        Vector v = target.getLocation().toVector().subtract(from.toVector()).setY(0);
        if (v.lengthSquared() < 1e-6) v = new Vector(0, 0, 0.01);
        target.setVelocity(v.normalize().multiply(strength).setY(up));
    }
}

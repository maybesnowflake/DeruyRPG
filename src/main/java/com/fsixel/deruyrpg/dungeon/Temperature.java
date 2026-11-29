package com.fsixel.deruyrpg.dungeon;

import com.fsixel.deruyrpg.DeruyRPG;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.data.Lightable;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.UUID;

/**
 * 체온 (챕터 설정 temperature: true, 예: 서리 봉우리). 0~100, 시작 100.
 * docs/GENERAL_IMPL.md 확정 규칙:
 * - 감소는 tags 에 cold 가 있는 라운드의 진행 중에만 (이동·투표·상점·휴식·관전·로딩 중 정지)
 * - 상점·휴식 라운드 들어가면 100, 부활 시 최소 70 + 10초 유예
 * - 첫 cold 라운드는 학습 구간: 오르내리기만, 패널티 없음
 * - 50 미만 구속 I (다른 구속이 이미 있으면 추가 안 함 → 합쳐 최대 II), 20 미만 얼어붙음 연출 + 2초마다 피해 1
 * - 모닥불 4칸 안 회복, 물·분말눈 속 추가 감소, 스테이지마다 손난로(+50) 1개 무료 지급
 * - 맵 계약: 모든 cold 전투 방에 불 켜진 모닥불 1개 이상
 */
final class Temperature implements Listener {

    static final double START = 100, REVIVE = 70;
    private static final double LOSS = 0.3, WET_LOSS = 0.5, FIRE_GAIN = 4, WARM_GAIN = 1;
    private static final long REVIVE_GRACE_MS = 10_000;

    private final DeruyRPG plugin;
    private final DungeonManager dm;
    final NamespacedKey warmerKey, soupKey;

    Temperature(DeruyRPG plugin, DungeonManager dm) {
        this.plugin = plugin;
        this.dm = dm;
        this.warmerKey = new NamespacedKey(plugin, "dg_warmer");
        this.soupKey = new NamespacedKey(plugin, "dg_soup");
    }

    static boolean enabled(Run run) {
        return run.chapter != null && run.chapter.temperature();
    }

    double get(Run run, UUID u) {
        return run.temp.getOrDefault(u, START);
    }

    void add(Run run, UUID u, double d) {
        if (!enabled(run)) return;
        run.temp.put(u, Math.max(0, Math.min(100, get(run, u) + d)));
    }

    /** 몹 공격 등 (얼음 크리퍼 -25, 눈보라 -10). 학습 구간에도 수치는 바뀜. */
    void chill(Player p, double amount) {
        Run run = dm.runOf(p);
        if (run != null && enabled(run)) add(run, p.getUniqueId(), -amount);
    }

    private static boolean cold(RoundDef r) {
        return r.tags().contains("cold") && r.type() != RoundType.SHOP && r.type() != RoundType.REST;
    }

    /** 라운드 시작 시 (DungeonManager.enterRound). */
    void onEnterRound(Run run, RoundDef r) {
        if (!enabled(run)) return;
        if (r.type() == RoundType.SHOP || r.type() == RoundType.REST) {
            for (UUID u : run.members) run.temp.put(u, START);
        }
        if (cold(r)) run.coldSeen.add(r.id());
        // 스테이지마다 손난로 1개
        if (run.warmerStages.add(r.stage())) {
            for (UUID u : run.aliveMembers()) {
                Player p = Bukkit.getPlayer(u);
                if (p != null) DungeonContent.give(p, dm.tagItem(warmer()));
            }
            dm.hintAll(run, "추위 주의! 체온이 떨어지면 느려지고 다칩니다 — 모닥불 근처에서 회복, 손난로(우클릭) 지급");
        }
    }

    void onRevive(Run run, UUID u) {
        if (!enabled(run)) return;
        run.temp.put(u, Math.max(get(run, u), REVIVE));
        run.tempGrace.put(u, System.currentTimeMillis() + REVIVE_GRACE_MS);
    }

    /** 0.5초마다 (ROUND 진행 중). */
    void tick(Run run, long now, boolean slowPulse) {
        if (!enabled(run) || run.round == null) return;
        RoundDef r = run.round;
        boolean coldRound = cold(r);
        boolean learning = run.coldSeen.size() <= 1 && run.coldSeen.contains(r.id()); // 처음 들어간 cold 라운드
        for (UUID u : run.aliveMembers()) {
            Player p = Bukkit.getPlayer(u);
            if (p == null) continue;
            double t = get(run, u);
            double d;
            if (nearFire(p.getLocation())) d = FIRE_GAIN;
            else if (!coldRound || now < run.tempGrace.getOrDefault(u, 0L)) d = coldRound ? 0 : WARM_GAIN;
            else {
                d = -LOSS * (run.cloak.contains(u) ? 0.7 : 1.0);
                Material at = p.getLocation().getBlock().getType();
                if (p.isInWater() || at == Material.POWDER_SNOW) d -= WET_LOSS;
            }
            t = Math.max(0, Math.min(100, t + d));
            run.temp.put(u, t);
            if (!learning && coldRound) {
                if (t < 50) {
                    PotionEffect cur = p.getPotionEffect(PotionEffectType.SLOWNESS);
                    if (cur == null || cur.getDuration() < 15 && cur.getAmplifier() == 0) {
                        p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 15, 0, false, false));
                    }
                }
                if (t < 20) {
                    p.setFreezeTicks(Math.max(p.getFreezeTicks(), p.getMaxFreezeTicks()));
                    if (slowPulse) p.damage(1);
                }
            }
            if (coldRound || t < 100) bar(p, t, learning && coldRound);
        }
    }

    private void bar(Player p, double t, boolean learning) {
        int filled = (int) Math.round(t / 10);
        NamedTextColor c = t < 20 ? NamedTextColor.RED : t < 50 ? NamedTextColor.YELLOW : NamedTextColor.AQUA;
        p.sendActionBar(Component.text("체온 ", NamedTextColor.WHITE)
                .append(Component.text("█".repeat(filled), c)).append(Component.text("█".repeat(10 - filled), NamedTextColor.DARK_GRAY))
                .append(Component.text(" " + (int) t + (learning ? " (적응 중 — 아직 패널티 없음)" : ""), c)));
    }

    private static boolean nearFire(Location l) {
        World w = l.getWorld();
        int x = l.getBlockX(), y = l.getBlockY(), z = l.getBlockZ();
        for (int dx = -4; dx <= 4; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -4; dz <= 4; dz++) {
                    Block b = w.getBlockAt(x + dx, y + dy, z + dz);
                    Material m = b.getType();
                    if ((m == Material.CAMPFIRE || m == Material.SOUL_CAMPFIRE) && b.getBlockData() instanceof Lightable lt && lt.isLit()) return true;
                    if (m == Material.FIRE || m == Material.LAVA || m == Material.MAGMA_BLOCK) return true;
                }
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ 아이템

    ItemStack warmer() {
        ItemStack it = new ItemStack(Material.MAGMA_CREAM);
        ItemMeta m = it.getItemMeta();
        m.displayName(Component.text("손난로", NamedTextColor.GOLD).decoration(TextDecoration.ITALIC, false));
        m.lore(java.util.List.of(Component.text("우클릭: 체온 +50", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false)));
        m.getPersistentDataContainer().set(warmerKey, PersistentDataType.BYTE, (byte) 1);
        it.setItemMeta(m);
        return it;
    }

    ItemStack soup() {
        ItemStack it = new ItemStack(Material.MUSHROOM_STEW);
        ItemMeta m = it.getItemMeta();
        m.displayName(Component.text("따뜻한 수프", NamedTextColor.GOLD).decoration(TextDecoration.ITALIC, false));
        m.lore(java.util.List.of(Component.text("먹으면 체온 +40", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false)));
        m.getPersistentDataContainer().set(soupKey, PersistentDataType.BYTE, (byte) 1);
        it.setItemMeta(m);
        return it;
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onWarmer(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ItemStack it = e.getItem();
        if (it == null || !it.hasItemMeta() || !it.getItemMeta().getPersistentDataContainer().has(warmerKey)) return;
        e.setCancelled(true);
        Run run = dm.runOf(e.getPlayer());
        if (run == null || !enabled(run)) return;
        add(run, e.getPlayer().getUniqueId(), 50);
        it.setAmount(it.getAmount() - 1);
        e.getPlayer().getWorld().playSound(e.getPlayer().getLocation(), Sound.ITEM_FIRECHARGE_USE, 0.6f, 1.4f);
        e.getPlayer().getWorld().spawnParticle(Particle.FLAME, e.getPlayer().getLocation().add(0, 1, 0), 12, 0.3, 0.4, 0.3, 0.01);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSoup(PlayerItemConsumeEvent e) {
        ItemStack it = e.getItem();
        if (!it.hasItemMeta() || !it.getItemMeta().getPersistentDataContainer().has(soupKey)) return;
        Run run = dm.runOf(e.getPlayer());
        if (run != null) add(run, e.getPlayer().getUniqueId(), 40);
    }
}

package com.fsixel.deruyrpg.general;

import com.fsixel.deruyrpg.dungeon.DungeonHooks;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.Tag;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/**
 * 일일 의뢰: 하루(general.yml timezone 자정 기준)마다 플레이어별 3개, 같은 날엔 같은 의뢰 (날짜+UUID 시드).
 * 완료 즉시 보상 (정수 + 에메랄드). /quests 로 확인.
 */
final class Quests implements Listener, CommandExecutor {

    /** 의뢰 종류: id, 설명 형식, 목표 */
    private record Def(String id, String text, int goal) {
    }

    private static final List<Def> POOL = new ArrayList<>();

    static {
        for (var en : Mastery.NAMES.entrySet()) POOL.add(new Def("kill_" + en.getKey(), en.getValue() + "로 몹 %d마리 처치", 30));
        POOL.add(new Def("kill_any", "적대 몹 %d마리 처치", 60));
        POOL.add(new Def("clear_jungle", "정글 챕터 클리어 %d번", 1));
        POOL.add(new Def("fast_jungle", "정글 챕터 16분 안에 클리어 (%d번)", 1));
        POOL.add(new Def("nodeath_any", "아무 챕터 무사망 클리어 (%d번)", 1));
        POOL.add(new Def("wild_logs", "야생에서 원목 %d개 캐기", 64));
        POOL.add(new Def("wild_ores", "야생에서 광석 %d개 캐기", 24));
        POOL.add(new Def("forge_once", "대장간에서 무기 강화 %d번", 1));
    }

    private final General g;

    Quests(General g) {
        this.g = g;
    }

    private String today() {
        ZoneId z;
        try {
            z = ZoneId.of(g.cfg.getString("timezone", "Asia/Seoul"));
        } catch (Exception e) {
            z = ZoneId.systemDefault();
        }
        return LocalDate.now(z).toString();
    }

    /** 오늘의 의뢰 (결정적: 날짜+UUID). 무기 처치 의뢰는 하루 최대 1개. */
    private List<Def> todays(UUID u) {
        Random r = new Random((today() + u).hashCode());
        List<Def> pool = new ArrayList<>(POOL);
        Collections.shuffle(pool, r);
        List<Def> out = new ArrayList<>();
        boolean weapon = false;
        int n = Math.max(1, Math.min(5, g.cfg.getInt("quests.per-day", 3)));
        for (Def d : pool) {
            boolean w = d.id().startsWith("kill_") && !d.id().equals("kill_any");
            if (w && weapon) continue;
            weapon |= w;
            out.add(d);
            if (out.size() >= n) break;
        }
        return out;
    }

    private void progress(Player p, String id, int add) {
        List<Def> list = todays(p.getUniqueId());
        PlayerStore.Data d = g.store.get(p.getUniqueId());
        String base = "quests." + today() + ".";
        for (Def q : list) {
            if (!q.id().equals(id)) continue;
            int cur = d.getInt(base + q.id(), 0);
            if (cur >= q.goal()) return;
            int now = Math.min(q.goal(), cur + add);
            d.set(base + q.id(), now);
            if (now >= q.goal()) reward(p, q);
            else if (q.goal() >= 10 && now % 10 == 0) p.sendActionBar(General.msg("의뢰: " + String.format(q.text(), q.goal()) + " " + now + "/" + q.goal(), NamedTextColor.YELLOW));
        }
        // 지난 날짜 기록 정리
        for (String day : d.keys("quests")) if (!day.equals(today())) d.set("quests." + day, null);
    }

    private void reward(Player p, Def q) {
        int ess = g.cfg.getInt("quests.reward-essence", 1), em = g.cfg.getInt("quests.reward-emerald", 16);
        if (ess > 0) General.give(p, g.essence("jungle", ess));
        if (em > 0) General.give(p, new ItemStack(Material.EMERALD, em));
        p.sendMessage(General.msg("[의뢰 완료] " + String.format(q.text(), q.goal()) + " → 정수 " + ess + " · 에메랄드 " + em, NamedTextColor.GOLD));
        p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.2f);
    }

    // ------------------------------------------------------------------ 진행 이벤트

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(org.bukkit.event.entity.EntityDeathEvent e) {
        LivingEntity dead = e.getEntity();
        Player p = dead.getKiller();
        if (p == null || dead instanceof Player || com.fsixel.deruyrpg.util.Targets.isSummon(dead)) return;
        String kit = com.fsixel.deruyrpg.util.Items.kitId(p.getInventory().getItemInMainHand());
        if (kit != null) progress(p, "kill_" + kit, 1);
        if (dead instanceof Monster) progress(p, "kill_any", 1);
    }

    void onForge(Player p) {
        progress(p, "forge_once", 1);
    }

    void onDungeon(DungeonHooks.Result r) {
        if (!r.cleared()) return;
        for (UUID u : r.members()) {
            Player p = Bukkit.getPlayer(u);
            if (p == null) continue;
            progress(p, "clear_" + r.chapterId(), 1);
            if (r.chapterId().equals("jungle") && r.totalSeconds() <= 16 * 60) progress(p, "fast_jungle", 1);
            if (r.deaths() == 0) progress(p, "nodeath_any", 1);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (g.worlds.isHub(e.getBlock().getWorld()) || e.getBlock().getWorld().getName().equals(com.fsixel.deruyrpg.dungeon.gen.DungeonWorld.NAME)) return;
        Material m = e.getBlock().getType();
        if (Tag.LOGS.isTagged(m)) progress(e.getPlayer(), "wild_logs", 1);
        else if (m.name().endsWith("_ORE")) progress(e.getPlayer(), "wild_ores", 1);
    }

    @Override
    public boolean onCommand(@NotNull CommandSender s, @NotNull Command cmd, @NotNull String label, @NotNull String[] args) {
        if (!(s instanceof Player p)) return true;
        PlayerStore.Data d = g.store.get(p.getUniqueId());
        p.sendMessage(General.msg("── 오늘의 의뢰 (" + today() + ", 자정 갱신) ──", NamedTextColor.GOLD));
        for (Def q : todays(p.getUniqueId())) {
            int cur = d.getInt("quests." + today() + "." + q.id(), 0);
            boolean done = cur >= q.goal();
            p.sendMessage(General.msg((done ? " ✔ " : " · ") + String.format(q.text(), q.goal()) + "  " + cur + "/" + q.goal(), done ? NamedTextColor.GREEN : NamedTextColor.WHITE));
        }
        p.sendMessage(General.msg(" 보상: 정수 " + g.cfg.getInt("quests.reward-essence", 1) + " · 에메랄드 " + g.cfg.getInt("quests.reward-emerald", 16) + " (의뢰마다)", NamedTextColor.GRAY));
        return true;
    }
}

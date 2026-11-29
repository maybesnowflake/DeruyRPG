package com.fsixel.deruyrpg.general;

import com.fsixel.deruyrpg.dungeon.gen.DungeonWorld;
import com.fsixel.deruyrpg.util.Damage;
import com.fsixel.deruyrpg.util.Items;
import com.fsixel.deruyrpg.util.Targets;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 무기 숙련도: 몹 처치(손에 든 무기) 경험치 → 레벨 1~10. 레벨당 몹 상대 피해 +1% (PvP 미적용).
 * 레벨 L 도달 누적 경험치 = 10 × L × (L-1)  (2레벨 20, 5레벨 200, 10레벨 900).
 */
final class Mastery implements Listener, CommandExecutor {

    static final Map<String, String> NAMES = new LinkedHashMap<>();

    static {
        NAMES.put("sword", "검");
        NAMES.put("spear", "창");
        NAMES.put("mace", "철퇴");
        NAMES.put("axe", "도끼");
        NAMES.put("shield", "방패");
        NAMES.put("trident", "삼지창");
        NAMES.put("bow", "활");
        NAMES.put("crossbow", "쇠뇌");
        NAMES.put("rod", "낚싯대");
    }

    private final General g;

    Mastery(General g) {
        this.g = g;
    }

    private int maxLevel() {
        return Math.max(1, g.cfg.getInt("mastery.max-level", 10));
    }

    static int xpFor(int level) {
        return 10 * level * (level - 1);
    }

    int level(int xp) {
        int l = 1;
        while (l < maxLevel() && xp >= xpFor(l + 1)) l++;
        return l;
    }

    int xp(Player p, String kit) {
        return g.store.get(p.getUniqueId()).getInt("mastery." + kit, 0);
    }

    int levelOf(Player p, @Nullable String kit) {
        return kit == null ? 0 : level(xp(p, kit));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onKill(EntityDeathEvent e) {
        LivingEntity dead = e.getEntity();
        Player p = dead.getKiller();
        if (p == null || dead instanceof Player || dead instanceof ArmorStand || Targets.isSummon(dead)) return;
        String kit = Items.kitId(p.getInventory().getItemInMainHand());
        if (kit == null) return;
        boolean dungeon = dead.getWorld().getName().equals(DungeonWorld.NAME);
        int gain = g.cfg.getInt(dungeon ? "mastery.xp-dungeon-kill" : "mastery.xp-per-kill", dungeon ? 2 : 1);
        if (gain <= 0) return;
        PlayerStore.Data d = g.store.get(p.getUniqueId());
        int before = d.getInt("mastery." + kit, 0);
        int after = before + gain;
        d.set("mastery." + kit, after);
        int lb = level(before), la = level(after);
        if (la > lb) {
            String name = NAMES.getOrDefault(kit, kit);
            p.showTitle(Title.title(Component.text(name + " 숙련도 " + la, NamedTextColor.GOLD),
                    Component.text("몹 상대 피해 +" + Math.round(bonus(la) * 100) + "%", NamedTextColor.GRAY)));
            p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.6f, 1.4f);
            if (la >= maxLevel()) g.ranks.unlock(p, "master_" + kit, name + " 달인");
        }
    }

    double bonus(int level) {
        return Math.max(0, level - 1) * g.cfg.getDouble("mastery.damage-per-level", 0.01);
    }

    /** 몹 상대 피해 보너스 (NORMAL: 보스 체력 보정보다 먼저). */
    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent e) {
        if (Damage.isProbe() || e.getEntity() instanceof Player || !(e.getEntity() instanceof LivingEntity)) return;
        Player p = e.getDamager() instanceof Player pl ? pl
                : e.getDamager() instanceof Projectile pr && pr.getShooter() instanceof Player pl2 ? pl2 : null;
        if (p == null) return;
        int lv = levelOf(p, Items.kitId(p.getInventory().getItemInMainHand()));
        if (lv > 1) e.setDamage(e.getDamage() * (1 + bonus(lv)));
    }

    @Override
    public boolean onCommand(@NotNull CommandSender s, @NotNull Command cmd, @NotNull String label, @NotNull String[] args) {
        if (!(s instanceof Player p)) return true;
        p.sendMessage(General.msg("── 무기 숙련도 (몹 처치로 상승, 레벨당 몹 피해 +1%) ──", NamedTextColor.GOLD));
        for (var en : NAMES.entrySet()) {
            int xp = xp(p, en.getKey()), lv = level(xp);
            String next = lv >= maxLevel() ? "최대" : (xp - xpFor(lv)) + "/" + (xpFor(lv + 1) - xpFor(lv));
            p.sendMessage(General.msg(" " + en.getValue() + "  Lv." + lv + "  (" + next + ")", lv >= maxLevel() ? NamedTextColor.GOLD : NamedTextColor.WHITE));
        }
        return true;
    }
}

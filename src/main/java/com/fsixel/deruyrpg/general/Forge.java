package com.fsixel.deruyrpg.general;

import com.fsixel.deruyrpg.util.Damage;
import com.fsixel.deruyrpg.util.Items;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * 대장간 /forge — 손에 든 RPG 무기를 챕터 정수로 강화 (+1 ~ +5, 실패 없음). 강화당 몹 상대 피해 +3% (PvP 미적용).
 * 강화 수치는 아이템에 기록 → 던전에 그대로 들고 감 (반입 허용).
 */
final class Forge implements Listener, CommandExecutor {

    private final General g;

    Forge(General g) {
        this.g = g;
    }

    int level(@Nullable ItemStack it) {
        if (it == null || !it.hasItemMeta()) return 0;
        Integer v = it.getItemMeta().getPersistentDataContainer().get(g.enhanceKey, PersistentDataType.INTEGER);
        return v == null ? 0 : v;
    }

    private int cost(int nextLevel) {
        return nextLevel * Math.max(1, g.cfg.getInt("forge.cost-per-level", 2));
    }

    private int essenceCount(Player p) {
        int n = 0;
        for (ItemStack it : p.getInventory().getStorageContents()) if (g.isEssence(it)) n += it.getAmount();
        return n;
    }

    private void takeEssence(Player p, int n) {
        ItemStack[] c = p.getInventory().getStorageContents();
        for (int i = 0; i < c.length && n > 0; i++) {
            if (!g.isEssence(c[i])) continue;
            int take = Math.min(n, c[i].getAmount());
            c[i].setAmount(c[i].getAmount() - take);
            n -= take;
        }
        p.getInventory().setStorageContents(c);
    }

    @Override
    public boolean onCommand(@NotNull CommandSender s, @NotNull Command cmd, @NotNull String label, @NotNull String[] args) {
        if (!(s instanceof Player p)) return true;
        if (g.inDungeon(p) || !g.worlds.isHub(p.getWorld())) {
            p.sendMessage(General.msg("대장간은 허브에서만 이용할 수 있습니다 (/hub)", NamedTextColor.RED));
            return true;
        }
        ItemStack it = p.getInventory().getItemInMainHand();
        String kit = Items.kitId(it);
        if (kit == null) {
            p.sendMessage(General.msg("강화할 RPG 무기를 손에 들고 /forge", NamedTextColor.RED));
            return true;
        }
        int lv = level(it), max = Math.max(1, g.cfg.getInt("forge.max-level", 5));
        int have = essenceCount(p);
        if (args.length == 0 || !args[0].equalsIgnoreCase("go")) {
            String line = lv >= max ? "최대 강화입니다" : "+" + (lv + 1) + " 강화 비용: 정수 " + cost(lv + 1) + "개 (보유 " + have + ") — /forge go";
            p.sendMessage(General.msg("[대장간] " + Mastery.NAMES.getOrDefault(kit, kit) + " +" + lv + " · " + line, NamedTextColor.GOLD));
            return true;
        }
        if (lv >= max) {
            p.sendMessage(General.msg("[대장간] 최대 강화입니다", NamedTextColor.GRAY));
            return true;
        }
        int c = cost(lv + 1);
        if (have < c) {
            p.sendMessage(General.msg("[대장간] 정수가 부족합니다 (" + c + "개 필요, 보유 " + have + ") — 던전 클리어 보상", NamedTextColor.RED));
            return true;
        }
        takeEssence(p, c);
        set(it, lv + 1);
        p.getInventory().setItemInMainHand(it);
        p.playSound(p.getLocation(), Sound.BLOCK_SMITHING_TABLE_USE, 1f, 1f);
        p.playSound(p.getLocation(), Sound.BLOCK_ANVIL_USE, 0.6f, 1.3f);
        p.sendMessage(General.msg("[대장간] 강화 성공! +" + (lv + 1) + " (몹 상대 피해 +" + Math.round(bonus(lv + 1) * 100) + "%)", NamedTextColor.GREEN));
        g.quests.onForge(p);
        return true;
    }

    private double bonus(int lv) {
        return lv * g.cfg.getDouble("forge.damage-per-level", 0.03);
    }

    private void set(ItemStack it, int lv) {
        ItemMeta m = it.getItemMeta();
        m.getPersistentDataContainer().set(g.enhanceKey, PersistentDataType.INTEGER, lv);
        List<Component> lore = m.lore() != null ? new ArrayList<>(m.lore()) : new ArrayList<>();
        lore.removeIf(c -> net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(c).startsWith("강화 +"));
        lore.add(Component.text("강화 +" + lv + " (몹 상대 피해 +" + Math.round(bonus(lv) * 100) + "%)", NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false));
        m.lore(lore);
        it.setItemMeta(m);
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent e) {
        if (Damage.isProbe() || e.getEntity() instanceof Player || !(e.getEntity() instanceof LivingEntity)) return;
        Player p = e.getDamager() instanceof Player pl ? pl
                : e.getDamager() instanceof Projectile pr && pr.getShooter() instanceof Player pl2 ? pl2 : null;
        if (p == null) return;
        int lv = level(p.getInventory().getItemInMainHand());
        if (lv > 0) e.setDamage(e.getDamage() * (1 + bonus(lv)));
    }
}

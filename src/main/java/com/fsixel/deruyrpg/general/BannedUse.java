package com.fsixel.deruyrpg.general;

import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.entity.ThrowableProjectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityResurrectEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.EnumSet;
import java.util.Set;

/**
 * 반입 금지 = 던전 안에서 사용 금지. 밖에서 가져온 회복 소모품(general.yml dungeon.banned-items)은
 * 인벤토리에 그대로 있지만 먹기·던지기·불사의 토템 발동이 막힘. 던전 상점에서 산 물건(태그)은 사용 가능.
 */
final class BannedUse implements Listener {

    private final General g;
    private final NamespacedKey dungeonItem;

    BannedUse(General g) {
        this.g = g;
        this.dungeonItem = new NamespacedKey(g.plugin, "dungeon_item"); // DungeonContent.itemKey 와 같은 키
    }

    private Set<Material> list() {
        Set<Material> out = EnumSet.noneOf(Material.class);
        for (String s : g.cfg.getStringList("dungeon.banned-items")) {
            Material m = Material.matchMaterial(s);
            if (m != null) out.add(m);
        }
        return out;
    }

    boolean isBanned(@Nullable ItemStack it) {
        if (it == null || !list().contains(it.getType())) return false;
        return !(it.hasItemMeta() && it.getItemMeta().getPersistentDataContainer().has(dungeonItem));
    }

    private void deny(Player p) {
        p.sendActionBar(General.msg("밖에서 가져온 회복 소모품은 던전에서 쓸 수 없습니다", NamedTextColor.RED));
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onEat(PlayerItemConsumeEvent e) {
        if (g.inDungeon(e.getPlayer()) && isBanned(e.getItem())) {
            e.setCancelled(true);
            deny(e.getPlayer());
        }
    }

    /** 던지기 전에 막음 (발사 취소는 아이템이 소모될 수 있어서 우클릭 단계에서). */
    @EventHandler(priority = EventPriority.LOW)
    public void onUse(org.bukkit.event.player.PlayerInteractEvent e) {
        if (e.getItem() == null || !g.inDungeon(e.getPlayer()) || !isBanned(e.getItem())) return;
        Material m = e.getItem().getType();
        if (m == Material.SPLASH_POTION || m == Material.LINGERING_POTION || m == Material.ENDER_PEARL) {
            e.setUseItemInHand(org.bukkit.event.Event.Result.DENY);
            deny(e.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onThrow(ProjectileLaunchEvent e) {
        if (!(e.getEntity().getShooter() instanceof Player p) || !(e.getEntity() instanceof ThrowableProjectile tp)) return;
        if (g.inDungeon(p) && isBanned(tp.getItem())) {
            e.setCancelled(true);
            deny(p);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onTotem(EntityResurrectEvent e) {
        if (!(e.getEntity() instanceof Player p) || !g.inDungeon(p) || e.getHand() == null) return;
        if (isBanned(p.getInventory().getItem(e.getHand()))) e.setCancelled(true);
    }
}

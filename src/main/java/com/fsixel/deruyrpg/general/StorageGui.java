package com.fsixel.deruyrpg.general;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/**
 * 개인 보관함 /storage — 54칸, 플레이어 데이터에 저장 (야생 초기화·던전과 무관하게 영구).
 * 기본은 허브에서만 열림 (general.yml storage-only-in-hub).
 */
final class StorageGui implements Listener, CommandExecutor {

    static final int SIZE = 54;
    private final General g;

    private static final class Holder implements InventoryHolder {
        final UUID owner;
        Inventory inv;

        Holder(UUID owner) {
            this.owner = owner;
        }

        @Override
        public @NotNull Inventory getInventory() {
            return inv;
        }
    }

    StorageGui(General g) {
        this.g = g;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender s, @NotNull Command cmd, @NotNull String label, @NotNull String[] args) {
        if (!(s instanceof Player p)) return true;
        if (g.inDungeon(p)) {
            p.sendMessage(General.msg("던전 안에서는 보관함을 열 수 없습니다", NamedTextColor.RED));
            return true;
        }
        if (g.cfg.getBoolean("storage-only-in-hub", true) && !g.worlds.isHub(p.getWorld()) && !p.hasPermission("deruyrpg.admin")) {
            p.sendMessage(General.msg("보관함은 허브에서만 열 수 있습니다 (/hub)", NamedTextColor.RED));
            return true;
        }
        // 관리자: /storage <플레이어> 로 다른 사람 보관함 보기 (온라인만)
        UUID owner = p.getUniqueId();
        if (args.length >= 1 && p.hasPermission("deruyrpg.admin")) {
            Player o = Bukkit.getPlayerExact(args[0]);
            if (o == null) {
                p.sendMessage(General.msg("접속 중인 플레이어만", NamedTextColor.RED));
                return true;
            }
            owner = o.getUniqueId();
        }
        open(p, owner);
        return true;
    }

    private void open(Player viewer, UUID owner) {
        // 같은 보관함이 이미 열려 있으면 그 창을 공유 (중복 저장으로 아이템 복사 방지)
        for (Player other : Bukkit.getOnlinePlayers()) {
            if (other.getOpenInventory().getTopInventory().getHolder() instanceof Holder h && h.owner.equals(owner)) {
                viewer.openInventory(h.inv);
                return;
            }
        }
        Holder h = new Holder(owner);
        h.inv = Bukkit.createInventory(h, SIZE, Component.text("개인 보관함"));
        h.inv.setContents(g.store.get(owner).items("storage", SIZE));
        viewer.openInventory(h.inv);
    }

    /** 종료·리로드 전: 열린 보관함 내용을 저장하고 창을 닫음 (닫기 이벤트에 기대지 않음). */
    void flushAll() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            Inventory top = p.getOpenInventory().getTopInventory();
            if (top.getHolder() instanceof Holder h) {
                g.store.get(h.owner).setItems("storage", top.getContents());
                p.closeInventory();
            }
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent e) {
        if (!(e.getInventory().getHolder() instanceof Holder h)) return;
        ItemStack[] c = e.getInventory().getContents();
        g.store.get(h.owner).setItems("storage", c);
    }
}

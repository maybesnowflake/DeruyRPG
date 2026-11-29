package com.fsixel.deruyrpg.general;

import com.fsixel.deruyrpg.DeruyRPG;
import com.fsixel.deruyrpg.dungeon.DungeonHooks;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.Listener;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.util.*;

/**
 * 일반 모드: 허브·야생·보관함·파티·대기열·숙련도·대장간·의뢰·랭킹. 설정 general.yml.
 * 던전과는 DungeonHooks 로만 연결 (나중에 던전 서버 분리 시 이 경계가 서버 간 메시지가 됨).
 */
public final class General implements DungeonHooks {

    final DeruyRPG plugin;
    final File cfgFile;
    YamlConfiguration cfg;
    final PlayerStore store;
    final NamespacedKey essenceKey, enhanceKey;

    final Worlds worlds;
    final StorageGui storage;
    final PartyManager parties;
    final DungeonQueue queue;
    final Mastery mastery;
    final Forge forge;
    final Quests quests;
    final Ranks ranks;
    final BannedUse banned;

    public General(DeruyRPG plugin) {
        this.plugin = plugin;
        this.cfgFile = new File(plugin.getDataFolder(), "general.yml");
        if (!cfgFile.exists()) plugin.saveResource("general.yml", false);
        this.cfg = YamlConfiguration.loadConfiguration(cfgFile);
        this.essenceKey = new NamespacedKey(plugin, "essence");
        this.enhanceKey = new NamespacedKey(plugin, "enhance");
        this.store = new PlayerStore(plugin);
        this.worlds = new Worlds(this);
        this.storage = new StorageGui(this);
        this.parties = new PartyManager(this);
        this.queue = new DungeonQueue(this, new LocalTransport(plugin));
        this.mastery = new Mastery(this);
        this.forge = new Forge(this);
        this.quests = new Quests(this);
        this.ranks = new Ranks(this);
        this.banned = new BannedUse(this);
        for (Listener l : List.of(store, worlds, storage, parties, mastery, forge, quests, ranks, banned)) {
            plugin.getServer().getPluginManager().registerEvents(l, plugin);
        }
        command("hub", worlds);
        command("wild", worlds);
        command("storage", storage);
        command("party", parties);
        command("pc", parties);
        command("mastery", mastery);
        command("forge", forge);
        command("quests", quests);
        command("rank", ranks);
        command("title", ranks);
        command("general", (s, c, l, a) -> {
            if (!s.hasPermission("deruyrpg.admin")) return true;
            reload();
            s.sendMessage(Component.text("general.yml 다시 읽음", NamedTextColor.GREEN));
            return true;
        });
        plugin.dungeons().setHooks(this);
    }

    private void command(String name, CommandExecutor ex) {
        PluginCommand c = plugin.getCommand(name);
        if (c == null) {
            plugin.getLogger().warning("plugin.yml 에 명령어 없음: " + name);
            return;
        }
        c.setExecutor(ex);
        if (ex instanceof TabCompleter tc) c.setTabCompleter(tc);
    }

    public void reload() {
        cfg = YamlConfiguration.loadConfiguration(cfgFile);
        worlds.reload();
    }

    void saveCfg() {
        try {
            cfg.save(cfgFile);
        } catch (IOException e) {
            plugin.getLogger().warning("general.yml 저장 실패: " + e);
        }
    }

    public void shutdown() {
        queue.shutdown();
        storage.flushAll();
        store.shutdown();
    }

    public PlayerStore store() {
        return store;
    }

    boolean inDungeon(Player p) {
        return plugin.dungeons().inDungeon(p.getUniqueId());
    }

    // ================================================================== 강화 재료 (챕터 정수)

    ItemStack essence(String chapterId, int n) {
        String name = cfg.getString("rewards.essence." + chapterId, chapterId + " 정수");
        ItemStack it = new ItemStack(Material.ECHO_SHARD, Math.max(1, n));
        ItemMeta m = it.getItemMeta();
        m.displayName(Component.text(name, NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false));
        m.lore(List.of(Component.text("대장간(/forge) 무기 강화 재료", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false)));
        m.getPersistentDataContainer().set(essenceKey, PersistentDataType.STRING, chapterId);
        it.setItemMeta(m);
        return it;
    }

    boolean isEssence(@Nullable ItemStack it) {
        return it != null && it.hasItemMeta() && it.getItemMeta().getPersistentDataContainer().has(essenceKey);
    }

    static void give(Player p, ItemStack it) {
        for (ItemStack left : p.getInventory().addItem(it).values()) p.getWorld().dropItem(p.getLocation(), left);
    }

    static Component msg(String s, NamedTextColor c) {
        return Component.text(s, c);
    }

    // ================================================================== DungeonHooks

    @Override
    public org.bukkit.Location returnLocation() {
        return worlds.hubSpawn();
    }

    /**
     * 반입 금지 물품(회복 소모품 등)은 옮기지 않고 그대로 두되 던전 안에서 사용 금지 (BannedUse).
     * 인벤토리를 옮기면 서버 중단 시 복사·유실 창이 생기므로, 사용만 막는 방식.
     */
    @Override
    public void beforeEnter(Player p) {
        int n = 0;
        for (ItemStack it : p.getInventory().getContents()) if (banned.isBanned(it)) n += it.getAmount();
        if (n > 0) p.sendMessage(msg("[던전] 가져온 회복 소모품 " + n + "개는 던전 안에서 쓸 수 없습니다 (던전 상점 물품만 사용 가능)", NamedTextColor.GRAY));
    }

    @Override
    public void runEnded(Result r) {
        if (r.cleared()) {
            int per = cfg.getInt("rewards.per-clear", 3) + (r.deaths() == 0 ? cfg.getInt("rewards.no-death-bonus", 1) : 0);
            for (UUID u : r.members()) {
                Player p = Bukkit.getPlayer(u);
                if (p == null) continue;
                give(p, essence(r.chapterId(), per));
                p.sendMessage(msg("[던전] 클리어 보상: " + cfg.getString("rewards.essence." + r.chapterId(), r.chapterId() + " 정수")
                        + " " + per + "개" + (r.deaths() == 0 ? " (무사망 보너스 포함)" : ""), NamedTextColor.GOLD));
            }
        }
        ranks.record(r);
        quests.onDungeon(r);
        parties.afterDungeon(r.members());
    }
}

package com.fsixel.deruyrpg.general;

import com.fsixel.deruyrpg.dungeon.DungeonHooks;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.time.LocalDate;
import java.util.*;

/**
 * 랭킹·칭호. ranks.yml: 밸런스 버전 → 챕터 → 인원 → 상위 기록 (클리어 시간 오름차순).
 * 인원·밸런스 버전별로 분리 (general.yml ranks.balance-version 을 올리면 새 시즌).
 * 칭호: 첫 클리어 "정복자", 무사망, 숙련도 최대 "달인", 순위 기록 "기록 보유자" — /title 로 선택, 채팅 앞에 표시.
 */
final class Ranks implements Listener, CommandExecutor, TabCompleter {

    private final General g;
    private final File file;
    private final YamlConfiguration yml;
    /** 채팅 칭호 (비동기 채팅 스레드에서 읽음 → 메인 스레드에서만 갱신) */
    private final Map<UUID, Component> chatTag = new java.util.concurrent.ConcurrentHashMap<>();

    Ranks(General g) {
        this.g = g;
        this.file = new File(g.plugin.getDataFolder(), "ranks.yml");
        this.yml = YamlConfiguration.loadConfiguration(file);
        for (Player p : Bukkit.getOnlinePlayers()) refresh(p);
    }

    private void refresh(Player p) {
        PlayerStore.Data d = g.store.get(p.getUniqueId());
        String sel = d.getString("title-selected");
        String label = sel == null ? null : d.getString("titles." + sel);
        if (label == null) chatTag.remove(p.getUniqueId());
        else chatTag.put(p.getUniqueId(), Component.text("[" + label + "] ", NamedTextColor.LIGHT_PURPLE));
    }

    @EventHandler
    public void onJoin(org.bukkit.event.player.PlayerJoinEvent e) {
        refresh(e.getPlayer());
    }

    @EventHandler
    public void onQuit(org.bukkit.event.player.PlayerQuitEvent e) {
        chatTag.remove(e.getPlayer().getUniqueId());
    }

    private String ver() {
        return "v" + g.cfg.getInt("ranks.balance-version", 1);
    }

    private void save() {
        String text = yml.saveToString();
        g.store.write(() -> { // 단일 쓰기 줄 → 스냅샷 순서대로 기록
            try {
                java.nio.file.Files.writeString(file.toPath(), text);
            } catch (IOException e) {
                g.plugin.getLogger().warning("ranks.yml 저장 실패: " + e);
            }
        });
    }

    void record(DungeonHooks.Result r) {
        if (r.stopped() || !r.cleared() || r.members().isEmpty()) return;
        for (UUID u : r.members()) {
            Player p = Bukkit.getPlayer(u);
            if (p == null) continue;
            unlock(p, "conqueror_" + r.chapterId(), r.chapterName() + " 정복자");
            if (r.deaths() == 0) unlock(p, "nodeath_" + r.chapterId(), r.chapterName() + " 무사망");
        }
        String path = ver() + "." + r.chapterId() + "." + r.startSize();
        List<Map<?, ?>> list = new ArrayList<>(yml.getMapList(path));
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("time", r.totalSeconds());
        e.put("deaths", r.deaths());
        e.put("names", String.join(", ", r.startNames()));
        e.put("date", LocalDate.now().toString());
        list.add(e);
        list.sort(Comparator.comparingLong(m -> ((Number) m.get("time")).longValue()));
        int top = Math.max(1, g.cfg.getInt("ranks.top", 5));
        int pos = list.indexOf(e) + 1;
        while (list.size() > top) list.removeLast();
        yml.set(path, list);
        save();
        if (pos >= 1 && pos <= top) {
            Component m = General.msg("[랭킹] " + r.chapterName() + " " + r.startSize() + "인 " + pos + "위 — " + mmss(r.totalSeconds()) + " (" + e.get("names") + ")", NamedTextColor.GOLD);
            Bukkit.broadcast(m);
            if (pos == 1) for (UUID u : r.members()) {
                Player p = Bukkit.getPlayer(u);
                if (p != null) unlock(p, "record_" + r.chapterId(), r.chapterName() + " 기록 보유자");
            }
        }
    }

    /** 아레나 레이팅 순위표 (ranks.yml arena.<버전>.<uuid> = {name, rating}). */
    void arenaRecord(UUID u, int rating) {
        String path = "arena." + ver() + "." + u;
        yml.set(path + ".name", Bukkit.getOfflinePlayer(u).getName());
        yml.set(path + ".rating", rating);
        save();
        Player p = Bukkit.getPlayer(u);
        if (p != null && rating >= 1200) unlock(p, "arena_1200", "결투가");
    }

    void arenaTop(CommandSender s) {
        ConfigurationSection sec = yml.getConfigurationSection("arena." + ver());
        s.sendMessage(General.msg("── 아레나 레이팅 (" + ver() + ") ──", NamedTextColor.GOLD));
        if (sec == null) {
            s.sendMessage(General.msg(" 기록 없음", NamedTextColor.GRAY));
            return;
        }
        List<String> ids = new ArrayList<>(sec.getKeys(false));
        ids.sort((x, y) -> Integer.compare(sec.getInt(y + ".rating"), sec.getInt(x + ".rating")));
        int i = 1;
        for (String id : ids.subList(0, Math.min(10, ids.size()))) {
            s.sendMessage(General.msg(" " + (i++) + ". " + sec.getString(id + ".name") + "  " + sec.getInt(id + ".rating"), NamedTextColor.WHITE));
        }
    }

    void unlock(Player p, String id, String label) {
        PlayerStore.Data d = g.store.get(p.getUniqueId());
        if (d.getString("titles." + id) != null) return;
        d.set("titles." + id, label);
        p.sendMessage(General.msg("[칭호] 「" + label + "」 획득 — /title 로 달기", NamedTextColor.LIGHT_PURPLE));
        p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.6f, 1.6f);
    }

    private static String mmss(long s) {
        return (s / 60) + ":" + String.format("%02d", s % 60);
    }

    /** 채팅 앞에 선택한 칭호. 다른 채팅 플러그인이 렌더러를 바꾸면 그쪽이 우선될 수 있음. */
    @EventHandler(priority = EventPriority.LOW)
    public void onChat(AsyncChatEvent e) {
        Component tag = chatTag.get(e.getPlayer().getUniqueId());
        if (tag == null) return;
        ChatRenderer base = e.renderer();
        e.renderer((src, name, msg, viewer) -> tag.append(base.render(src, name, msg, viewer)));
    }

    @Override
    public boolean onCommand(@NotNull CommandSender s, @NotNull Command cmd, @NotNull String label, @NotNull String[] args) {
        if (cmd.getName().equals("rank")) {
            String ch = args.length >= 1 ? args[0] : "jungle";
            ConfigurationSection sec = yml.getConfigurationSection(ver() + "." + ch);
            s.sendMessage(General.msg("── " + ch + " 랭킹 (" + ver() + ", 인원별) ──", NamedTextColor.GOLD));
            if (sec == null) {
                s.sendMessage(General.msg(" 기록 없음", NamedTextColor.GRAY));
                return true;
            }
            List<String> sizes = new ArrayList<>(sec.getKeys(false));
            sizes.sort(Comparator.comparingInt(Integer::parseInt));
            for (String size : sizes) {
                s.sendMessage(General.msg(" " + size + "인", NamedTextColor.YELLOW));
                int i = 1;
                for (Map<?, ?> m : sec.getMapList(size)) {
                    s.sendMessage(General.msg("  " + (i++) + ". " + mmss(((Number) m.get("time")).longValue()) + "  사망 " + m.get("deaths") + "  " + m.get("names") + "  (" + m.get("date") + ")", NamedTextColor.WHITE));
                }
            }
            return true;
        }
        // title
        if (!(s instanceof Player p)) return true;
        PlayerStore.Data d = g.store.get(p.getUniqueId());
        Set<String> owned = d.keys("titles");
        if (args.length == 0 || args[0].equalsIgnoreCase("list")) {
            if (owned.isEmpty()) {
                p.sendMessage(General.msg("칭호 없음 — 챕터 클리어·무사망·숙련도 최대·랭킹 1위로 획득", NamedTextColor.GRAY));
                return true;
            }
            p.sendMessage(General.msg("── 내 칭호 (/title set <id> · /title off) ──", NamedTextColor.LIGHT_PURPLE));
            for (String id : owned) p.sendMessage(General.msg(" " + id + " → 「" + d.getString("titles." + id) + "」", NamedTextColor.WHITE));
            return true;
        }
        if (args[0].equalsIgnoreCase("off")) {
            d.set("title-selected", null);
            refresh(p);
            p.sendMessage(General.msg("칭호를 뗐습니다", NamedTextColor.GRAY));
        } else if (args[0].equalsIgnoreCase("set") && args.length >= 2 && owned.contains(args[1])) {
            d.set("title-selected", args[1]);
            refresh(p);
            p.sendMessage(General.msg("칭호: 「" + d.getString("titles." + args[1]) + "」", NamedTextColor.LIGHT_PURPLE));
        } else {
            p.sendMessage(General.msg("/title list · set <id> · off", NamedTextColor.RED));
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender s, @NotNull Command cmd, @NotNull String label, @NotNull String[] args) {
        if (cmd.getName().equals("rank")) return args.length == 1 ? new ArrayList<>(g.plugin.dungeons().chapterIds()) : List.of();
        if (args.length == 1) return List.of("list", "set", "off");
        if (args.length == 2 && args[0].equalsIgnoreCase("set") && s instanceof Player p) {
            return new ArrayList<>(g.store.get(p.getUniqueId()).keys("titles"));
        }
        return List.of();
    }
}

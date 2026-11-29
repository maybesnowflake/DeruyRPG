package com.fsixel.deruyrpg.general;

import org.bukkit.Bukkit;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 플레이어별 영구 데이터 (plugins/DeruyRPG/players/&lt;uuid&gt;.yml): 보관함·던전 임시 보관·숙련도·의뢰·칭호.
 * 접속 전(비동기 로그인 단계)에 읽고, 변경분은 5분마다·퇴장 시 비동기로, 서버 종료 시 동기로 저장.
 * 아이템은 Paper 바이트 직렬화(base64) — 버전이 바뀌어도 데이터 변환기로 읽힘.
 */
public final class PlayerStore implements Listener {

    public static final class Data {
        final UUID id;
        final YamlConfiguration y;
        volatile boolean dirty;

        Data(UUID id, YamlConfiguration y) {
            this.id = id;
            this.y = y;
        }

        public UUID id() {
            return id;
        }

        public int getInt(String path, int def) {
            return y.getInt(path, def);
        }

        public long getLong(String path, long def) {
            return y.getLong(path, def);
        }

        public @Nullable String getString(String path) {
            return y.getString(path);
        }

        public List<String> getStringList(String path) {
            return y.getStringList(path);
        }

        public Set<String> keys(String path) {
            var s = y.getConfigurationSection(path);
            return s == null ? Set.of() : s.getKeys(false);
        }

        public void set(String path, @Nullable Object value) {
            y.set(path, value);
            dirty = true;
        }

        /** 아이템 배열 (빈 칸 null 유지). */
        public ItemStack[] items(String path, int size) {
            ItemStack[] out = new ItemStack[size];
            List<String> l = y.getStringList(path);
            for (int i = 0; i < Math.min(size, l.size()); i++) {
                String s = l.get(i);
                if (s == null || s.isEmpty()) continue;
                try {
                    out[i] = ItemStack.deserializeBytes(Base64.getDecoder().decode(s));
                } catch (Exception ignored) {
                }
            }
            return out;
        }

        public void setItems(String path, ItemStack[] items) {
            List<String> l = new ArrayList<>(items.length);
            for (ItemStack it : items) {
                l.add(it == null || it.getType().isAir() ? "" : Base64.getEncoder().encodeToString(it.serializeAsBytes()));
            }
            set(path, l);
        }
    }

    private final Plugin plugin;
    private final File dir;
    private final Map<UUID, Data> cache = new ConcurrentHashMap<>();
    /** 쓰기는 한 줄로 (같은 파일 저장 순서 보장) */
    private final java.util.concurrent.ExecutorService writer = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "DeruyRPG-PlayerStore");
        t.setDaemon(true);
        return t;
    });

    public PlayerStore(Plugin plugin) {
        this.plugin = plugin;
        this.dir = new File(plugin.getDataFolder(), "players");
        dir.mkdirs();
        for (var p : Bukkit.getOnlinePlayers()) get(p.getUniqueId()); // /reload 대비
        Bukkit.getScheduler().runTaskTimer(plugin, () -> saveDirty(true), 6000, 6000);
    }

    private File file(UUID id) {
        return new File(dir, id + ".yml");
    }

    private Data load(UUID id) {
        YamlConfiguration y = new YamlConfiguration();
        File f = file(id);
        if (f.exists()) {
            try {
                y.load(f);
            } catch (IOException | InvalidConfigurationException e) {
                plugin.getLogger().warning("플레이어 데이터 읽기 실패 " + id + ": " + e + " — 원본은 .broken 으로 보존");
                try {
                    Files.copy(f.toPath(), new File(dir, id + ".yml.broken").toPath(), StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException ignored) {
                }
            }
        }
        return new Data(id, y);
    }

    /** 캐시에 없으면 동기로 읽음 (오프라인 플레이어 등). */
    public Data get(UUID id) {
        return cache.computeIfAbsent(id, this::load);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPreLogin(AsyncPlayerPreLoginEvent e) {
        if (e.getLoginResult() == AsyncPlayerPreLoginEvent.Result.ALLOWED) cache.computeIfAbsent(e.getUniqueId(), this::load);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        // 다른 MONITOR 리스너(파티·던전 정리)가 끝난 다음 틱에 저장·해제
        Bukkit.getScheduler().runTask(plugin, () -> {
            Data d = cache.get(id);
            if (d == null) return;
            save(d, true);
            // 쓰기가 끝난 뒤에야 캐시에서 뺌 (그 전에 재접속하면 캐시의 최신 데이터를 그대로 씀)
            writer.execute(() -> Bukkit.getScheduler().runTask(plugin, () -> {
                if (Bukkit.getPlayer(id) == null && !d.dirty) cache.remove(id, d);
            }));
        });
    }

    private void save(Data d, boolean async) {
        if (!d.dirty) return;
        d.dirty = false;
        String text = d.y.saveToString(); // 스냅샷은 메인 스레드에서
        File f = file(d.id);
        Runnable write = () -> {
            try {
                File tmp = new File(dir, d.id + "." + System.nanoTime() + ".tmp"); // 저장이 겹쳐도 임시 파일 충돌 없음
                Files.writeString(tmp.toPath(), text, StandardCharsets.UTF_8);
                Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                d.dirty = true;
                plugin.getLogger().warning("플레이어 데이터 저장 실패 " + d.id + ": " + e);
            }
        };
        if (async) writer.execute(write);
        else write.run();
    }

    public void saveDirty(boolean async) {
        for (Data d : cache.values()) save(d, async);
    }

    /** 다른 파일 쓰기도 같은 순서 보장 줄에 (예: ranks.yml). */
    void write(Runnable r) {
        writer.execute(r);
    }

    /** 서버 종료: 전부 동기 저장. */
    public void shutdown() {
        writer.shutdown();
        try {
            writer.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS); // 대기 중인 비동기 저장 먼저
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        saveDirty(false);
    }
}

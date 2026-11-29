package com.fsixel.deruyrpg.general;

import com.fsixel.deruyrpg.dungeon.gen.DungeonWorld;
import com.fsixel.deruyrpg.util.Targets;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.*;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.player.*;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 허브(고정·보호) / 야생(자원) 월드, /hub · /wild, 월드별 PvP 규칙 (무기 스킬 포함).
 */
final class Worlds implements Listener, CommandExecutor, TabCompleter {

    private final General g;
    private World hub;
    /** 허브를 명시적으로 정했는지 (hub-world 또는 /hub set). 안 정했으면 기본 월드를 허브로 '이동용'으로만 쓰고 보호·PvP 규칙은 적용 안 함 — 기존 야생 서버가 갑자기 보호되는 사고 방지 */
    private boolean hubConfigured;
    private @Nullable World wild;
    private final Map<UUID, Long> wildCd = new HashMap<>();
    private final Set<UUID> searching = new HashSet<>();

    Worlds(General g) {
        this.g = g;
        reload();
        // 무기 스킬의 대상 판정에 PvP 규칙 적용 (피해·끌어오기·넉백 모두 isEnemy 경유) — 두 사람 규칙은 General.pvpBetween
        Targets.pvpAllowed = this::pvp;
    }

    void reload() {
        String hn = g.state.getString("hub-world", g.cfg.getString("hub-world", ""));
        World h = hn == null || hn.isBlank() ? null : Bukkit.getWorld(hn);
        hub = h != null ? h : Bukkit.getWorlds().getFirst();
        hubConfigured = h != null;
        // 바닐라 월드 PvP 플래그가 꺼져 있으면 이벤트 전에 막혀 규칙이 안 먹음 → 관리 월드는 켜고 플러그인 규칙으로 판정
        if (hubConfigured) hub.setPVP(true);
        if (!hubConfigured) g.plugin.getLogger().info("[일반 모드] 허브 월드 미설정 — /hub set 하면 허브 보호·PvP 규칙이 켜집니다");
        String wn = g.cfg.getString("wild-world", "deruyrpg_wild");
        if (wn != null && !wn.isBlank()) {
            wild = Bukkit.getWorld(wn);
            if (wild != null) wild.setPVP(true);
            if (wild == null) {
                if (!startupDone) runPendingWildReset(wn); // 월드를 불러오기 전에만
                wild = new WorldCreator(wn).createWorld();
                finishWildReset();
                if (wild != null) wild.setPVP(true);
            }
        }
        startupDone = true;
    }

    World hub() {
        return hub;
    }

    boolean isHub(World w) {
        return w.equals(hub);
    }

    Location hubSpawn() {
        Location l = g.getLoc("hub-spawn");
        return l != null && l.getWorld() != null ? l : hub.getSpawnLocation();
    }

    /** 이 월드에서 플레이어 간 피해·강제 이동이 허용되는지. */
    boolean pvp(World w) {
        String n = w.getName();
        if (g.cfg.isSet("pvp.worlds." + n)) return g.cfg.getBoolean("pvp.worlds." + n);
        if (hubConfigured && w.equals(hub)) return g.cfg.getBoolean("pvp.hub", false);
        if (wild != null && w.equals(wild)) return g.cfg.getBoolean("pvp.wild", false);
        if (n.equals(DungeonWorld.NAME)) return g.cfg.getBoolean("pvp.dungeon", false);
        return w.getPVP();
    }

    // ================================================================== 야생 시즌 초기화
    // 상태(state.yml wild.*): season = 현재 시즌, reset.state = none | requested | backedup | failed
    // 서버 시작 → 야생을 불러오기 전: requested 면 폴더를 backups/ 로 옮김(→ backedup) → 새로 생성(→ none, season+1).
    // 중간에 꺼져도 다음 시작에서 이어서 진행, 생성 실패 시 백업을 되돌림.

    private boolean startupDone;

    int season() {
        return g.state.getInt("wild.season", 1);
    }

    private void runPendingWildReset(String wn) {
        String st = g.state.getString("wild.reset.state", "none");
        if (!st.equals("requested")) return;
        java.io.File dir = new java.io.File(Bukkit.getWorldContainer(), wn);
        java.io.File backups = new java.io.File(g.plugin.getDataFolder(), "backups");
        backups.mkdirs();
        java.io.File dest = new java.io.File(backups, wn + "-season" + season() + "-" + System.currentTimeMillis());
        try {
            boolean moved = dir.exists();
            if (moved) java.nio.file.Files.move(dir.toPath(), dest.toPath());
            g.state.set("wild.reset.backup", moved ? dest.getAbsolutePath() : null);
            g.state.set("wild.reset.state", "backedup");
            g.saveState();
            g.plugin.getLogger().info("[야생 초기화] 이전 야생 백업: " + dest);
        } catch (java.io.IOException e) {
            g.state.set("wild.reset.state", "failed");
            g.saveState();
            g.plugin.getLogger().severe("[야생 초기화] 백업 실패 — 초기화 중단, 기존 야생 유지: " + e);
        }
    }

    private void finishWildReset() {
        if (!"backedup".equals(g.state.getString("wild.reset.state"))) return;
        if (wild == null) { // 생성 실패 → 백업 되돌림
            String b = g.state.getString("wild.reset.backup");
            String wn = g.cfg.getString("wild-world", "deruyrpg_wild");
            try {
                if (b != null) java.nio.file.Files.move(new java.io.File(b).toPath(), new java.io.File(Bukkit.getWorldContainer(), wn).toPath());
                wild = new WorldCreator(wn).createWorld();
            } catch (Exception e) {
                g.plugin.getLogger().severe("[야생 초기화] 생성·복원 실패: " + e + " — 백업: " + b);
            }
            g.state.set("wild.reset.state", "failed");
        } else {
            g.state.set("wild.season", g.state.getInt("wild.reset.target", season() + 1));
            g.state.set("wild.reset.state", "none");
            g.plugin.getLogger().info("[야생 초기화] 새 시즌 " + season() + " 야생 생성 완료");
        }
        g.saveState();
    }

    void resetCommand(CommandSender s, String[] a) {
        String st = g.state.getString("wild.reset.state", "none");
        if (a.length >= 2 && a[1].equalsIgnoreCase("cancel")) {
            if (st.equals("requested")) {
                g.state.set("wild.reset.state", "none");
                g.saveState();
                s.sendMessage(General.msg("야생 초기화 예약 취소", NamedTextColor.GREEN));
            }
            return;
        }
        if (a.length >= 3 && a[1].equalsIgnoreCase("confirm") && a[2].equals(String.valueOf(season()))) {
            g.state.set("wild.reset.state", "requested");
            g.state.set("wild.reset.target", season() + 1);
            g.saveState();
            s.sendMessage(General.msg("예약됨 — 다음 서버 시작 때 야생 시즌 " + season() + " → " + (season() + 1) + " (이전 야생은 plugins/DeruyRPG/backups/ 에 보관)", NamedTextColor.GOLD));
            Bukkit.broadcast(General.msg("[공지] 다음 서버 재시작 때 야생이 초기화됩니다 — 야생의 건축물·상자는 사라집니다. 필요한 물건은 /storage 보관함으로", NamedTextColor.GOLD));
            return;
        }
        s.sendMessage(General.msg("현재 야생 시즌 " + season() + " · 상태 " + st + "\n다음 서버 시작 때 야생을 새로 만듭니다 (야생의 건축물·상자 모두 사라짐, 백업은 보관).\n확인: /general wildreset confirm " + season() + "  ·  취소: /general wildreset cancel", NamedTextColor.YELLOW));
    }

    /** 이전 시즌 야생에 있던 사람·리스폰 지점 → 허브. 야생에 들어올 때 시즌 기록. */
    @EventHandler
    public void onSeasonJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (wild == null) return;
        PlayerStore.Data d = g.store.get(p.getUniqueId());
        int known = d.getInt("wild-season", season());
        if (known != season()) {
            Location rs = p.getRespawnLocation();
            if (rs != null && rs.getWorld() != null && rs.getWorld().equals(wild)) p.setRespawnLocation(null);
            if (p.getWorld().equals(wild)) {
                p.teleport(hubSpawn());
                p.sendMessage(General.msg("야생이 새 시즌으로 초기화되어 허브로 이동했습니다", NamedTextColor.YELLOW));
            }
        }
        d.set("wild-season", season());
    }

    // ================================================================== 명령어

    @Override
    public boolean onCommand(@NotNull CommandSender s, @NotNull Command cmd, @NotNull String label, @NotNull String[] args) {
        if (!(s instanceof Player p)) return true;
        if (g.inDungeon(p)) {
            p.sendMessage(General.msg("던전 안에서는 쓸 수 없습니다 (/dg leave)", NamedTextColor.RED));
            return true;
        }
        if (cmd.getName().equals("hub")) {
            if (args.length >= 1 && args[0].equalsIgnoreCase("set") && p.hasPermission("deruyrpg.admin")) {
                g.setLoc("hub-spawn", p.getLocation());
                g.state.set("hub-world", p.getWorld().getName());
                g.saveState();
                reload();
                p.sendMessage(General.msg("허브 스폰 저장 (" + p.getWorld().getName() + ")", NamedTextColor.GREEN));
                return true;
            }
            p.teleport(hubSpawn());
            return true;
        }
        // wild
        if (wild == null) {
            p.sendMessage(General.msg("야생 월드가 설정되지 않았습니다", NamedTextColor.RED));
            return true;
        }
        long now = System.currentTimeMillis();
        long cd = g.cfg.getLong("wild-cooldown-seconds", 60) * 1000;
        long left = wildCd.getOrDefault(p.getUniqueId(), 0L) + cd - now;
        if (left > 0 && !p.hasPermission("deruyrpg.admin")) {
            p.sendMessage(General.msg("잠시 후 다시 (" + (left / 1000 + 1) + "초)", NamedTextColor.GRAY));
            return true;
        }
        if (!searching.add(p.getUniqueId())) return true;
        wildCd.put(p.getUniqueId(), now);
        p.sendMessage(General.msg("야생으로 이동할 곳을 찾는 중...", NamedTextColor.GRAY));
        findSafe(wild, 0, loc -> {
            searching.remove(p.getUniqueId());
            if (!p.isOnline() || g.inDungeon(p) || g.arena.busyMatch(p)) return; // 찾는 사이 던전·아레나 경기에 들어갔으면 취소
            if (loc == null) {
                p.sendMessage(General.msg("안전한 곳을 못 찾았습니다 — 다시 시도해 주세요", NamedTextColor.RED));
                wildCd.remove(p.getUniqueId());
                return;
            }
            p.teleportAsync(loc);
        });
        return true;
    }

    /** 무작위 지점의 청크를 비동기로 불러 안전한 지면을 찾음 (최대 10번). */
    private void findSafe(World w, int attempt, java.util.function.Consumer<@Nullable Location> done) {
        if (attempt >= 10) {
            done.accept(null);
            return;
        }
        int r = Math.max(100, g.cfg.getInt("wild-radius", 3000));
        Location c = w.getSpawnLocation();
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        int x = c.getBlockX() + rnd.nextInt(-r, r + 1), z = c.getBlockZ() + rnd.nextInt(-r, r + 1);
        w.getChunkAtAsync(x >> 4, z >> 4).thenAccept(ch -> {
            Block top = w.getHighestBlockAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
            Material m = top.getType();
            boolean bad = top.isLiquid() || m == Material.LAVA || m == Material.MAGMA_BLOCK || m == Material.CACTUS
                    || m == Material.POWDER_SNOW || top.getY() < w.getMinHeight() + 2;
            if (bad) findSafe(w, attempt + 1, done);
            else done.accept(top.getLocation().add(0.5, 1, 0.5));
        });
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender s, @NotNull Command cmd, @NotNull String label, @NotNull String[] args) {
        if (cmd.getName().equals("hub") && args.length == 1 && s.hasPermission("deruyrpg.admin")) return List.of("set");
        return List.of();
    }

    // ================================================================== PvP

    private static @Nullable Player attacker(Entity damager) {
        if (damager instanceof Player p) return p;
        if (damager instanceof Projectile pr && pr.getShooter() instanceof Player p) return p;
        if (damager instanceof Tameable t && t.getOwner() instanceof Player p) return p;
        if (damager instanceof AreaEffectCloud a && a.getSource() instanceof Player p) return p;
        if (damager instanceof TNTPrimed t && t.getSource() instanceof Player p) return p;
        return null;
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onPvp(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player victim)) return;
        Player a = attacker(e.getDamager());
        if (a == null || a.equals(victim)) return;
        if (!g.pvpBetween(a, victim)) e.setCancelled(true);
    }

    /** 해로운 효과가 하나라도 있는지 (이로운 물약은 PvP 꺼져도 파티원에게 적용). */
    private static boolean harmful(java.util.Collection<org.bukkit.potion.PotionEffect> effects) {
        for (var pe : effects) {
            if (pe.getType().getCategory() == org.bukkit.potion.PotionEffectTypeCategory.HARMFUL) return true;
        }
        return false;
    }

    @EventHandler(ignoreCancelled = true)
    public void onPotion(PotionSplashEvent e) {
        if (!(e.getPotion().getShooter() instanceof Player a)) { // 발사기 등: 경기 참가자에겐 적용 안 함
            for (LivingEntity le : e.getAffectedEntities()) if (le instanceof Player p && g.arena.busyMatch(p)) e.setIntensity(le, 0);
            return;
        }
        boolean bad = harmful(e.getPotion().getEffects());
        for (LivingEntity le : e.getAffectedEntities()) {
            if (!(le instanceof Player p) || p.equals(a)) continue;
            if (g.arena.interferes(a, p) || (bad && !g.pvpBetween(a, p))) e.setIntensity(le, 0); // 아레나 외부 개입은 이로운 것도 차단
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onCloud(AreaEffectCloudApplyEvent e) {
        if (!(e.getEntity().getSource() instanceof Player a)) {
            e.getAffectedEntities().removeIf(le -> le instanceof Player p && g.arena.busyMatch(p));
            return;
        }
        AreaEffectCloud c = e.getEntity();
        List<org.bukkit.potion.PotionEffect> fx = new ArrayList<>(c.getCustomEffects());
        if (c.getBasePotionType() != null) fx.addAll(c.getBasePotionType().getPotionEffects());
        boolean bad = harmful(fx);
        e.getAffectedEntities().removeIf(le -> le instanceof Player p && !p.equals(a) && (g.arena.interferes(a, p) || (bad && !g.pvpBetween(a, p))));
    }

    // ================================================================== 허브 보호

    private boolean protecting(World w) {
        return hubConfigured && g.cfg.getBoolean("hub-protection.enabled", true) && isHub(w);
    }

    private boolean guarded(World w, @Nullable Player p) {
        if (!protecting(w)) return false;
        return p == null || !p.hasPermission("deruyrpg.build");
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (guarded(e.getBlock().getWorld(), e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        if (guarded(e.getBlock().getWorld(), e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBucket(PlayerBucketEmptyEvent e) {
        if (guarded(e.getBlock().getWorld(), e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent e) {
        if (guarded(e.getBlock().getWorld(), e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onIgnite(BlockIgniteEvent e) {
        if (guarded(e.getBlock().getWorld(), e.getPlayer())) e.setCancelled(true);
    }

    /** 밭 짓밟기·액자·갑옷 거치대 보호. 문·버튼·상자 등 일반 상호작용은 허용. */
    @EventHandler(ignoreCancelled = true)
    public void onPhysical(PlayerInteractEvent e) {
        if (e.getAction() == Action.PHYSICAL && e.getClickedBlock() != null
                && e.getClickedBlock().getType() == Material.FARMLAND && guarded(e.getClickedBlock().getWorld(), e.getPlayer())) {
            e.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onEntityInteract(PlayerInteractEntityEvent e) {
        Entity t = e.getRightClicked();
        if ((t instanceof ItemFrame || t instanceof ArmorStand) && guarded(t.getWorld(), e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onArmorStand(PlayerArmorStandManipulateEvent e) {
        if (guarded(e.getRightClicked().getWorld(), e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onHanging(HangingBreakByEntityEvent e) {
        if (guarded(e.getEntity().getWorld(), e.getRemover() instanceof Player p ? p : null)) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onDecorDamage(EntityDamageByEntityEvent e) {
        if (e.getEntity() instanceof Player || e.getEntity() instanceof Monster) return;
        if (!(e.getEntity() instanceof ItemFrame || e.getEntity() instanceof ArmorStand || e.getEntity() instanceof Villager || e.getEntity() instanceof Animals)) return;
        if (guarded(e.getEntity().getWorld(), attacker(e.getDamager()))) e.setCancelled(true);
    }

    /** 허브에선 플레이어가 다치지 않음 (공허는 스폰으로). */
    @EventHandler(ignoreCancelled = true)
    public void onHurt(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player p) || !protecting(p.getWorld()) || g.arena.busyMatch(p)) return; // 허브 아레나 경기는 예외
        e.setCancelled(true);
        if (e.getCause() == EntityDamageEvent.DamageCause.VOID) p.teleport(hubSpawn());
    }

    @EventHandler(ignoreCancelled = true)
    public void onHunger(FoodLevelChangeEvent e) {
        if (e.getEntity() instanceof Player p && protecting(p.getWorld()) && e.getFoodLevel() < p.getFoodLevel()) {
            e.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onMonster(CreatureSpawnEvent e) {
        if (!protecting(e.getLocation().getWorld())) return;
        if (e.getEntity() instanceof Monster && e.getSpawnReason() == CreatureSpawnEvent.SpawnReason.NATURAL) e.setCancelled(true);
    }

    /** 리스폰 정박대·침대 등 블록 폭발. */
    @EventHandler(ignoreCancelled = true)
    public void onBlockExplode(org.bukkit.event.block.BlockExplodeEvent e) {
        if (protecting(e.getBlock().getWorld())) e.blockList().clear();
    }

    @EventHandler(ignoreCancelled = true)
    public void onExplode(EntityExplodeEvent e) {
        if (protecting(e.getLocation().getWorld())) e.blockList().clear();
    }

    /** 처음 들어오는 사람은 허브 스폰으로. */
    @EventHandler
    public void onFirstJoin(PlayerJoinEvent e) {
        if (hubConfigured && !e.getPlayer().hasPlayedBefore()) e.getPlayer().teleport(hubSpawn());
    }
}

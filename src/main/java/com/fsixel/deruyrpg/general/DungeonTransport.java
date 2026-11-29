package com.fsixel.deruyrpg.general;

import com.fsixel.deruyrpg.DeruyRPG;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 파티를 던전으로 보내는 방법. 지금은 같은 서버(LocalTransport),
 * 나중에 Velocity 로 던전 서버를 분리하면 VelocityTransport 로 교체 (파티 명단·챕터·반입 장비를 메시지로 전달).
 */
interface DungeonTransport {
    /** @return 실패 사유 (성공 시 null) */
    @Nullable String send(String chapterId, List<UUID> members);

    /** 지금 동시에 진행 중인 던전 판 수. */
    int activeRuns();
}

final class LocalTransport implements DungeonTransport {
    private final DeruyRPG plugin;

    LocalTransport(DeruyRPG plugin) {
        this.plugin = plugin;
    }

    @Override
    public @Nullable String send(String chapterId, List<UUID> members) {
        List<Player> ps = new ArrayList<>();
        for (UUID u : members) {
            Player p = Bukkit.getPlayer(u);
            if (p == null) return "접속하지 않은 파티원이 있습니다";
            ps.add(p);
        }
        return plugin.dungeons().start(chapterId, ps);
    }

    @Override
    public int activeRuns() {
        return plugin.dungeons().activeRunCount();
    }
}

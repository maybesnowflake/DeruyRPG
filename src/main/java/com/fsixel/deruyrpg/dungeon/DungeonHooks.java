package com.fsixel.deruyrpg.dungeon;

import org.bukkit.entity.Player;

import java.util.List;
import java.util.UUID;

/**
 * 던전 ↔ 일반 모드 연결점. DungeonManager 는 이 인터페이스만 알고, 일반 모드(General)가 구현.
 * 나중에 던전 서버를 분리(Velocity)하면 이 호출들이 서버 간 메시지로 바뀜.
 */
public interface DungeonHooks {
    /** 입장 직전: 반입 금지 물품을 맡김. */
    default void beforeEnter(Player p) {
    }

    /** 귀환 직후(게임모드·위치 복구 뒤): 맡긴 물품 반환. 접속 시 중단된 판 복구에도 호출. */
    default void afterLeave(Player p) {
    }

    /** 귀환 지점 (dungeon.yml return 이 없을 때). null 이면 기본 월드 스폰. */
    default @org.jetbrains.annotations.Nullable org.bukkit.Location returnLocation() {
        return null;
    }

    /** 판 종료 (클리어·실패·중단). members = 끝까지 남은 참가자. */
    default void runEnded(Result r) {
    }

    record Result(String chapterId, String chapterName, boolean cleared, boolean stopped, List<UUID> members,
                  List<String> startNames, int startSize, long totalSeconds, int deaths) {
    }

    DungeonHooks NONE = new DungeonHooks() {
    };
}

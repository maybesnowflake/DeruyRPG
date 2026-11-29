# 던전 서버 분리 설계 (Velocity) — 설계만, 구현은 나중 (Claude, 2026-11-29)

지금은 한 서버(LocalTransport). 분리는 동접·던전 부하 측정 후. 이 문서는 그때 바로 구현할 수 있게 계약을 먼저 정해 둔 것 (Codex 상의 반영).

## 구성
```
Velocity 프록시
 ├─ lobby  : 허브 + 야생 + 아레나 + 레이드 (일반 모드, 영구 데이터의 유일한 주인)
 └─ dungeon-1..n : 던전만 (던전 월드, 판 상태는 임시)
공유: MySQL(또는 MariaDB) — 입장권 · 결과 수신함 · 보상 원장
```
플러그인은 같은 jar, `general.yml server-role: all | lobby | dungeon` (기본 all = 지금처럼).

## 원칙
1. **lobby 가 영구 데이터의 유일한 권위자** — 보관함·숙련도·강화·의뢰·랭킹·칭호. dungeon 서버는 읽기 전용 스냅샷 + 결과만 씀
2. **보상은 lobby 한 곳에서만 지급** (dungeon 서버는 지급하지 않음)
3. 모든 메시지는 **멱등**: 같은 결과가 두 번 와도 한 번만 반영

## 입장권 (lobby → dungeon)
| 필드 | 내용 |
|---|---|
| ticket_id | UUID (멱등 키) |
| state | issued → reserved → transferring → started → closed / cancelled / expired |
| target | dungeon 서버 이름 (수용 가능 확인 후 배정) |
| chapter, members | 챕터 id, 파티 UUID 목록 |
| snapshot | 멤버별: 인벤토리·장비(직렬화), 숙련도 레벨, 강화 수치는 아이템에 포함 |
| expires_at | 발급 + 60초 (도착 제한) |

순서: lobby 가 dungeon 서버에 **수용 확인**(reserve, 동시 던전 상한) → 받으면 입장권 reserved → 멤버 **인벤토리 잠금**(lobby 에서 변경 금지) → BungeeCord `Connect` 로 이동 → dungeon 서버는 전원 도착 시 started, 시작.
- 제한 시간 안에 전원 못 오면: cancelled → 도착자 즉시 lobby 로 귀환, 잠금 해제, 늦게 온 사람은 거부 후 귀환
- 재접속자: 입장권이 started 이고 멤버면 그 판으로 복귀, 아니면 lobby 로

## 결과 (dungeon → lobby)
| 필드 | 내용 |
|---|---|
| result_id | = ticket_id + 챕터 순번 (멱등 키) |
| 내용 | 클리어 여부, 챕터별 시간·사망, 멤버별 숙련도 경험치 증가분, 끝까지 남은 멤버 |
| 인벤토리 | 멤버별 귀환 시 인벤토리 (던전 물건 회수 후) |

lobby 처리: 트랜잭션 하나로 ① 보상 원장에 result_id 기록(이미 있으면 건너뜀) ② 보상·의뢰·랭킹·숙련도 반영 ③ 인벤토리 적용 ④ ACK. 서버가 중간에 꺼져도 다음 시작 때 ACK 없는 결과만 다시 처리 → 중복 지급 없음.

## 장비 소유권
- 입장 순간: lobby 의 인벤토리 = 스냅샷 → dungeon 서버가 그대로 지급 (반입 금지 물품은 지금처럼 '사용 금지')
- 진행 중: lobby 쪽 데이터 잠금 (해당 플레이어 오프라인 취급)
- 귀환: 결과의 인벤토리로 덮어씀. 판이 비정상 종료(던전 서버 다운)면 **입장 스냅샷으로 복원** (던전 중 얻은 것 없음, 잃은 것도 없음)

## 구현 순서 (그때)
1. DB 스키마 (tickets, results, ledger) + `server-role`
2. VelocityTransport (reserve → lock → Connect), dungeon 측 TicketListener (도착 대기·만료)
3. 결과 발행·lobby 처리기 (멱등·ACK)
4. 장애 시험: 이동 중 끊김, 던전 서버 강제 종료, lobby 재시작 중 결과 도착

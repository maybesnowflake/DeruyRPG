# 서버 운영 메모 (던전)

## 명령어 (/dg)
| 명령 | 누가 | 내용 |
|---|---|---|
| `status` · `vote` · `next` · `leave` | 플레이어 | 상태 · 갈림길 투표 · 비전투 라운드 진행 · 던전 나가기 |
| `start <챕터> [플레이어...]` | 관리자 | 시작 (생략 시 주변 10칸) |
| `list` | 관리자 | 진행 중인 판 전부: 라운드·경과 분·각자 목숨/관전 |
| `stats [판수]` | 관리자 | 최근 판 요약: 클리어율, 평균 시간(목표 15분), 보스전 평균(목표 6분), 평균 사망, 첫 갈림길 선택 |
| `kick <플레이어>` · `tp <플레이어>` | 관리자 | 던전에서 내보내기 · 그 플레이어에게 이동 |
| `stop [플레이어/all]` · `lives <플레이어> <n>` | 관리자 | 강제 종료 · 목숨 조정 |
| `rooms` · `reload` · `setreturn` | 관리자 | 방 템플릿 개수 · dungeon.yml/방 다시 읽기 · 귀환 지점 |

## 판 기록 — plugins/DeruyRPG/runs.csv
한 판 = 한 줄: 날짜, 챕터, 결과(clear/fail/stop), 인원, 총 초, 보스 초, 미니보스 초, 사망 수, 경로, 참가자.
엑셀·구글 시트로 열어서 밸런스 조정 (보스 `health`·`armor`, 몹 웨이브, 상점 가격).

## 장애 대응
- 판 도중 서버가 꺼지면: 던전 월드는 다음 시작 때 초기화되고, 참가자는 **다음 접속 때 원래 게임모드 + 귀환 지점으로 자동 복구**
- 플레이어가 나가면 그 사람만 귀환·복구, 남은 파티는 계속
- 관전 상태로 꼬인 플레이어: `/dg kick <이름>` (던전 중) 또는 `/gamemode survival <이름>`

## 밸런스 조정 (dungeon.yml `balance:`)
몹·보스 인원 보정, 이벤트 확률, 에메랄드 보상, 상점 가격을 코드 수정 없이 조정 → `/dg reload`.
이미 서버에 dungeon.yml 이 있으면 새 `balance:` 섹션이 자동으로 안 들어가므로, jar 안의 dungeon.yml 에서 그 섹션만 복사해 붙여넣기 (없으면 기본값 사용).
보스 체력은 기준 인원(boss-base-players, 기본 4)에 맞춘 값 — 2인이면 0.7배, 6인이면 1.3배.

## 일반 모드 (general.yml)
| 명령 | 내용 |
|---|---|
| `/hub` · `/hub set`(관리자) | 허브로 이동 · 지금 위치를 허브 스폰으로 (이때부터 허브 보호·PvP 규칙 적용) |
| `/wild` | 야생 무작위 안전 위치 (쿨다운 60초) |
| `/storage` | 개인 보관함 54칸 (허브에서만, 관리자는 `/storage <이름>`) |
| `/party ...` · `/pc` | 파티 (create·invite·accept·ready·dungeon <챕터>·cancel·leave·kick·promote·disband) · 파티 채팅 |
| `/mastery` | 무기 숙련도 (몹 처치 → 레벨, 레벨당 몹 피해 +1%) |
| `/forge` · `/forge go` | 대장간: 손에 든 무기 강화 (+1~+5, 챕터 정수 소모) — 허브 |
| `/quests` | 오늘의 의뢰 3개 (자정 갱신, 완료 즉시 보상) |
| `/rank [챕터]` · `/title` | 랭킹 (인원·밸런스 버전별) · 칭호 선택 |
| `/general` (관리자) | general.yml 다시 읽기 |

- 처음 설정: 허브 위치에서 `/hub set` → `/dg setreturn` 생략 가능(던전 귀환 = 허브 스폰)
- 던전 신청 흐름: 파티원 전원 허브에서 `/party ready` → 파티장 `/party dungeon jungle` → 대기열(동시 `dungeon.max-concurrent`판) → 입장
- 던전 화폐: 던전 결정(판 안에서만, 끝나면 소멸). 밖에서 가져온 회복 소모품은 던전 안에서 사용 금지 (상점 물품만)
- 데이터: `plugins/DeruyRPG/players/<uuid>.yml` (보관함·숙련도·의뢰·칭호), `ranks.yml`
- 새 시즌: `ranks.balance-version` 올리면 랭킹 새로 시작 (이전 기록은 보존)

## 2차 추가 (필드 원정·주간 의뢰·아레나·야생 초기화·챕터 2)
| 명령 | 내용 |
|---|---|
| `/raid` · `/raid join` | 원정 시각·장소 / 출현 3분 전부터 64칸 안에서 참가 신청 (신청 인원으로 보스 체력) |
| `/raid set·start·stop` (관리자) | 장소 저장(야생) · 30초 모집 후 바로 출현 · 중단. 자동 출현은 general.yml `raid.enabled: true` + `raid.times` |
| `/quests` | 일일 + 주간 의뢰 (주간은 월요일 갱신, 레이드·아레나가 꺼져 있으면 그 의뢰는 안 나옴) |
| `/arena set <이름> a\|b` (관리자) | 아레나 시작점 (맵 지은 뒤 좌표만). 여러 개 가능 |
| `/arena queue·leave·forfeit·top` · `/duel <이름>` | 랭크 대기열 · 취소 · 기권 · 레이팅 순위 · 비랭크 결투 |
| `/general wildreset` (관리자) | 야생 시즌 초기화 예약 → `confirm <시즌>` → 다음 재시작 때 백업 후 새 야생 (`plugins/DeruyRPG/backups/`) |
| `/dg start frost` | 챕터 2 (서리 방 풀이 있어야 시작됨) |

- 게임 안 명령으로 저장되는 값(허브 스폰·레이드 위치·아레나·야생 시즌)은 `state.yml` (general.yml 은 손으로 편집, 주석 유지)
- server.properties `pvp=true` 유지 권장 — PvP 허용 여부는 플러그인(general.yml pvp·아레나)이 판정
- 던전 서버 분리는 docs/SERVER_SPLIT.md (설계만)

-- 알파 플레이 데이터 대표 조회 (alpha-data.md ADATA-REQ-006). 스키마 파일이 아니라 운영자가 직접 실행하는 참고용이다
-- (플러그인은 이 파일을 읽지 않는다). MySQL 8 기준. 시각은 모두 epoch 밀리초(UTC), 아래 날짜 계산은 한국 시간(+9시간)으로 본다.
-- 분석에서 다른 표(돈 흐름·생활 직업 결과 등)와 묶을 때는 player_uuid로 조인한다.
-- 서버가 꺼진 채 닫히지 못한 세션은 다음 기동에서 crash로 닫히므로, 조회 시점에 left_at이 NULL인 행은 지금 접속 중인 세션이다.

-- 1. 일별 접속자 수 (그날 접속을 시작한 서로 다른 플레이어)
SELECT DATE(FROM_UNIXTIME(joined_at / 1000 + 9 * 3600)) AS day,
       COUNT(DISTINCT player_uuid)                     AS players,
       SUM(first_join)                                 AS new_players
FROM player_sessions
GROUP BY day
ORDER BY day;

-- 2. 일별 평균 플레이타임 (플레이어당 분). 접속 중인 세션은 마지막 생존 기록(last_seen_at)까지만 센다.
SELECT day,
       ROUND(AVG(minutes), 1) AS avg_minutes_per_player,
       COUNT(*)               AS players
FROM (SELECT DATE(FROM_UNIXTIME(joined_at / 1000 + 9 * 3600)) AS day,
             player_uuid,
             SUM(COALESCE(left_at, last_seen_at) - joined_at) / 60000 AS minutes
      FROM player_sessions
      GROUP BY day, player_uuid) per_player
GROUP BY day
ORDER BY day;

-- 3. 플레이어별 누적 플레이타임 (시간)
SELECT player_uuid,
       ROUND(SUM(COALESCE(left_at, last_seen_at) - joined_at) / 3600000, 2) AS hours,
       COUNT(*)                                                             AS sessions
FROM player_sessions
GROUP BY player_uuid
ORDER BY hours DESC;

-- 4. GUI 진입 순위 (GUI ID별 횟수와 이용 인원)
SELECT detail                   AS gui_id,
       COUNT(*)                 AS opens,
       COUNT(DISTINCT player_uuid) AS players
FROM play_events
WHERE kind = 'gui_open'
GROUP BY detail
ORDER BY opens DESC;

-- 5. 이탈 지점 상위 (종료 위치를 16칸 구역(청크)으로 묶는다). 정상 종료·강퇴·크래시를 사유별로 나눠 볼 수 있다.
SELECT world,
       FLOOR(x / 16) * 16 AS chunk_x,
       FLOOR(z / 16) * 16 AS chunk_z,
       end_reason,
       COUNT(*)           AS exits
FROM player_sessions
WHERE left_at IS NOT NULL AND world IS NOT NULL
GROUP BY world, chunk_x, chunk_z, end_reason
ORDER BY exits DESC
LIMIT 50;

-- 6. 사망·기절 원인 (kind: faint 기절, death 기절 시간 초과 사망, vanilla_death 실제 Minecraft 사망 안전망)
SELECT kind,
       detail                      AS cause,
       COUNT(*)                    AS events,
       COUNT(DISTINCT player_uuid) AS players
FROM play_events
WHERE kind IN ('faint', 'death', 'vanilla_death')
GROUP BY kind, detail
ORDER BY kind, events DESC;

-- 7. 프로젝트 명령 사용 순위 (이름만 기록, 인자는 없다)
SELECT detail AS command, COUNT(*) AS uses, COUNT(DISTINCT player_uuid) AS players
FROM play_events
WHERE kind = 'command'
GROUP BY detail
ORDER BY uses DESC;

-- 8. 신규 시민 전입·알바 근무 흐름 (kind: arrival, parttime_start, parttime_end)
SELECT kind, detail, COUNT(*) AS events, COUNT(DISTINCT player_uuid) AS players
FROM play_events
WHERE kind IN ('arrival', 'parttime_start', 'parttime_end')
GROUP BY kind, detail
ORDER BY kind, events DESC;

-- 9. 작업대 생산 (레시피별 성공·실패 횟수와 이용 인원). 레시피 ID 앞부분이 직업을 가리킨다 (cooking_·smelting_ 등)
SELECT detail                                  AS recipe,
       SUM(kind = 'craft_ok')                  AS succeeded,
       SUM(kind = 'craft_fail')                AS failed,
       COUNT(DISTINCT player_uuid)             AS players
FROM play_events
WHERE kind IN ('craft_ok', 'craft_fail')
GROUP BY detail
ORDER BY succeeded + failed DESC;

-- 10. 작업대에서 막힌 곳 (시작·클릭이 거절된 이유: locked 잠긴 레시피, no_materials 재료, no_money 이용료, no_space 칸, no_tool 도구 등.
--     생산 중 멈춤 craft_stop은 반복 생산이 재료를 다 써서 끝난 정상 종료(no_materials)가 대부분이라 여기서 보지 않는다)
SELECT SUBSTRING_INDEX(detail, ':', -1)         AS reason,
       SUBSTRING_INDEX(detail, ':', 1)          AS recipe,
       COUNT(*)                                 AS refusals,
       COUNT(DISTINCT player_uuid)              AS players
FROM play_events
WHERE kind = 'craft_refuse'
GROUP BY reason, recipe
ORDER BY refusals DESC
LIMIT 50;

-- 11. 음식 섭취·치료 아이템 사용 순위 (kind: eat 요리 레시피 ID, heal_use bandage·first_aid_kit·syringe·ems_syringe)
SELECT kind, detail, COUNT(*) AS uses, COUNT(DISTINCT player_uuid) AS players
FROM play_events
WHERE kind IN ('eat', 'heal_use')
GROUP BY kind, detail
ORDER BY kind, uses DESC;

-- 12. 자판기 절도 흐름 (opened 락픽 성공 → minigame_fail 또는 stolen·steal_fail, lockpick_fail 락픽 실패)
SELECT detail AS step, COUNT(*) AS events, COUNT(DISTINCT player_uuid) AS players
FROM play_events
WHERE kind = 'theft'
GROUP BY detail
ORDER BY events DESC;

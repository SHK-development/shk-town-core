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

-- 9. 작업대 생산 (레시피별 성공·실패 횟수, 이용 인원, 1회 생산 틱 수). 레시피 ID 앞부분이 직업을 가리킨다 (cooking_·smelting_ 등).
--    세부는 '<레시피 ID>:<1회 생산 틱 수>' (시간 배율 적용). 틱 수가 없는 옛 행(POL-110 D 이전)은 ticks가 NULL이다.
SELECT SUBSTRING_INDEX(detail, ':', 1)         AS recipe,
       SUM(kind = 'craft_ok')                  AS succeeded,
       SUM(kind = 'craft_fail')                AS failed,
       COUNT(DISTINCT player_uuid)             AS players,
       MAX(CASE WHEN detail LIKE '%:%' THEN CAST(SUBSTRING_INDEX(detail, ':', -1) AS UNSIGNED) END) AS cycle_ticks
FROM play_events
WHERE kind IN ('craft_ok', 'craft_fail')
GROUP BY recipe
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

-- ============================================================================================================
-- POL-110 D 분석 보강 (알파 데이터 수집 보강). 아래 질의는 play_events의 새 종류와 config_snapshots를 쓴다.
-- 세부 문자열은 ':'로 나눠 SQL로 푼다. 시간 배율(time.yml)은 이벤트마다 붙이지 않고 config_snapshots의 시각으로 묶는다.
-- ============================================================================================================

-- 13. 실제 활동 시간 (플레이어별): 접속 시간에서 AFK 구간(kind = afk, 세부 = 입력이 없던 초)을 뺀다.
--     afk-minutes(기본 5분) 이상 입력이 없던 구간만 남으므로 그보다 짧은 멈춤은 활동으로 센다.
--     접속 중 세션은 last_seen_at까지만 센다. 서버가 비정상 종료된 세션의 마지막 AFK 구간은 남지 않아 실제보다 길게 나온다.
SELECT s.player_uuid,
       ROUND(s.connected_ms / 3600000, 2)                              AS connected_hours,
       ROUND(COALESCE(a.afk_ms, 0) / 3600000, 2)                       AS afk_hours,
       ROUND((s.connected_ms - COALESCE(a.afk_ms, 0)) / 3600000, 2)    AS active_hours
FROM (SELECT player_uuid, SUM(COALESCE(left_at, last_seen_at) - joined_at) AS connected_ms
      FROM player_sessions
      GROUP BY player_uuid) s
LEFT JOIN (SELECT player_uuid, SUM(CAST(detail AS UNSIGNED)) * 1000 AS afk_ms
           FROM play_events
           WHERE kind = 'afk'
           GROUP BY player_uuid) a ON a.player_uuid = s.player_uuid
ORDER BY active_hours DESC;

-- 14. 농사: 직접 작업과 성장 대기 분리 (작물별). 직접 작업은 심기·수확 순간뿐이므로 횟수(plants·harvests)로 보고,
--     대기는 성장 시간이다. farm_harvest 세부는 '<작물>:<심고 나서 지난 ms>:<성장 시간 ms(시간 배율 적용)>:<경험치>'이다.
--     elapsed - growth = 익은 뒤 수확까지 방치한 시간. farm_remove(자라던 작물을 부숨)는 따로 센다.
SELECT crop,
       SUM(kind = 'farm_plant')                                         AS plants,
       SUM(kind = 'farm_harvest')                                       AS harvests,
       SUM(kind = 'farm_remove')                                        AS removed_unripe,
       ROUND(AVG(CASE WHEN kind = 'farm_harvest' THEN growth_ms END) / 60000, 1)               AS avg_growth_wait_min,
       ROUND(AVG(CASE WHEN kind = 'farm_harvest' THEN elapsed_ms - growth_ms END) / 60000, 1)  AS avg_idle_after_ripe_min,
       SUM(CASE WHEN kind = 'farm_harvest' THEN xp ELSE 0 END)          AS xp,
       COUNT(DISTINCT player_uuid)                                      AS players
FROM (SELECT kind, player_uuid,
             SUBSTRING_INDEX(detail, ':', 1)                                              AS crop,
             CASE WHEN kind <> 'farm_plant' THEN CAST(SUBSTRING_INDEX(SUBSTRING_INDEX(detail, ':', 2), ':', -1) AS SIGNED) END AS elapsed_ms,
             CASE WHEN kind = 'farm_harvest' THEN CAST(SUBSTRING_INDEX(SUBSTRING_INDEX(detail, ':', 3), ':', -1) AS SIGNED) END AS growth_ms,
             CASE WHEN kind = 'farm_harvest' THEN CAST(SUBSTRING_INDEX(detail, ':', -1) AS UNSIGNED) END AS xp
      FROM play_events
      WHERE kind IN ('farm_plant', 'farm_harvest', 'farm_remove')) farm
GROUP BY crop
ORDER BY plants DESC;

-- 15. 콘텐츠별 이용 인원·횟수·시간. 채집·낚시(work_done), 작업대(craft_*, 틱 x 50ms), 도축(skin_end), 감정(appraisal_done, 틱 x 50ms).
--     농사는 14번, 알바는 8번(근무 시작·종료 짝)을 본다. 시간은 이벤트가 담은 값의 합이고 실제 접속 시간과 다르다
--     (낚시 입질 대기는 work_done의 시작~완료 사이에 들어 있다. 시작을 놓친 행은 0ms).
SELECT content,
       COUNT(*)                    AS uses,
       COUNT(DISTINCT player_uuid) AS players,
       ROUND(SUM(ms) / 3600000, 2) AS hours
FROM (SELECT player_uuid, SUBSTRING_INDEX(detail, ':', 1) AS content,
             CAST(SUBSTRING_INDEX(SUBSTRING_INDEX(detail, ':', 2), ':', -1) AS UNSIGNED) AS ms
      FROM play_events WHERE kind = 'work_done'
      UNION ALL
      SELECT player_uuid, CONCAT('craft:', SUBSTRING_INDEX(detail, '_', 1)),
             CASE WHEN detail LIKE '%:%' THEN CAST(SUBSTRING_INDEX(detail, ':', -1) AS UNSIGNED) * 50 ELSE 0 END
      FROM play_events WHERE kind IN ('craft_ok', 'craft_fail')
      UNION ALL
      SELECT player_uuid, 'skinning_session',
             CAST(SUBSTRING_INDEX(detail, ':', -1) AS UNSIGNED)
      FROM play_events WHERE kind = 'skin_end'
      UNION ALL
      SELECT player_uuid, 'appraisal',
             CAST(SUBSTRING_INDEX(SUBSTRING_INDEX(detail, ':', 4), ':', -1) AS UNSIGNED) * 50
      FROM play_events WHERE kind = 'appraisal_done') uses
GROUP BY content
ORDER BY uses DESC;

-- 16. 채집·낚시 완료 대비 중도 이탈 (작업별). work_abort는 완료 없이 다음 작업을 시작했거나 접속을 끝낸 시작이다.
--     채광·벌목은 한 번 캐고 다음 주기를 바로 시작하므로 마지막 시작이 이탈로 한 건씩 남는다 (이탈률의 하한을 부풀린다).
SELECT SUBSTRING_INDEX(detail, ':', 1)                       AS work,
       SUM(kind = 'work_done')                               AS done,
       SUM(kind = 'work_abort')                              AS aborted,
       COUNT(DISTINCT player_uuid)                           AS players,
       ROUND(SUM(CASE WHEN kind = 'work_done' THEN CAST(SUBSTRING_INDEX(detail, ':', -1) AS UNSIGNED) END), 0) AS xp_with_done
FROM play_events
WHERE kind IN ('work_done', 'work_abort')
GROUP BY work
ORDER BY done DESC;

-- 17. 도축 세션 결과: 끝난 이유(cleared 모두 잡음, timeout, left, quit, died, shutdown)별 건수·평균 잡은 수·평균 소요(분).
--     skin_end 세부는 '<이유>:<잡은 수>:<목표 수>:<걸린 ms>'.
SELECT SUBSTRING_INDEX(detail, ':', 1)                                                         AS result,
       COUNT(*)                                                                                AS sessions,
       ROUND(AVG(CAST(SUBSTRING_INDEX(SUBSTRING_INDEX(detail, ':', 2), ':', -1) AS UNSIGNED)), 1) AS avg_killed,
       ROUND(AVG(CAST(SUBSTRING_INDEX(SUBSTRING_INDEX(detail, ':', 3), ':', -1) AS UNSIGNED)), 1) AS avg_target,
       ROUND(AVG(CAST(SUBSTRING_INDEX(detail, ':', -1) AS UNSIGNED)) / 60000, 1)               AS avg_minutes,
       COUNT(DISTINCT player_uuid)                                                             AS players
FROM play_events
WHERE kind = 'skin_end'
GROUP BY result
ORDER BY sessions DESC;

-- 18. 감정 결과·취소: 방식(proxy 대리, direct 직접)·결과(ok 성공, fail 실패)별 건수·경험치 합, 진행 중 취소 이유.
--     appraisal_done 세부는 '<방식>:<ok|fail>:<경험치>:<진행 틱>:<대상 아이템>', appraisal_cancel은 '<이유>:<방식>:<진행 틱>'.
SELECT kind,
       CASE WHEN kind = 'appraisal_done' THEN SUBSTRING_INDEX(detail, ':', 1)
            ELSE SUBSTRING_INDEX(SUBSTRING_INDEX(detail, ':', 2), ':', -1) END                  AS mode,
       CASE WHEN kind = 'appraisal_done' THEN SUBSTRING_INDEX(SUBSTRING_INDEX(detail, ':', 2), ':', -1)
            ELSE SUBSTRING_INDEX(detail, ':', 1) END                                            AS result_or_reason,
       COUNT(*)                                                                                 AS events,
       COUNT(DISTINCT player_uuid)                                                              AS players,
       SUM(CASE WHEN kind = 'appraisal_done' THEN CAST(SUBSTRING_INDEX(SUBSTRING_INDEX(detail, ':', 3), ':', -1) AS UNSIGNED) ELSE 0 END) AS xp
FROM play_events
WHERE kind IN ('appraisal_done', 'appraisal_cancel')
GROUP BY kind, mode, result_or_reason
ORDER BY kind, events DESC;

-- 19. 라이센스 취득·승급 시각 (플레이어·라이센스별 처음 시각과 승급 횟수). 승급 횟수 + 시작 등급으로 도달 등급을 안다.
--     ':new'에는 운영자 명령으로 바뀐 등급이 섞일 수 있다 (admin_actions와 대조).
SELECT player_uuid,
       SUBSTRING_INDEX(detail, ':', 1)                                  AS license,
       FROM_UNIXTIME(MIN(occurred_at) / 1000 + 9 * 3600)                AS first_at_kst,
       SUM(detail LIKE '%:up')                                          AS promotions,
       FROM_UNIXTIME(MAX(occurred_at) / 1000 + 9 * 3600)                AS last_at_kst
FROM play_events
WHERE kind = 'license'
GROUP BY player_uuid, license
ORDER BY first_at_kst;

-- 20. 메뉴 열고 닫기 (GUI별): 열고 3초 안에 닫은 비율 = 취소·잘못 연 것에 가까운 추정치. gui_close 세부는 '<GUI ID>:<연 뒤 지난 ms>'
--     (GUI ID에 ':'가 들어 있을 수 있어 마지막 ':' 뒤를 시간으로 본다). 메뉴 안 클릭은 기록하지 않아 "무엇을 눌렀는지"는 알 수 없다.
SELECT gui_id,
       COUNT(*)                                         AS closes,
       ROUND(AVG(open_ms) / 1000, 1)                    AS avg_open_seconds,
       ROUND(100 * SUM(open_ms < 3000) / COUNT(*), 1)   AS closed_within_3s_pct
FROM (SELECT SUBSTRING(detail, 1, CHAR_LENGTH(detail) - CHAR_LENGTH(SUBSTRING_INDEX(detail, ':', -1)) - 1) AS gui_id,
             CAST(SUBSTRING_INDEX(detail, ':', -1) AS UNSIGNED)                                              AS open_ms
      FROM play_events
      WHERE kind = 'gui_close') closed
GROUP BY gui_id
ORDER BY closes DESC;

-- 21. 설정 버전 이력 (time.yml): 기동·재적용마다 한 행. applied는 활동별 적용 배율과 실제 리셋 주기(reset.daily-quest·reset.slaughter, 예 PT2H), content는 파일 원문이다.
SELECT snapshot_id, FROM_UNIXTIME(taken_at / 1000 + 9 * 3600) AS taken_at_kst, cause, sha256, applied
FROM config_snapshots
WHERE name = 'time.yml'
ORDER BY taken_at;

-- 22. 설정 버전별 집계 (이벤트 시각 이하의 가장 최근 time.yml 스냅샷으로 묶는다): 같은 콘텐츠도 배율이 다르면 따로 본다.
--     예시는 콘텐츠 종류별 이벤트 수·이용 인원. 버전이 바뀐 시각에 걸친 이벤트는 새 버전에 속한다 (이벤트마다 해시를 달지 않는다).
--     스냅샷이 없는 기간(수집 보강 이전)의 이벤트는 sha256이 NULL이다.
SELECT (SELECT c.sha256 FROM config_snapshots c
        WHERE c.name = 'time.yml' AND c.taken_at <= e.occurred_at
        ORDER BY c.taken_at DESC, c.snapshot_id DESC LIMIT 1)  AS time_yml,
       e.kind,
       COUNT(*)                                                AS events,
       COUNT(DISTINCT e.player_uuid)                           AS players
FROM play_events e
WHERE e.kind IN ('work_done', 'craft_ok', 'craft_fail', 'farm_plant', 'farm_harvest', 'skin_end', 'appraisal_done')
GROUP BY time_yml, e.kind
ORDER BY time_yml, e.kind;

-- 23. AFK 구간 통계 (일별): 구간 수, 평균 길이(분), AFK가 있었던 플레이어 수. 구간은 끝난 시각(occurred_at)의 날짜로 센다.
SELECT DATE(FROM_UNIXTIME(occurred_at / 1000 + 9 * 3600)) AS day,
       COUNT(*)                                           AS episodes,
       ROUND(AVG(CAST(detail AS UNSIGNED)) / 60, 1)       AS avg_minutes,
       COUNT(DISTINCT player_uuid)                        AS players
FROM play_events
WHERE kind = 'afk'
GROUP BY day
ORDER BY day;

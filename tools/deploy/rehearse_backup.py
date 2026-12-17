"""백업·복구 리허설 (개발 서버 전용, 표준 라이브러리만).

운영 데이터가 아니라 targets.json의 dev 대상(25565)을 기준으로, 실제 백업 파일이 복구에 쓰일 수 있는지 확인한다.

  1. MySQL: deploy.ps1 apply와 같은 방법으로 덤프한다 (컨테이너 안 파일 → docker cp, 'Dump completed' 확인).
  2. 그 덤프 파일을 컨테이너에 다시 넣어 **임시 스키마**(기본 shk_restore_check)에 복구한다. 원본 스키마는 읽기만 한다.
  3. 표 목록·행 수(서버가 꺼져 있으면 CHECKSUM TABLE까지)를 원본과 비교한다.
  4. targets.json의 sqlite 파일(MeowEco 잔액 등)은 SQLite 백업 API로 읽기 전용 복사하고, 복사본의 integrity_check와 표별 행 수를 본다.
  5. 임시 스키마를 지우고(--keep이면 남김) 결과를 <서버>/_deploy/rehearsal-<id>/report.json에 남긴다.

실제 복구(원본 스키마 덮어쓰기, sqlite 파일 교체)는 데이터 변경이라 이 도구가 하지 않는다. 명령만 출력한다.
데이터 값은 출력하지 않는다: 표 이름과 행 수, 체크섬만 다룬다.

  python -I tools/deploy/rehearse_backup.py            # dev 대상
  python -I tools/deploy/rehearse_backup.py --keep     # 임시 스키마를 남겨 직접 확인

서버가 켜져 있어도 실행할 수 있다: 덤프는 --single-transaction 스냅숏이라 일관되지만, 덤프 뒤에도 서버가 쓰므로 행 수 차이는
경고로만 본다. 행 수·체크섬까지 엄격히 맞추려면 서버를 끈 상태에서 실행한다.
"""
from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import os
import re
import socket
import sqlite3
import subprocess
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent


def run(args: list[str], *, check: bool = True) -> subprocess.CompletedProcess:
    done = subprocess.run(args, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if check and done.returncode != 0:
        raise RuntimeError(f"실패({done.returncode}): {' '.join(args[:4])} … {done.stderr.strip()[-400:]}")
    return done


def mysql(container: str, sql: str, schema: str = "") -> list[list[str]]:
    """컨테이너 안 root 계정으로 SQL을 실행하고 탭 구분 행을 돌려준다 (비밀번호는 컨테이너 환경변수에서만 읽는다)."""
    cmd = f'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" --default-character-set=utf8mb4 -N -B {schema}'
    done = subprocess.run(["docker", "exec", "-i", container, "sh", "-c", cmd + " 2>/tmp/shk-rehearsal-err; s=$?; "
                           "grep -v 'Using a password' /tmp/shk-rehearsal-err >&2; rm -f /tmp/shk-rehearsal-err; exit $s"],
                          input=sql, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if done.returncode != 0:
        raise RuntimeError(f"mysql 실패: {done.stderr.strip()[-400:]}")
    return [line.split("\t") for line in done.stdout.splitlines() if line]


def workspace() -> Path:
    common = run(["git", "-C", str(HERE), "rev-parse", "--path-format=absolute", "--git-common-dir"]).stdout.strip()
    return Path(common).resolve().parents[2]


def port_open(port: int) -> bool:
    with socket.socket() as s:
        s.settimeout(0.5)
        return s.connect_ex(("127.0.0.1", port)) == 0


def sha1(path: Path) -> str:
    h = hashlib.sha1()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def quote(name: str) -> str:
    return "`" + name.replace("`", "``") + "`"


def tables(container: str, schema: str) -> list[str]:
    rows = mysql(container, "SELECT table_name FROM information_schema.tables "
                            f"WHERE table_schema='{schema}' AND table_type='BASE TABLE' ORDER BY table_name;")
    return [r[0] for r in rows]


def row_counts(container: str, schema: str, names: list[str]) -> dict[str, int]:
    if not names:
        return {}
    sql = " UNION ALL ".join(f"SELECT '{n}', COUNT(*) FROM {quote(schema)}.{quote(n)}" for n in names) + ";"
    return {r[0]: int(r[1]) for r in mysql(container, sql)}


def checksums(container: str, schema: str, names: list[str]) -> dict[str, str]:
    if not names:
        return {}
    rows = mysql(container, "CHECKSUM TABLE " + ", ".join(f"{quote(schema)}.{quote(n)}" for n in names) + ";")
    return {r[0].split(".", 1)[1]: r[1] for r in rows}


def rehearse_mysql(t: dict, out: Path, scratch: str, strict: bool, keep: bool, report: dict) -> list[str]:
    container, schema = t["db_container"], t["db_schema"]
    # 이 스키마는 DROP한다: 이 도구가 만든 이름(shk_restore_ 접두어)만 받는다
    if scratch == schema or not re.fullmatch(r"shk_restore_[a-z0-9_]{1,40}", scratch):
        raise SystemExit(f"임시 스키마는 원본과 다른 'shk_restore_…' 이름만 쓴다: {scratch}")
    fails: list[str] = []
    if run(["docker", "inspect", "-f", "{{.State.Running}}", container], check=False).stdout.strip() != "true":
        return [f"DB 컨테이너 {container}가 실행 중이 아니다"]

    # 1. 덤프 (deploy.ps1 apply와 같은 옵션). 컨테이너 안 파일로 만들어 바이트 그대로 가져온다.
    inner = f"/tmp/shk-rehearsal-{out.name}.sql"
    dump = out / f"{schema}.sql"
    started = time.monotonic()
    run(["docker", "exec", container, "sh", "-c",
         f'mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" --hex-blob --default-character-set=utf8mb4 --single-transaction '
         f'--routines --result-file={inner} {schema} 2>/dev/null'])
    run(["docker", "cp", f"{container}:{inner}", str(dump)])
    run(["docker", "exec", container, "rm", "-f", inner], check=False)
    with dump.open("rb") as f:
        f.seek(max(0, dump.stat().st_size - 400))
        if b"Dump completed" not in f.read():
            return [f"덤프가 완전하지 않다: {dump}"]
    report["mysql"] = {"dump": str(dump), "bytes": dump.stat().st_size, "sha1": sha1(dump),
                       "dumpSeconds": round(time.monotonic() - started, 1)}

    # 2. 가져온 파일을 다시 넣어 임시 스키마에 복구한다 (호스트에 남은 백업 파일 자체를 검증).
    charset = mysql(container, "SELECT default_character_set_name, default_collation_name FROM information_schema.schemata "
                               f"WHERE schema_name='{schema}';")[0]
    started = time.monotonic()
    run(["docker", "cp", str(dump), f"{container}:{inner}"])
    try:
        mysql(container, f"DROP DATABASE IF EXISTS {quote(scratch)}; "
                         f"CREATE DATABASE {quote(scratch)} CHARACTER SET {charset[0]} COLLATE {charset[1]};")
        run(["docker", "exec", container, "sh", "-c",
             f'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" --default-character-set=utf8mb4 {scratch} < {inner} 2>/tmp/shk-rehearsal-err;'
             f' s=$?; grep -v "Using a password" /tmp/shk-rehearsal-err >&2; rm -f /tmp/shk-rehearsal-err; exit $s'])
        report["mysql"]["restoreSeconds"] = round(time.monotonic() - started, 1)

        # 3. 비교
        source_tables, restored_tables = tables(container, schema), tables(container, scratch)
        missing = sorted(set(source_tables) - set(restored_tables))
        if missing:
            fails.append(f"복구본에 없는 표: {', '.join(missing)}")
        common = [n for n in source_tables if n in restored_tables]
        src, dst = row_counts(container, schema, common), row_counts(container, scratch, common)
        diffs = {n: [src[n], dst[n]] for n in common if src[n] != dst[n]}
        report["mysql"].update(tables=len(source_tables), restoredTables=len(restored_tables),
                               rows=sum(dst.values()), rowCounts=dst, rowDiffs=diffs)
        if diffs:
            text = "행 수 차이(원본, 복구본): " + ", ".join(f"{n} {a}/{b}" for n, (a, b) in diffs.items())
            if strict:
                fails.append(text)
            else:
                report["warnings"].append(text + " — 서버 가동 중이라 덤프 뒤 변경일 수 있음")
        if strict:
            a, b = checksums(container, schema, common), checksums(container, scratch, common)
            bad = sorted(n for n in common if a.get(n) != b.get(n))
            report["mysql"]["checksumMismatch"] = bad
            if bad:
                fails.append(f"체크섬 불일치: {', '.join(bad)}")
        routines = "SELECT COUNT(*) FROM information_schema.routines WHERE routine_schema='{}';"
        if mysql(container, routines.format(schema)) != mysql(container, routines.format(scratch)):
            fails.append("저장 루틴 수가 다르다")
    finally:
        run(["docker", "exec", container, "rm", "-f", inner], check=False)
        if not keep:
            mysql(container, f"DROP DATABASE IF EXISTS {quote(scratch)};")
    report["mysql"]["scratchSchema"] = scratch if keep else f"{scratch} (삭제함)"
    return fails


def sqlite_tables(conn: sqlite3.Connection) -> dict[str, int]:
    names = [r[0] for r in conn.execute("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name")]
    return {n: conn.execute(f'SELECT COUNT(*) FROM "{n}"').fetchone()[0] for n in names}


def rehearse_sqlite(server: Path, rel: str, out: Path, strict: bool, report: dict) -> list[str]:
    source = server / rel
    if not source.exists():
        return [f"sqlite 파일 없음: {rel}"]
    copy = out / rel.replace("/", "__")
    started = time.monotonic()
    # 백업 API: 다른 프로세스(서버)가 WAL로 쓰는 중에도 일관된 사본을 만든다. 원본은 읽기 전용으로 연다.
    src = sqlite3.connect(f"{source.as_uri()}?mode=ro", uri=True, timeout=10)
    try:
        dst = sqlite3.connect(copy)
        try:
            src.backup(dst)
        finally:
            dst.close()
        live = sqlite_tables(src)
    finally:
        src.close()
    c = sqlite3.connect(f"{copy.as_uri()}?mode=ro", uri=True)
    try:
        integrity = c.execute("PRAGMA integrity_check").fetchone()[0]
        copied = sqlite_tables(c)
    finally:
        c.close()
    fails = [] if integrity == "ok" else [f"{rel} 복사본 integrity_check: {integrity}"]
    diffs = {n: [live.get(n), copied.get(n)] for n in set(live) | set(copied) if live.get(n) != copied.get(n)}
    if diffs:
        text = f"{rel} 행 수 차이(원본, 복사본): {diffs}"
        (fails if strict else report["warnings"]).append(text)
    report["sqlite"].append({"file": rel, "copy": str(copy), "bytes": copy.stat().st_size, "sha1": sha1(copy),
                             "seconds": round(time.monotonic() - started, 1), "integrity": integrity, "rowCounts": copied})
    return fails


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--target", default="dev")
    ap.add_argument("--scratch", default="shk_restore_check", help="복구를 시험할 임시 스키마 (shk_restore_ 접두어, 끝나면 DROP)")
    ap.add_argument("--keep", action="store_true", help="임시 스키마를 지우지 않는다")
    a = ap.parse_args()

    t = json.loads((HERE / "targets.json").read_text(encoding="utf-8"))[a.target]
    if t.get("kind") != "dev":
        raise SystemExit(f"운영 대상({a.target})은 리허설하지 않는다. 운영 백업은 별도 승인 절차를 따른다.")
    server = Path(t["server"].replace("{workspace}", str(workspace())))
    running = port_open(int(t["game_port"]))
    out = server / "_deploy" / ("rehearsal-" + dt.datetime.now().strftime("%Y%m%d-%H%M%S"))
    out.mkdir(parents=True)
    report: dict = {"target": a.target, "server": str(server), "started": dt.datetime.now().isoformat(timespec="seconds"),
                    "serverRunning": running, "strict": not running, "warnings": [], "sqlite": []}
    print(f"[INFO] 대상 {a.target} 서버 {'가동 중 (행 수 차이는 경고)' if running else '정지 (행 수·체크섬 엄격 비교)'} → {out}")

    started = time.monotonic()
    fails: list[str] = []
    try:
        if t.get("db_container"):
            fails += rehearse_mysql(t, out, a.scratch, not running, a.keep, report)
        for rel in t.get("sqlite", []):
            fails += rehearse_sqlite(server, rel, out, not running, report)
    except Exception as e:  # 도구 실패도 리허설 실패로 기록한다
        fails.append(f"{type(e).__name__}: {e}")
    report.update(seconds=round(time.monotonic() - started, 1), fails=fails, result="PASS" if not fails else "FAIL")
    (out / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")

    if "mysql" in report:
        m = report["mysql"]
        print(f"[MYSQL] 덤프 {m['bytes']:,}B {m.get('dumpSeconds')}s · 복구 {m.get('restoreSeconds')}s · "
              f"표 {m.get('tables')}→{m.get('restoredTables')} · 행 {m.get('rows')}")
    for s in report["sqlite"]:
        print(f"[SQLITE] {s['file']} {s['bytes']:,}B integrity={s['integrity']} 표 {len(s['rowCounts'])}")
    for w in report["warnings"]:
        print("[WARN]", w)
    for f in fails:
        print("[FAIL]", f)
    print(f"[{report['result']}] {report['seconds']}s, 보고서 {out / 'report.json'}")
    if not fails and "mysql" in report:
        print("[INFO] 실제 복구(데이터 변경, 승인 필요, 서버 정지 뒤):\n"
              f"  docker cp \"{report['mysql']['dump']}\" {t['db_container']}:/tmp/shk-restore.sql\n"
              f"  docker exec {t['db_container']} sh -c 'mysql -uroot -p\"$MYSQL_ROOT_PASSWORD\" --default-character-set=utf8mb4 "
              f"{t['db_schema']} < /tmp/shk-restore.sql; rm -f /tmp/shk-restore.sql'\n"
              + "".join(f"  copy \"{s['copy']}\" → {s['file']} (서버 정지 뒤, 원본 -wal·-shm 삭제)\n" for s in report["sqlite"]))
    return 0 if not fails else 1


if __name__ == "__main__":
    sys.exit(main())

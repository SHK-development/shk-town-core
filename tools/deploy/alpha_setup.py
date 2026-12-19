"""알파 참가자 일괄 설정 (개발 서버 전용, 표준 라이브러리만).

참가자 표(CSV) 한 장으로 라이센스·전문 라이센스·공무직·창고·선물·시작 자금·(승인 시) 권한 그룹을 콘솔 명령으로 만든다.
기본은 미리보기다: 명령을 출력하고 <서버>/_deploy/alpha-setup-<시각>.txt에 남길 뿐 서버에 보내지 않는다.

  python -I tools/deploy/alpha_setup.py participants.csv            # 미리보기
  python -I tools/deploy/alpha_setup.py participants.csv --send     # 콘솔 호스트로 보낸다 (서버 tools/server/send.ps1)
  python -I tools/deploy/alpha_setup.py participants.csv --send --permissions   # 권한 그룹·화이트리스트까지 (승인된 경우만)

표 열 (예: alpha-participants.example.csv, 여러 값은 ';'로 구분, 빈 칸은 건너뜀):
  name       Minecraft 이름. 서버에 한 번 접속한 적이 있어야 한다 (명령이 오프라인 플레이어를 캐시에서만 찾는다)
  licenses   생활 라이센스: woodcutting;mining;fishing;farming;skinning        → /shklicense give
  pro        전문 라이센스 ID: crafting;cooking …                               → /shkpro grant (접속 중이면 자격증도 지급)
  civil      공무직 '기관:직급' 하나: cityhall:clerk                            → /shkcivil 임명
  storage    '장소:열 수' 목록                                                  → /shkstorage grant
  gifts      'CraftEngine ID:수량' 목록                                         → /shkgift give (선물함)
  money      시작 자금(원)                                                      → /shkbank reward … admin (장부에 남음)
  group      LuckPerms 그룹                                                     → lp user … parent add (--permissions일 때만)
  whitelist  y면 화이트리스트 추가                                              → whitelist add (--permissions일 때만)

다시 실행해도 안전하다: 라이센스·전문 라이센스는 이미 있으면 바꾸지 않고, 임명·창고는 같은 값을 다시 쓴다.
돈과 선물은 실행할 때마다 늘어나므로 보낸 기록(<서버>/_deploy/alpha-setup-sent.json)에 있는 명령은 다시 보내지 않는다.
이 기록은 보내기 **전에** 남긴다: 전송이 중간에 실패해 실제로 갔는지 모를 때 다시 실행해도 중복 지급되지 않는다.
그때는 서버 로그(또는 /shkbank 장부·선물함)로 확인하고, 받지 못한 사람의 행만 남긴 CSV로 --resend를 실행한다
(--resend는 CSV에 있는 행의 기록된 돈·선물을 모두 다시 보내므로 전체 CSV로 실행하면 중복 지급된다).
권한 그룹·화이트리스트는 권한 정책이라 --permissions 없이는 만들기만 하고 보내지 않는다.
"""
from __future__ import annotations

import argparse
import csv
import datetime as dt
import json
import re
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
CORE = HERE.parents[1]
NAME = re.compile(r"^[A-Za-z0-9_]{3,16}$")
ONCE = ("shkbank reward", "shkgift give")  # 실행할 때마다 늘어나는 지급
REASON = "알파 참가 설정"  # 관리 명령 사유 (POL-101, operations.md 8.2)


def license_ids() -> tuple[set[str], set[str]]:
    """Core 소스의 LicenseType에서 생활·전문 라이센스 ID를 읽는다 (명령과 같은 정의)."""
    src = (CORE / "core/src/main/java/kr/shkworld/shktown/core/license/LicenseType.java").read_text(encoding="utf-8")
    life, pro = set(), set()
    for lid, kind in re.findall(r'^\s+[A-Z_]+\("([a-z_]+)",\s*([^)]+)\)', src, re.M):
        (life if "LIFE" in kind else pro).add(lid)
    return life, pro


def civil_ranks(path: Path) -> dict[str, set[str]]:
    """civil-service.yml의 agencies.<기관>.ranks.<직급> 코드 (들여쓰기 기준의 가벼운 읽기)."""
    agencies: dict[str, set[str]] = {}
    section = agency = None
    in_ranks = False
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        indent = len(line) - len(line.lstrip())
        key = line.strip().split(":", 1)[0]
        if indent == 0:
            section = key
        elif section == "agencies" and indent == 2:
            agency = key
            agencies[agency] = set()
        elif section == "agencies" and indent == 6 and agency and in_ranks:
            agencies[agency].add(key)
        if section == "agencies" and indent == 4:
            in_ranks = key == "ranks"
    return agencies


def split(value: str | None) -> list[str]:
    return [v.strip() for v in (value or "").split(";") if v.strip()]


def build(rows: list[dict], life: set[str], pro: set[str], ranks: dict[str, set[str]]) -> tuple[list[tuple[str, str, bool]], list[str]]:
    """(참가자, 명령, 권한 명령 여부) 목록과 오류 목록."""
    out, errors = [], []
    seen = set()
    for i, r in enumerate(rows, start=2):
        name = (r.get("name") or "").strip()
        where = f"{i}행 {name or '(이름 없음)'}"
        if not NAME.match(name):
            errors.append(f"{where}: Minecraft 이름이 아니다")
            continue
        if name.lower() in seen:
            errors.append(f"{where}: 이름이 겹친다")
            continue
        seen.add(name.lower())
        cmds: list[tuple[str, bool]] = []
        for lid in split(r.get("licenses")):
            if lid not in life:
                errors.append(f"{where}: 생활 라이센스 아님 '{lid}' ({'/'.join(sorted(life))})")
            cmds.append((f"shklicense give {name} {lid} {REASON}", False))
        for lid in split(r.get("pro")):
            if lid not in pro:
                errors.append(f"{where}: 전문 라이센스 아님 '{lid}' ({'/'.join(sorted(pro))})")
            cmds.append((f"shkpro grant {name} {lid} {REASON}", False))
        civil = (r.get("civil") or "").strip()
        if civil:
            agency, _, rank = civil.partition(":")
            if rank not in ranks.get(agency, set()):
                errors.append(f"{where}: 기관:직급 아님 '{civil}' (기관 {'/'.join(sorted(ranks))})")
            cmds.append((f"shkcivil 임명 {name} {agency} {rank} {REASON}", False))
        for item in split(r.get("storage")):
            site, _, cols = item.rpartition(":")
            if not re.fullmatch(r"[a-z0-9_-]+", site) or not cols.isdigit() or not 1 <= int(cols) <= 6:
                errors.append(f"{where}: 창고는 '장소:열 수(1~6)' '{item}'")
            cmds.append((f"shkstorage grant {name} {site} {cols} {REASON}", False))
        for item in split(r.get("gifts")):
            iid, _, qty = item.rpartition(":")
            if not re.match(r"^[a-z0-9_]+:[a-z0-9_/]+$", iid) or not qty.isdigit() or not 1 <= int(qty) <= 64:
                errors.append(f"{where}: 선물은 'CraftEngine ID:수량(1~64)' '{item}'")
            cmds.append((f"shkgift give {name} {iid} {qty} 7일 알파 참가 지급 -- 알파 참가 선물", False))
        money = (r.get("money") or "").strip().replace(",", "")
        if money:
            if not money.isdigit() or int(money) <= 0:
                errors.append(f"{where}: 시작 자금은 양의 정수 '{money}'")
            cmds.append((f"shkbank reward {name} {money} admin 알파 시작 자금", False))
        group = (r.get("group") or "").strip()
        if group:
            if not re.match(r"^[a-z0-9_-]+$", group):
                errors.append(f"{where}: 그룹 이름 '{group}'")
            cmds.append((f"lp user {name} parent add {group}", True))
        if (r.get("whitelist") or "").strip().lower() in ("y", "yes", "1", "true"):
            cmds.append((f"whitelist add {name}", True))
        out += [(name, c, perm) for c, perm in cmds]
    return out, errors


def workspace() -> Path:
    common = subprocess.run(["git", "-C", str(HERE), "rev-parse", "--path-format=absolute", "--git-common-dir"],
                            capture_output=True, text=True, check=True).stdout.strip()
    return Path(common).resolve().parents[2]


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("csv", type=Path)
    ap.add_argument("--target", default="dev")
    ap.add_argument("--send", action="store_true", help="콘솔 호스트로 보낸다 (기본은 미리보기)")
    ap.add_argument("--permissions", action="store_true", help="권한 그룹·화이트리스트도 보낸다 (승인된 경우만)")
    ap.add_argument("--resend", action="store_true", help="CSV 행의 기록된 돈·선물 지급도 모두 다시 보낸다 (받지 못한 사람만 남긴 CSV로)")
    a = ap.parse_args()

    t = json.loads((HERE / "targets.json").read_text(encoding="utf-8"))[a.target]
    if t.get("kind") != "dev":
        raise SystemExit(f"운영 대상({a.target})은 이 도구로 설정하지 않는다. 운영 반영은 별도 승인 절차를 따른다.")
    server = Path(t["server"].replace("{workspace}", str(workspace())))
    life, pro = license_ids()
    ranks = civil_ranks(CORE / "plugin/src/main/resources/civil-service.yml")
    with a.csv.open(encoding="utf-8-sig", newline="") as f:
        rows = list(csv.DictReader(f))
    plan, errors = build(rows, life, pro, ranks)
    if errors:
        for e in errors:
            print("[FAIL]", e)
        print(f"[FAIL] 오류 {len(errors)}건: 아무것도 보내지 않았다")
        return 1

    sent_path = server / "_deploy" / "alpha-setup-sent.json"
    sent = json.loads(sent_path.read_text(encoding="utf-8")) if sent_path.exists() else []
    send, held, skipped = [], [], []
    for name, cmd, perm in plan:
        if perm and not a.permissions:
            held.append(cmd)
        elif cmd.startswith(ONCE) and cmd in sent and not a.resend:
            skipped.append(cmd)
        else:
            send.append(cmd)
    stamp = dt.datetime.now().strftime("%Y%m%d-%H%M%S")
    record = server / "_deploy" / f"alpha-setup-{stamp}.txt"
    record.parent.mkdir(parents=True, exist_ok=True)
    record.write_text("\n".join(send) + "\n", encoding="utf-8")

    print(f"[INFO] 참가자 {len(rows)}명, 보낼 명령 {len(send)}개 → {record}")
    for c in send:
        print("  " + c)
    for c in skipped:
        print("[SKIP] 이미 보낸 지급:", c)
    for c in held:
        print("[HOLD] 권한 정책 (--permissions 필요):", c)
    if not a.send:
        print("[DRY] 미리보기만 했다. 보내려면 --send")
        return 0
    if not send:
        print("[OK] 보낼 명령이 없다")
        return 0
    # 돈·선물은 보내기 전에 기록한다 (중간 실패 뒤 재실행해도 중복 지급하지 않게)
    sent_path.write_text(json.dumps(sorted(set(sent) | {c for c in send if c.startswith(ONCE)}), ensure_ascii=False, indent=1),
                         encoding="utf-8")
    sender = server / "tools/server/send.ps1"
    done = subprocess.run(["powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", str(sender), *send],
                          capture_output=True, text=True, encoding="utf-8", errors="replace")
    if done.returncode != 0:
        print("[FAIL] 콘솔 호스트로 보내지 못했다:", done.stderr.strip()[-400:])
        print("[CHECK] 돈·선물은 보낸 것으로 기록했다. 서버 로그·장부로 실제 지급을 확인하고, 받지 못한 사람의 행만 남긴 CSV로 --resend "
              "(전체 CSV로 --resend하면 이미 받은 사람에게 다시 지급된다)")
        return 1
    print(f"[SENT] {len(send)}개. 결과는 서버 콘솔(logs/latest.log)에서 확인: '이미 … 바꾸지 않았습니다', 'target-unknown'(접속 기록 없음)")
    return 0


if __name__ == "__main__":
    sys.exit(main())

"""DeluxeMenus NPC 메뉴 정합성 검사 (docs/specs/living/npc-gui.md 4장).

사용: python tools/check-menus.py <gui_menus 폴더>
shk_*.yml의 클릭 동작이 [close]와 [player] 명령뿐인지 확인한다. YAML 라이브러리 없이 줄 단위로 검사한다.
"""
import pathlib
import re
import sys

ALLOWED = ("[close]", "[player] ")
# 메뉴에서 쓰지 않는 키: 열 때 실행되는 명령, 아이템 투입 등
FORBIDDEN_KEYS = ("open_commands", "close_commands", "register_command", "allow_input", "args")


def check(path):
    problems = []
    in_commands = None
    for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        text = line.strip()
        if not text or text.startswith("#"):
            continue
        indent = len(line) - len(line.lstrip())
        key = re.match(r"([A-Za-z_]+)\s*:(.*)", text)
        if in_commands is not None:
            if text.startswith("- "):
                action = text[2:].strip().strip("'\"")
                if not action.startswith(ALLOWED):
                    problems.append(f"{path.name}:{number} 허용하지 않은 동작: {action}")
                continue
            in_commands = None
        if key:
            name, rest = key.group(1), key.group(2).strip()
            if name in FORBIDDEN_KEYS and indent >= 0:
                problems.append(f"{path.name}:{number} 허용하지 않은 키: {name}")
            if name.endswith("_commands"):
                if rest:
                    problems.append(f"{path.name}:{number} 명령은 줄 목록으로 쓴다: {name}")
                in_commands = indent
    return problems


def main():
    files = sorted(pathlib.Path(sys.argv[1]).glob("shk_*.yml"))
    if not files:
        print("검사할 shk_*.yml이 없습니다")
        return 1
    problems = [p for f in files for p in check(f)]
    for problem in problems:
        print(problem)
    print(f"메뉴 {len(files)}개 검사, 문제 {len(problems)}건")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())

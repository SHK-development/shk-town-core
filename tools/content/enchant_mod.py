"""개조서·인첸트 목록(xlsx)을 enchant-mod.yml의 목록 부분으로 옮기고, 옮긴 값을 원문과 한 줄씩 대조한다.

  python -I tools/content/enchant_mod.py write <목록.xlsx>   목록 구간을 새로 쓴다 (이미 있는 개조 ID는 유지)
  python -I tools/content/enchant_mod.py check <목록.xlsx>   yml을 원문 표기로 되돌려 모든 줄을 비교한다

목록 구간은 yml의 '# === 목록 시작'과 '# === 목록 끝' 사이다. 그 밖의 설정은 건드리지 않는다.
"""
import re
import sys
import xml.etree.ElementTree as ET
import zipfile
from decimal import Decimal
from pathlib import Path

import yaml

YML = Path(__file__).resolve().parents[2] / "plugin/src/main/resources/enchant-mod.yml"
BEGIN, END = "# === 목록 시작", "# === 목록 끝"
MAIN = "{http://schemas.openxmlformats.org/spreadsheetml/2006/main}"
REL = "{http://schemas.openxmlformats.org/officeDocument/2006/relationships}id"

ENCHANTS = {"체력": "health", "이동속도": "speed", "나약함": "weakness", "강타": "smash", "벌목 속도": "wood_speed",
            "벌목 행운": "wood_luck", "채광 속도": "mine_speed", "채광 행운": "mine_luck", "낚시 속도": "fish_speed",
            "낚시 행운": "fish_luck", "대식가": "glutton", "수분 보충": "hydration", "절식": "fasting", "수분 유지": "retention",
            "수영 속도": "swim", "잠수": "dive", "호흡": "breath", "등반": "climb", "은신": "stealth", "역행": "backstep",
            "낙법": "landing", "날카로움": "sharpness", "내구성": "durability", "밀치기": "push", "도축 행운": "slaughter_luck",
            "가벼움": "lightness"}
# 원문의 효과 이름 → (BuffEffect, 부호). 부호 -1은 원문이 감소·페널티를 양수로 적은 줄이다.
EFFECTS = {"최대 체력 증가": ("max_health", 1), "최대 체력 감소": ("max_health", -1),
           "이동속도 증가": ("speed", 1), "이동속도 감소": ("speed", -1), "주손 장착 중 이동속도 증가": ("held_speed", 1),
           "수영 속도 증가": ("swim_speed", 1), "수면 수영 속도 증가": ("swim_speed", 1), "수중 이동속도 증가": ("dive_speed", 1),
           "수중 호흡 시간 증가": ("breath", 1), "등반 속도 증가": ("climb_speed", 1), "사다리 이동속도 증가": ("climb_speed", 1),
           "웅크리기 속도 증가": ("sneak_speed", 1), "웅크리기 이동속도 증가": ("sneak_speed", 1), "후진 속도 증가": ("back_speed", 1),
           "배고픔 회복량 증가": ("restore_hunger", 1), "갈증 회복량 증가": ("restore_thirst", 1),
           "배고픔 소모 감소": ("save_hunger", 1), "배고픔 소모 증가": ("save_hunger", -1), "갈증 소모 감소": ("save_thirst", 1),
           "낙하 피해 감소": ("fall_guard", 1), "맨손 공격력 증가": ("damage_fist", 1), "근접 공격력 증가": ("damage_melee", 1),
           "넉백 거리 증가": ("knockback", 1), "근접 넉백 거리 증가": ("knockback", 1), "사용 시 내구도 감소 방지": ("keep_durability", 1),
           "도축 2배 증가": ("double_slaughter", 1), "도축 추가 획득 확률 증가": ("extra_slaughter", 1)}
for ko, wait, item in (("벌목", "worktime_wood", "wood"), ("채광", "worktime_mine", "mine"), ("낚시", "fish_wait", "fish")):
    EFFECTS |= {f"{ko} 시간 감소": (wait, 1), f"{ko} 시간 증가": (wait, -1), f"{ko} 2배 증가": (f"double_{item}", 1),
                f"{ko} 2배 감소": (f"double_{item}", -1), f"{ko} 추가 획득 확률 증가": (f"extra_{item}", 1)}
TARGETS = {"의류": ["clothing"], "의류(신발 제외)": ["clothing", "-feet"], "의류(상의 제외)": ["clothing", "-top"],
           "신발": ["feet"], "하의": ["legs"], "상의": ["top"], "겉옷": ["outer"], "겉옷 전용": ["outer"],
           "곡괭이": ["pickaxe"], "도끼": ["axe"], "낚싯대": ["rod"], "근접무기": ["melee"]}
KINDS = {"채광": "mine", "낚시": "fish", "벌목": "wood", "체력": "health", "이동": "move", "배고픔": "hunger", "갈증": "thirst",
         "공격": "attack", "수영": "swim", "은신": "sneak", "도축": "slaughter", "밀치기": "push", "낙법": "landing", "등반": "climb"}
ROMAN = ["I", "II", "III", "IV"]


def sheets(path):
    """시트 이름 → 줄 목록. 줄은 열 글자 → 문자열이다."""
    book = zipfile.ZipFile(path)
    shared = [''.join(t.text or '' for t in si.iter(MAIN + 't')) for si in ET.fromstring(book.read('xl/sharedStrings.xml'))] \
        if 'xl/sharedStrings.xml' in book.namelist() else []
    targets = {r.get('Id'): r.get('Target') for r in ET.fromstring(book.read('xl/_rels/workbook.xml.rels'))}
    result = {}
    for sheet in ET.fromstring(book.read('xl/workbook.xml')).find(MAIN + 'sheets'):
        target = targets[sheet.get(REL)]
        rows = []
        for row in ET.fromstring(book.read(target[1:] if target.startswith('/') else 'xl/' + target)).iter(MAIN + 'row'):
            cells = {}
            for cell in row:
                value, inline = cell.find(MAIN + 'v'), cell.find(MAIN + 'is')
                text = shared[int(value.text)] if cell.get('t') == 's' and value is not None else value.text if value is not None \
                    else ''.join(t.text or '' for t in inline.iter(MAIN + 't')) if inline is not None else ''
                cells[re.sub(r'\d+', '', cell.get('r'))] = (text or '').strip()
            rows.append(cells)
        result[sheet.get('name')] = rows[3:]  # 제목, 설명, 열 이름
    return result


def num(text):
    """엑셀의 부동소수 끝자리를 정리한 십진수."""
    return round(Decimal(text), 9).normalize()


def plain(value):
    return format(value.normalize() + 0, 'f')


def percent(text):
    return plain(num(text) * 100)


def effect(text):
    """'채광 시간 감소 0.5~1.5%' → ('worktime_mine', '0.5~1.5'). 비율과 확률은 0.1 간격이라 소수 한 자리로 적는다."""
    name, low, high, unit = re.fullmatch(r'(.+?) ([\d.]+)(?:~([\d.]+))?\s*(HP|%p|%|)', text).groups()
    key, sign = EFFECTS[name]
    low, high = Decimal(low), Decimal(high or low)
    if sign < 0:
        low, high = -high, -low
    show = (lambda v: f'{v:.1f}') if unit.startswith('%') else (lambda v: format(v, 'f'))
    return key, show(low) if low == high else f'{show(low)}~{show(high)}'


def targets(text):
    names = []
    for part in text.split(' · '):
        names += TARGETS[part]
    return names


def mod_ids(rows):
    """(꾸러미, 계열, 수식어) → ID. 이미 있는 것은 그대로 두고 새 줄만 다음 번호를 받는다: 플레이어가 가진 개조서가 ID를 들고 있다."""
    old = {(str(m['pack']), m['kind'], m['name']): key for key, m in (load().get('mods') or {}).items()} if YML.exists() else {}
    ids, used = {}, set(old.values())
    for row in rows:
        key = (row['A'], row['B'], row['C'])
        if key in ids:
            raise SystemExit(f'같은 꾸러미와 계열에 같은 수식어가 두 번 있습니다: {key}')
        if key in old:
            ids[key] = old[key]
            continue
        n = 1
        while (name := f"p{row['A']}_{KINDS[row['B']]}_{n:02d}") in used:
            n += 1
        used.add(name)
        ids[key] = name
    return ids


def load():
    return yaml.safe_load(YML.read_text(encoding='utf-8')) or {}


def write(path):
    book = sheets(path)
    values = {}
    for row in book['수치확률']:
        values.setdefault((row['A'], row['B']), []).append((plain(num(row['D'])), percent(row['F'])))
    out = ['# 인첸트. chance = 그 종류를 얻은 뒤 등급이 나올 확률(%), values = 붙일 때 정하는 수치와 확률(%)을 "수치=확률"로 적은 것.',
           'enchants:']
    grades = {}
    for row in book['인첸트']:
        grades.setdefault(row['A'], []).append(row)
    for name, rows in grades.items():
        key, sign = EFFECTS[rows[0]['C']]
        out += [f"  {ENCHANTS[name]}:", f"    name: '{name}'", f"    effect: {key}", "    grades:"]
        for row in rows:
            listed = ', '.join(f"'{'-' if sign < 0 else ''}{v}={p}'" for v, p in values[(name, row['B'])])
            out.append(f"      - {{chance: {percent(row['H'])}, values: [{listed}]}}")
    out += ['', '# 알 수 없는 인첸트 서적. categories = 장비 분류의 확률(%), enchants = 종류의 확률(%).', 'books:']
    share = {row['A']: percent(row['B']) for row in book['기준']}
    listed = {}
    for row in book['서적개봉']:
        listed.setdefault(row['A'], []).append(row)
    for number, rows in listed.items():
        split = f"{{handheld: {share['휴대 장비']}}}" if num(rows[0]['G']) else f"{{clothing: {share['의류']}, accessory: {share['악세사리']}}}"
        out += [f"  '{number}':", f"    item: 'shktown:enchant_book_{number}'", f"    categories: {split}", "    enchants:"]
        out += [f"      {ENCHANTS[row['B']]}: {percent(row['D'])}" for row in rows]
    out += ['', '# 개조. pack = 나오는 꾸러미, name = 장비 이름 앞에 붙는 수식어, grade = 내부 등급(유저에게 보이지 않는다),',
            '# targets = 적용 부위 (clothing은 clothing-slots 전체, -feet은 신발 제외). chance가 없는 개조는 꾸러미의 남은 확률을 똑같이 나눈다.',
            '# buffs의 음수는 페널티다. 1.0~3.0은 0.1 간격, 1~3은 1 간격으로 뽑는다. ID는 플레이어의 개조서에 저장되므로 바꾸지 않는다.', 'mods:']
    ids = mod_ids(book['개조목록'])
    for row in book['개조목록']:
        buffs = ', '.join('%s: %s' % effect(row[c]) for c in 'EFG' if row[c] != '—')
        chance = f"chance: {percent(row['I'])}, " if '확정' in row['J'] else ''
        out.append(f"  {ids[(row['A'], row['B'], row['C'])]}: {{pack: '{row['A']}', name: '{row['C']}', kind: '{row['B']}', "
                   f"grade: '{row['D']}', {chance}targets: [{', '.join(targets(row['H']))}], buffs: {{{buffs}}}}}")
    text = YML.read_text(encoding='utf-8')
    head, rest = text.split(BEGIN, 1)
    line, rest = rest.split('\n', 1)
    tail = rest.split(END, 1)[1]
    YML.write_text(head + BEGIN + line + '\n' + '\n'.join(out) + '\n' + END + tail, encoding='utf-8', newline='\n')


def check(path):
    """yml을 읽어 원문의 각 줄이 말하는 값과 견준다. write의 변환표를 거꾸로 쓰지 않고 원문 쪽 숫자를 직접 센다."""
    book, data, wrong, seen = sheets(path), load(), [], 0

    def same(where, expected, actual):
        nonlocal seen
        seen += 1
        if expected != actual:
            wrong.append(f'{where}: 원문 {expected} / 설정 {actual}')

    by_name = {e['name']: (key, e) for key, e in data['enchants'].items()}
    same('인첸트 종류 수', len({r['A'] for r in book['인첸트']}), len(by_name))
    for row in book['인첸트']:
        _, enchant = by_name[row['A']]
        grade = enchant['grades'][ROMAN.index(row['B'])]
        rolled = [abs(Decimal(v.split('=')[0])) for v in grade['values']]
        same(f"인첸트 {row['A']} {row['B']}", (row['C'], num(row['D']), num(row['E']), num(row['H']) * 100, num(row['I']) * 100),
             (row['C'] if (enchant['effect'], -1 if grade['values'][0].startswith('-') else 1) == EFFECTS[row['C']] else enchant['effect'],
              min(rolled), max(rolled), Decimal(str(grade['chance'])), sum(Decimal(v.split('=')[1]) for v in grade['values'])))
    for row in book['수치확률']:
        grade = by_name[row['A']][1]['grades'][ROMAN.index(row['B'])]
        rolled = {abs(Decimal(v.split('=')[0])): Decimal(v.split('=')[1]) for v in grade['values']}
        same(f"수치 {row['A']} {row['B']} {row['D']}", num(row['F']) * 100, rolled.get(num(row['D'])))
    same('수치 줄 수', len(book['수치확률']), sum(len(g['values']) for e in data['enchants'].values() for g in e['grades']))
    for row in book['서적개봉']:
        opened = data['books'][row['A']]
        key, enchant = by_name[row['B']]
        kind = Decimal(str(opened['enchants'].get(key, -1)))
        cats = {c: Decimal(str(opened['categories'].get(c, 0))) for c in ('clothing', 'accessory', 'handheld')}
        chances = [Decimal(str(g['chance'])) for g in enchant['grades']]
        same(f"서적 {row['A']} {row['B']}",
             (row['C'], *(num(row[c]) for c in 'DEFG'), *(num(row[c]) for c in 'HIJK' if row.get(c) and row[c] != '—')),
             (ROMAN[len(chances) - 1], kind / 100, *(kind * cats[c] / 10000 for c in cats), *(kind * c / 10000 for c in chances)))
    same('서적 줄 수', len(book['서적개봉']), sum(len(b['enchants']) for b in data['books'].values()))
    mods = {(m['pack'], m['kind'], m['name']): m for m in data['mods'].values()}
    same('개조 줄 수', len(book['개조목록']), len(data['mods']))
    for row in book['개조목록']:
        mod = mods.get((row['A'], row['B'], row['C']))
        where = f"개조 {row['A']} {row['B']} {row['C']}"
        if mod is None:
            wrong.append(where + ': 설정에 없음')
            continue
        pack = [m for m in data['mods'].values() if m['pack'] == row['A']]
        fixed = sum((Decimal(str(m['chance'])) for m in pack if 'chance' in m), Decimal(0))
        chance = Decimal(str(mod['chance'])) if 'chance' in mod else (100 - fixed) / sum('chance' not in m for m in pack)
        expected = {}
        for column in 'EFG':
            if row[column] != '—':
                name = re.sub(r' [\d.~]+\s*(HP|%p|%|)$', '', row[column])
                numbers = [Decimal(n) for n in re.findall(r'[\d.]+', row[column][len(name):])]
                key, sign = EFFECTS[name]
                expected[key] = sorted({sign * n for n in numbers})
        actual = {key: sorted({Decimal(n) for n in str(value).split('~')}) for key, value in mod['buffs'].items()}
        tenth = all('.' in str(mod['buffs'][EFFECTS[re.sub(r' [\d.~]+\s*%p?$', '', row[c])][0]]) for c in 'EFG' if '%' in row[c])
        same(where, (row['D'], expected, targets(row['H']), round(num(row['I']) * 100, 6), True),
             (mod['grade'], actual, mod['targets'], round(chance, 6), tenth))
    for line in wrong:
        print(line)
    print(f'대조 {seen}줄, 다른 줄 {len(wrong)}개')
    return 1 if wrong else 0


if __name__ == '__main__':
    if len(sys.argv) != 3 or sys.argv[1] not in ('write', 'check'):
        raise SystemExit(__doc__)
    sys.exit(write(sys.argv[2]) if sys.argv[1] == 'write' else check(sys.argv[2]))

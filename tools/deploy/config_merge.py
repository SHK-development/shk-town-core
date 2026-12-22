"""SHKTown 설정 파일 3방향 병합 (배포 도구용, 표준 라이브러리만 사용).

base   = 지금 서버에 있는 JAR(이전 버전)의 기본 설정
server = 서버의 실제 설정 파일 (운영자·서버 고유 값)
new    = 배포할 JAR의 기본 설정

규칙 (키 단위, 값 블록은 줄 그대로 비교한다)
- base에 있던 키의 서버 삭제와 명시적 빈 매핑은 유지한다 [server-deleted, server-empty].
- 새 키(new에만 있음)            → 새 기본값을 넣는다            [new-key]
- 서버 값 == base                 → 새 기본값을 쓴다(기본값 변경 전파) [default-changed]
- 서버 값 != base                 → 서버 값을 유지한다            [kept]
- 서버 값 != base, new != base    → 서버 값을 유지하고 확인 표시   [conflict]
- base를 모를 때 서버 값 != new   → 서버 값을 유지한다            [kept]
- 서버에만 있는 키(base·new 없음) → 부모 아래에 그대로 둔다      [server-only]
  (server_only='drop'이면 넣지 않는다 [server-only-dropped]. 서버 고유 항목인지 낡은 항목인지 자동으로 알 수 없어
   배포 도구는 이런 키가 있으면 운영자에게 keep/drop을 고르게 한다)
- base·서버에 있고 new에 없는 키  → 파일 끝에 주석으로 남긴다     [removed]
- new의 섹션을 서버가 {ref: <id>}(locations.yml 지점·구역)로 적음 → 서버 블록을 통째로 쓴다 [kept-ref]
보호 키(DB 연결·인증정보)는 base와 같아도 항상 서버 값을 유지하고, 출력에서 값을 가린다.

출력 파일은 새 기본 파일의 순서·주석을 따르고, 서버 파일의 줄바꿈(CRLF/LF)을 유지한다.
YAML 전체를 해석하지 않는다. 지원 범위: 들여쓰기 블록 매핑, 블록 시퀀스(키의 값 전체를 하나로 비교),
한 줄 스칼라·흐름 표기, 여러 줄 문자열(| >). 앵커·병합 키(<<)·한 줄 안의 여러 문서는 지원하지 않는다.
"""
import io
import json
import re
import sys

PROTECTED = re.compile(r'(password|passwd|secret|token|jdbc|username|(^|\.)user$|(^|\.)url$|api[-_]?key)', re.I)
REF_FLOW = re.compile(r'^\{.*\bref\s*:')  # 한 줄 맵 {ref: <id>} (locations.yml 지점·구역)
KEY_RE = re.compile(r'''^(\s*)("[^"]*"|'[^']*'|[^\s#'"\-][^:#]*?)\s*:(\s+|$)(.*)$''')


def _indent(line):
    return len(line) - len(line.lstrip(' '))


def _is_noise(line):
    s = line.strip()
    return s == '' or s.startswith('#')


def parse(text):
    """경로 → {'start','end','indent','leaf'} (줄 번호 [start, end)). 문서 구분선(---)은 무시."""
    lines = text.splitlines()
    nodes = {}
    stack = []  # (indent, path)
    i = 0
    n = len(lines)
    while i < n:
        line = lines[i]
        if _is_noise(line) or line.strip() in ('---', '...') or line.lstrip().startswith('- '):
            i += 1
            continue
        m = KEY_RE.match(line)
        if not m:
            i += 1
            continue
        ind = len(m.group(1))
        name = m.group(2).strip().strip('"').strip("'")
        while stack and stack[-1][0] >= ind:
            stack.pop()
        path = '.'.join([p for _, p in stack] + [name])
        rest = m.group(4).split(' #')[0].strip()
        # 블록 끝: 더 깊은 들여쓰기, 같은 깊이의 시퀀스 항목, 빈 줄·주석이 이어지는 동안
        j = i + 1
        while j < n:
            l2 = lines[j]
            if _is_noise(l2):
                j += 1
                continue
            ind2 = _indent(l2)
            if ind2 > ind or (ind2 == ind and l2.lstrip().startswith('- ') and rest == ''):
                j += 1
                continue
            break
        end = j
        while end > i + 1 and _is_noise(lines[end - 1]):
            end -= 1
        # 자식 키가 있으면 컨테이너(매핑), 아니면 값 전체가 하나의 잎
        leaf = True
        if rest == '' or rest.startswith('#'):
            for k in range(i + 1, end):
                if _is_noise(lines[k]):
                    continue
                leaf = lines[k].lstrip().startswith('- ') or not KEY_RE.match(lines[k])
                break
        elif rest in ('|', '>', '|-', '>-', '|+', '>+'):
            leaf = True
        nodes[path] = {'start': i, 'end': end, 'indent': ind, 'leaf': leaf}
        if leaf:
            i = end
            continue
        stack.append((ind, name))
        i += 1
    return nodes, lines


def _value(lines, node):
    """비교용 값: 키 이름을 뺀 값 부분과 하위 줄(주석·빈 줄·들여쓰기 차이 제외)."""
    first = lines[node['start']]
    m = KEY_RE.match(first)
    head = m.group(4).split(' #')[0].strip() if m else ''
    body = []
    for k in range(node['start'] + 1, node['end']):
        l = lines[k]
        if _is_noise(l):
            continue
        body.append((_indent(l) - node['indent'], l.strip()))
    return (head, tuple(body))


def _reindent(block, delta):
    if delta == 0:
        return block
    out = []
    for l in block:
        if l.strip() == '':
            out.append(l)
        elif delta > 0:
            out.append(' ' * delta + l)
        else:
            cut = min(-delta, _indent(l))
            out.append(l[cut:])
    return out


def is_protected(path):
    return bool(PROTECTED.search(path))


def merge(base_text, server_text, new_text, server_only='keep', drop_paths=()):
    """병합 결과 텍스트와 변경 목록을 돌려준다. base_text가 None이면 2방향."""
    newline = '\r\n' if '\r\n' in server_text else '\n'
    bn, bl = parse(base_text) if base_text is not None else ({}, [])
    sn, sl = parse(server_text)
    nn, nl = parse(new_text)
    changes = []
    replace = {}  # new의 path → 넣을 줄 목록

    # new의 부모를 먼저 방문한다. 통째로 보존하거나 지운 구간의 자식은 처리하지 않는다.
    whole_blocks = set()
    for path, node in nn.items():
        if any(path.startswith(parent + '.') for parent in whole_blocks):
            continue
        if path not in sn:
            if path in bn:
                replace[path] = []
                whole_blocks.add(path)
                changes.append(('server-deleted', path))
            elif node['leaf']:
                changes.append(('new-key', path))
            continue
        snode = sn[path]
        head = _value(sl, snode)[0] if snode['leaf'] else ''
        if re.fullmatch(r'\{\s*\}', head):
            kind = 'server-empty'
        elif not node['leaf'] and (REF_FLOW.match(head) or path + '.ref' in sn):
            kind = 'kept-ref'
        else:
            kind = None
        if kind:
            replace[path] = _reindent(sl[snode['start']:snode['end']], node['indent'] - snode['indent'])
            whole_blocks.add(path)
            changes.append((kind, path))
            continue
        if not node['leaf']:
            continue
        sv, nv = _value(sl, sn[path]), _value(nl, node)
        if sv == nv:
            continue
        snode = sn[path]
        block = _reindent(sl[snode['start']:snode['end']], node['indent'] - snode['indent'])
        if is_protected(path):
            replace[path] = block
            changes.append(('kept-protected', path))
            continue
        if path in bn:
            bv = _value(bl, bn[path])
            if sv == bv:
                changes.append(('default-changed', path))
                continue
            replace[path] = block
            changes.append(('conflict' if nv != bv else 'kept', path))
        else:
            replace[path] = block
            changes.append(('kept', path))

    # 서버에만 있는 키: new에 부모 컨테이너가 있으면 그 끝에 넣는다
    inserts = {}  # new 줄 번호(삽입 위치) → 줄 목록
    removed = []
    covered = set(whole_blocks)
    for path, snode in sorted(sn.items(), key=lambda kv: kv[1]['start']):
        if path in nn or any(path.startswith(c + '.') for c in covered):
            continue
        parent = path.rsplit('.', 1)[0] if '.' in path else ''
        if path in bn:
            if not any(path.startswith(c + '.') for c in covered):
                removed.append(path)
                covered.add(path)
            continue
        if parent and parent not in nn:
            continue  # 더 위의 조상에서 처리된다
        if parent and nn[parent]['leaf']:
            continue  # 부모가 통째로 값(시퀀스 등)이면 위에서 이미 처리
        covered.add(path)
        if server_only == 'drop' or path in drop_paths:
            changes.append(('server-only-dropped', path))
            continue
        block = sl[snode['start']:snode['end']]
        if parent:
            pnode = nn[parent]
            child_indent = None
            for k in range(pnode['start'] + 1, pnode['end']):
                if not _is_noise(nl[k]):
                    child_indent = _indent(nl[k])
                    break
            if child_indent is None:
                child_indent = pnode['indent'] + 2
            at = pnode['end']
        else:
            child_indent = 0
            at = len(nl)
        block = _reindent(block, child_indent - snode['indent'])
        inserts.setdefault(at, []).extend(block)
        changes.append(('server-only', path))

    out = []
    skip_until = -1
    starts = {node['start']: path for path, node in nn.items() if path in replace}
    for idx, line in enumerate(nl):
        if idx in inserts:
            out.extend(inserts.pop(idx))
        if idx < skip_until:
            continue
        if idx in starts:
            node = nn[starts[idx]]
            out.extend(replace[starts[idx]])
            skip_until = node['end']
            continue
        out.append(line)
    for at in sorted(inserts):
        out.extend(inserts[at])
    if removed:
        out.append('')
        out.append('# [deploy] 새 JAR 기본 설정에 없는 키입니다(코드가 더 이상 읽지 않을 수 있음). 확인 후 지우세요.')
        for path in removed:
            snode = sn[path]
            for l in sl[snode['start']:snode['end']]:
                out.append('# ' + l if l.strip() else '#')
            changes.append(('removed', path))
    text = newline.join(out) + newline
    return text, changes


def overlay(base_text, server_text, new_text):
    """덮어쓰기 파일 모드 (messages.yml): 서버 파일에는 운영자가 바꾼 키만 둔다.
    나머지 키는 플러그인이 실행 중에 JAR 기본값으로 채운다(Core Messages). 그래서 새 키를 넣지 않는다.
    - 서버 값 == base 기본값  → 지운다(운영자 값이 아님, 새 JAR 값이 적용됨)  [overlay-dropped-default]
    - 서버 값 != base         → 유지                                            [kept]
    - new에 없는 키           → 주석으로 남긴다                                 [removed]
    - base를 모르면 지우지 않는다                                               [kept]
    출력은 서버 파일의 머리말·순서·주석을 따른다. 내용이 없어진 상위 키는 함께 지운다."""
    newline = '\r\n' if '\r\n' in server_text else '\n'
    bn, bl = parse(base_text) if base_text is not None else ({}, [])
    sn, sl = parse(server_text)
    nn, _ = parse(new_text)
    changes = []
    drop = set()
    removed = []
    header_end = min((n['start'] for n in sn.values()), default=len(sl))  # 첫 키 앞 머리말은 지우지 않는다
    while header_end > 0 and sl[header_end - 1].strip().startswith('#'):
        header_end -= 1  # 첫 키에 붙은 주석은 머리말이 아니라 그 키의 설명
    while header_end > 0 and sl[header_end - 1].strip() == '':
        header_end -= 1
    for path, node in sn.items():
        if not node['leaf']:
            continue
        if path not in nn and (path not in bn or _value(sl, node) != _value(bl, bn[path])):
            removed.append(path)
            drop.update(range(node['start'], node['end']))
            continue
        if path in bn and _value(sl, node) == _value(bl, bn[path]):
            drop.update(range(node['start'], node['end']))
            k = node['start'] - 1  # 키 바로 위의 설명 주석도 함께 지운다
            while k >= 0 and sl[k].strip().startswith('#') and k >= header_end:
                drop.add(k)
                k -= 1
            changes.append(('overlay-dropped-default', path))
        else:
            changes.append(('kept', path))
    containers = {path for path, node in sn.items() if not node['leaf']}
    lines = [l for i, l in enumerate(sl) if i not in drop]
    while True:  # 자식이 모두 빠진 상위 키를 지운다
        text = '\n'.join(lines)
        nodes, lines = parse(text)
        empty = []
        for path, node in nodes.items():
            # 원래 서버 파일에서 상위 키(매핑)였는데 값·자식이 남지 않은 것만 지운다 (원래 빈 값인 키는 둔다)
            if path not in containers:
                continue
            m = KEY_RE.match(lines[node['start']])
            if m and m.group(4).split(' #')[0].strip():
                continue
            if any(not _is_noise(lines[k]) for k in range(node['start'] + 1, node['end'])):
                continue
            empty.append(node['start'])
            k = node['start'] - 1  # 상위 키 바로 위의 절 주석도 함께
            while k >= 0 and lines[k].strip().startswith('#') and k >= header_end:
                empty.append(k)
                k -= 1
        if not empty:
            break
        lines = [l for i, l in enumerate(lines) if i not in set(empty)]
    if removed:
        lines.append('')
        lines.append('# [deploy] 새 JAR 기본 설정에 없는 키입니다(코드가 더 이상 읽지 않을 수 있음). 확인 후 지우세요.')
        for path in removed:
            node = sn[path]
            for l in sl[node['start']:node['end']]:
                lines.append('# ' + l if l.strip() else '#')
            changes.append(('removed', path))
    if all(_is_noise(l) for l in lines[header_end:]):
        first_key = min((n['start'] for n in sn.values()), default=len(sl))
        lines = sl[:first_key]  # 남은 키가 없으면 원래 첫 키 앞의 머리말만
    out = []  # 빈 줄이 여러 개 이어지면 하나로
    for l in lines:
        if l.strip() == '' and out and out[-1].strip() == '':
            continue
        out.append(l)
    lines = out
    while lines and lines[-1].strip() == '':
        lines.pop()
    return newline.join(lines) + newline, changes


def main(argv):
    """사용: config_merge.py <base|-> <server> <new> <out> [--json] [--drop-server-only] [--drop <키 경로>]... [--overlay]  (base '-' = 모름)"""
    if len(argv) < 5:
        print(main.__doc__)
        return 2
    read = lambda p: io.open(p, encoding='utf-8-sig', newline='').read()
    base = None if argv[1] == '-' else read(argv[1])
    drops = [argv[i + 1] for i, a in enumerate(argv[:-1]) if a == '--drop']
    if '--overlay' in argv:
        text, changes = overlay(base, read(argv[2]), read(argv[3]))
    else:
        text, changes = merge(base, read(argv[2]), read(argv[3]), 'drop' if '--drop-server-only' in argv else 'keep', drops)
    io.open(argv[4], 'w', encoding='utf-8', newline='').write(text)
    if '--json' in argv:
        print(json.dumps([{'kind': k, 'path': p} for k, p in changes], ensure_ascii=False))
    else:
        for k, p in changes:
            print(f'{k}\t{p}')
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv))

"""config_merge 규칙 테스트: python -I tools/deploy/test_config_merge.py"""
import importlib.util
import os
import unittest

_spec = importlib.util.spec_from_file_location('config_merge', os.path.join(os.path.dirname(os.path.abspath(__file__)), 'config_merge.py'))
cm = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(cm)

BASE = """# 설정
database:
  jdbc-url: 'jdbc:mysql://localhost/shk'
  username: 'root'
  password: ''
price: 100
limit: 5
zones:
  default:
    world: world
"""


class MergeTest(unittest.TestCase):
    def test_server_deleted_key_and_subtree(self):
        base = 'keep: 1\ndeleted: 2\nsection:\n  old: 3\n'
        new = base + '  added: 4\nfresh: 5\n'
        text, changes = cm.merge(base, 'keep: 1\n', new)
        self.assertEqual(text, 'keep: 1\nfresh: 5\n')
        self.assertEqual(self.kinds(changes), {'deleted': 'server-deleted', 'section': 'server-deleted', 'fresh': 'new-key'})

    def test_operator_empty_sections(self):
        base = 'parttime:\n  seats:\n    one: 1\ncards:\n  first: 2\nlicense-purchase: {}\n'
        new = base.replace('one: 1', 'one: 2\n    two: 3').replace('license-purchase: {}', 'license-purchase:\n  first: 4')
        server = 'parttime:\n  seats: {} # disabled\ncards: {}\nlicense-purchase: {}\n'
        text, changes = cm.merge(base, server, new)
        self.assertEqual(text, server)
        self.assertEqual(self.kinds(changes), dict.fromkeys(['parttime.seats', 'cards', 'license-purchase'], 'server-empty'))

    def kinds(self, changes):
        return {p: k for k, p in changes}

    def test_new_key_added_and_operator_value_kept(self):
        server = BASE.replace('price: 100', 'price: 150')
        new = BASE.replace('limit: 5', 'limit: 5\n# 새 기능\ncooldown-seconds: 30')
        text, ch = cm.merge(BASE, server, new)
        self.assertIn('price: 150', text)          # 운영자 값 유지
        self.assertIn('cooldown-seconds: 30', text)  # 새 키
        self.assertIn('# 새 기능', text)            # 새 기본 파일의 주석
        k = self.kinds(ch)
        self.assertEqual(k['price'], 'kept')
        self.assertEqual(k['cooldown-seconds'], 'new-key')

    def test_section_replaced_by_location_ref_is_kept(self):
        new = BASE.replace('    world: world', '    world: world\n    min: [0, 0, 0]')
        for server in (BASE.replace('  default:\n    world: world', '  default: {ref: zone_farm}  # [임시]'),
                       BASE.replace('    world: world', '    ref: zone_farm')):
            text, ch = cm.merge(BASE, server, new)
            k = self.kinds(ch)
            self.assertEqual(k['zones.default'], 'kept-ref')
            self.assertIn('ref: zone_farm', text)
            self.assertNotIn('world: world', text)
            self.assertNotIn('min:', text)
            self.assertNotIn('zones.default.min', k)
            self.assertNotIn('zones.default.ref', k)
        # ref가 끝 주석에만 있으면 ref가 아니다
        server = BASE.replace('  default:\n    world: world', '  default: {}  # {ref: zone_farm}')
        _, ch = cm.merge(BASE, server, new)
        self.assertEqual(self.kinds(ch)['zones.default'], 'server-empty')

    def test_unchanged_server_value_follows_new_default(self):
        new = BASE.replace('limit: 5', 'limit: 8')
        text, ch = cm.merge(BASE, BASE, new)
        self.assertIn('limit: 8', text)
        self.assertEqual(self.kinds(ch)['limit'], 'default-changed')

    def test_conflict_keeps_server_value_and_reports(self):
        server = BASE.replace('limit: 5', 'limit: 6')
        new = BASE.replace('limit: 5', 'limit: 8')
        text, ch = cm.merge(BASE, server, new)
        self.assertIn('limit: 6', text)
        self.assertEqual(self.kinds(ch)['limit'], 'conflict')

    def test_protected_db_values_never_replaced(self):
        server = BASE.replace("password: ''", "password: 'secret-value'")
        new = BASE.replace("password: ''", "password: 'changeme'")
        text, ch = cm.merge(BASE, server, new)
        self.assertIn("password: 'secret-value'", text)
        self.assertNotIn('changeme', text)
        self.assertEqual(self.kinds(ch)['database.password'], 'kept-protected')
        # base를 몰라도 같다
        text2, _ = cm.merge(None, server, new)
        self.assertIn("password: 'secret-value'", text2)

    def test_server_only_entry_kept_under_parent_or_dropped(self):
        server = BASE + "  playtest:\n    world: playtest\n"
        text, ch = cm.merge(BASE, server, BASE)
        self.assertIn('  playtest:\n    world: playtest', text)
        self.assertEqual(self.kinds(ch)['zones.playtest'], 'server-only')
        text2, ch2 = cm.merge(BASE, server, BASE, 'drop')
        self.assertNotIn('playtest', text2)
        self.assertEqual(self.kinds(ch2)['zones.playtest'], 'server-only-dropped')

    def test_drop_only_selected_server_only_key(self):
        server = BASE + "  playtest:\n    world: playtest\n  old:\n    world: x\n"
        text, ch = cm.merge(BASE, server, BASE, 'keep', ['zones.old'])
        self.assertIn('playtest:', text)
        self.assertNotIn('old:', text)
        k = self.kinds(ch)
        self.assertEqual(k['zones.playtest'], 'server-only')
        self.assertEqual(k['zones.old'], 'server-only-dropped')

    def test_removed_key_left_as_comment(self):
        new = BASE.replace('limit: 5\n', '')
        server = BASE.replace('limit: 5', 'limit: 7')
        text, ch = cm.merge(BASE, server, new)
        self.assertIn('# limit: 7', text)
        self.assertNotIn('\nlimit: 7', text)
        self.assertEqual(self.kinds(ch)['limit'], 'removed')

    def test_sequence_value_compared_as_a_whole(self):
        base = "plots:\n  - id: A1\n    min: [1, 2, 3]\nname: x\n"
        server = "plots:\n  - id: P1\n    min: [8, -62, 38]\n  - id: P2\n    min: [9, -62, 38]\nname: x\n"
        text, ch = cm.merge(base, server, base)
        self.assertIn('id: P2', text)
        self.assertNotIn('id: A1', text)
        self.assertEqual(self.kinds(ch)['plots'], 'kept')

    def test_crlf_preserved_and_block_scalar(self):
        base = "msg: |\n  line1\n  line2\nother: 1\n"
        server = base.replace('line2', 'line2-edited').replace('\n', '\r\n')
        text, ch = cm.merge(base, server, base.replace('other: 1', 'other: 2'))
        self.assertIn('\r\n', text)
        self.assertNotIn('\r\r', text)
        self.assertIn('line2-edited', text)
        self.assertIn('other: 2', text)

    def test_overlay_drops_defaults_keeps_operator_values(self):
        base = "# 머리말\nliving:\n  gift:\n    usage: '옛 문구'\n    ok: '받음'\n  parttime:\n    started: '시작'\nold-key: 'x'\n"
        new = "# 새 머리말\nliving:\n  gift:\n    usage: '새 문구'\n    ok: '받음'\n  parttime:\n    started: '시작했다'\nbrand-new: 'y'\n"
        server = base.replace("ok: '받음'", "ok: '운영자 문구'")
        text, ch = cm.overlay(base, server, new)
        self.assertIn("ok: '운영자 문구'", text)      # 운영자 값 유지
        self.assertNotIn('옛 문구', text)             # 기본값과 같던 키는 지움 → 새 JAR 값 적용
        self.assertNotIn('parttime', text)            # 자식이 모두 빠진 상위 키도 지움
        self.assertNotIn('brand-new', text)           # 새 키는 넣지 않음
        self.assertTrue(text.startswith('# 머리말'))  # 서버 머리말 유지
        k = self.kinds(ch)
        self.assertEqual(k['living.gift.usage'], 'overlay-dropped-default')
        self.assertEqual(k['living.gift.ok'], 'kept')
        self.assertEqual(k['old-key'], 'overlay-dropped-default')  # new에 없어도 기본값이면 그냥 지움

    def test_overlay_full_copy_becomes_header_only_and_empty_stays_empty(self):
        base = "# 머리말\na:\n  b: '1'\nc: '2'\n"
        text, _ = cm.overlay(base, base, base)
        self.assertEqual(text, '# 머리말\n')
        text2, ch2 = cm.overlay(base, '# 머리말\n', base.replace("'1'", "'9'") + "d: '3'\n")
        self.assertEqual(text2, '# 머리말\n')
        self.assertEqual(ch2, [])

    def test_overlay_unknown_base_keeps_everything(self):
        server = "a: '1'\n"
        text, ch = cm.overlay(None, server, "a: '2'\n")
        self.assertEqual(text, server)
        self.assertEqual(self.kinds(ch)['a'], 'kept')

    def test_identical_inputs_are_a_no_op(self):
        text, ch = cm.merge(BASE, BASE, BASE)
        self.assertEqual(text, BASE)
        self.assertEqual(ch, [])


if __name__ == '__main__':
    unittest.main()

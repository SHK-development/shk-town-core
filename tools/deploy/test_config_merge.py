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

    def test_identical_inputs_are_a_no_op(self):
        text, ch = cm.merge(BASE, BASE, BASE)
        self.assertEqual(text, BASE)
        self.assertEqual(ch, [])


if __name__ == '__main__':
    unittest.main()

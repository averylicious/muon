"""A key() in a Compose loop must be the loop's own child.

With an if between them each item sits in a group of its own, so when the items shift by one Compose finds no
match, makes every item again, and whatever the item was animating or remembering is lost.
"""
import pathlib
import re
import unittest

SOURCES = pathlib.Path(__file__).resolve().parent.parent / 'app' / 'src' / 'main' / 'java'
CONDITIONAL_KEY = re.compile(r'\bfor \(.*\)\s*\{?\s*if \(.*\)\s*\{?\s*key\(')


class ComposeKeys(unittest.TestCase):
    def test_finds_the_pattern(self):
        self.assertRegex('for (i in a..b) if (i in lines.indices) key(i) {', CONDITIONAL_KEY)
        self.assertRegex('for (item in items) {\n    if (item.shown) key(item.id) {', CONDITIONAL_KEY)
        self.assertNotRegex('for (i in a..b) key(i) {', CONDITIONAL_KEY)

    def test_no_loop_hides_its_key_behind_a_condition(self):
        found = [f'{path.name}: {match.group(0)}' for path in SOURCES.rglob('*.kt')
                 for match in CONDITIONAL_KEY.finditer(path.read_text())]
        self.assertEqual(found, [], 'Narrow the loop itself instead, so that key() is directly inside it.')


if __name__ == '__main__':
    unittest.main()

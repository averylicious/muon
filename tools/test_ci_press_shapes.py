"""A button's background must change shape while it is held.

Material's buttons do it only when given both shapes. With one shape, or none, they compile, look right at rest and stay
stiff under the finger.
"""
import pathlib
import re
import unittest

from check_comments import c_like_scan

SOURCES = pathlib.Path(__file__).resolve().parent.parent / 'app' / 'src' / 'main' / 'java'
BUTTON = re.compile(r'(?<![\w.])(?:(?:Filled|FilledTonal|Outlined|Elevated|Text)?Button|(?:Filled|FilledTonal|Outlined)Icon(?:Toggle)?Button'
                    r'|\w*FloatingActionButton|(?:Elevated)?(?:Suggestion|Filter|Assist)Chip|InputChip)\(')
FIX = ('Pass shapes = ButtonDefaults.shapes(), or IconButtonDefaults.shapes() or toggleableShapes(), and keep contentPadding as '
       'it was. What takes only a shape gets heldShape(press) or playButtonShape(playing, press), and that press as its '
       'interactionSource.')


def arguments(code, opening):
    depth = 0
    for at in range(opening, len(code)):
        depth += (code[at] in '([{') - (code[at] in ')]}')
        if depth == 1 and code[at] not in '([{)]}':
            yield code[at]
        if depth == 0:
            return


def stiff(code):
    for call in BUTTON.finditer(code):
        given = ''.join(arguments(code, call.end() - 1))
        if not re.search(r'\bshapes =', given) and not re.search(r'\binteractionSource =', given):
            yield code.count('\n', 0, call.start()) + 1, call.group(0)[:-1]


class PressShapes(unittest.TestCase):
    def test_finds_a_stiff_button(self):
        for code in ('Button(onClick = apply, enabled = changed) { Text("Apply") }',
                     'FilledIconButton(onClick = play, shape = CircleShape) { }',
                     'Button(onClick = { Other(shapes = many) }) { }'):
            self.assertTrue(list(stiff(code)), code)
        for code in ('Button(onClick = apply, shapes = ButtonDefaults.shapes()) { Text("Apply") }',
                     'SuggestionChip(onClick = go, shape = heldShape(press), interactionSource = press)',
                     'IconButton(onClick = back) { }', 'FoldButton("Play") { }'):
            self.assertFalse(list(stiff(code)), code)

    def test_every_button_gives_under_the_finger(self):
        found = [f'{path.name}:{line}: {name}' for path in sorted(SOURCES.rglob('*.kt'))
                 for line, name in stiff(c_like_scan(path.read_text(encoding='utf-8'))[2])]
        self.assertEqual(found, [], FIX)


if __name__ == '__main__':
    unittest.main()

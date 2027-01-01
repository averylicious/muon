"""The screen test goes through every screen Muon has.

ScreensTest.kt opens the app upright, sideways, with large text and right to left. It can only find what is wrong on a screen it
goes to, so a new screen joins its walk in the same change.
"""
import pathlib
import re
import unittest

APP = pathlib.Path(__file__).resolve().parent.parent / 'app' / 'src'
WALK = APP / 'testDebug' / 'java' / 'dev' / 'avery' / 'muon' / 'ScreensTest.kt'
SCREEN = re.compile(r'@Composable\s+(?:(?:private|internal) )?fun (?:<[^>]*> )?(?:\w+\.)?'
                    r'([A-Z]\w*(?:Screen|Page|Editor|Sheet|Dialog|Preview|Library|Overlay))\(')
# Not screens of their own, or not for the walk.
SEEN_ELSEWHERE = {
    'ConnectPage': 'the frame of every ConnectScreen step',
    'EmptyScreen': 'what other screens show inside when they have nothing',
    'NowPlayingLabSheet': 'the lab, which is not in Stable',
    'PreviewPage': 'the frame of BarsEditor and PlayerPreview',
    'SongSheet': 'the frame of SongActionsSheet',
}


def screens(code):
    return set(SCREEN.findall(code))


def visited(walk):
    return {name.split(',')[0] for name in re.findall(r'look\("([^"]+)"', walk)}


class Screens(unittest.TestCase):
    def test_finds_a_screen(self):
        self.assertEqual(screens('@Composable\ninternal fun AlbumPage(a: Int) {\n@Composable\nprivate fun SavedToggle() {'), {'AlbumPage'})

    def test_every_screen_is_visited(self):
        there = set().union(*(screens(f.read_text()) for f in (APP / 'main' / 'java').rglob('*.kt')))
        seen = visited(WALK.read_text())
        self.assertEqual(sorted(there - seen - set(SEEN_ELSEWHERE)), [], 'Go to it in ScreensTest.kt and look("<its name>") there, '
                         'or say in SEEN_ELSEWHERE where it is seen.')
        self.assertEqual(sorted(set(SEEN_ELSEWHERE) - there), [], 'These are gone: take them out of SEEN_ELSEWHERE.')


if __name__ == '__main__':
    unittest.main()

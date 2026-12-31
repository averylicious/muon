"""New movement uses the shared springs in Motion.kt (docs/motion.md).

A spring or a duration typed in place looks fine alone and drifts from the rest of the app one screen at a time.
"""
import pathlib
import re
import unittest

from check_comments import c_like_scan

SOURCES = pathlib.Path(__file__).resolve().parent.parent / 'app' / 'src' / 'main' / 'java'
OWN = re.compile(r'(?<![\w.])(?:spring|tween)(?:<[^>\n]*>)?\(')
SHARED = 'the shared springs'
PICKED = 'the user picked this movement from a mockup'
TIMED = 'keeps time with lyrics, the beat or a staged arrival'
ALLOWED = {
    'Motion.kt': SHARED, 'PageBackPeek.kt': SHARED, 'LibraryPages.kt': SHARED, 'SharedMotion.kt': SHARED, 'ExpressiveShapes.kt': SHARED,
    'LibraryWords.kt': PICKED, 'SongLooks.kt': PICKED, 'PlayerAside.kt': PICKED,
    'LibrarySwap.kt': TIMED, 'Arrival.kt': TIMED, 'LyricStack.kt': TIMED, 'LyricsScreen.kt': TIMED, 'NowPlayingBars.kt': TIMED,
    'NowPlayingScreen.kt': TIMED, 'PlayerPanel.kt': TIMED,
}


def own_motion():
    return {path.name for path in SOURCES.rglob('*.kt') if OWN.search(c_like_scan(path.read_text(encoding='utf-8'))[2])}


class Motion(unittest.TestCase):
    def test_finds_a_spring_typed_in_place(self):
        for code in ('animateFloatAsState(x, spring(dampingRatio = 0.7f))', 'fadeIn(tween(300))', 'val Roll = spring<Float>(0.5f)'):
            self.assertRegex(code, OWN)
        for code in ('fadeIn(motionMedium())', 'offspring(2)', 'motion.spring(2)'):
            self.assertNotRegex(code, OWN)

    def test_new_movement_uses_the_shared_springs(self):
        self.assertEqual(sorted(own_motion() - ALLOWED.keys()), [],
                         'Use motionSpatial(), motionMedium() or another from Motion.kt: docs/motion.md says which. If the user '
                         'picked this movement, or it keeps time with something, add the file here with that reason.')

    def test_the_list_names_only_files_that_need_it(self):
        self.assertEqual(sorted(ALLOWED.keys() - own_motion()), [])


if __name__ == '__main__':
    unittest.main()

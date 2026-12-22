"""Docs agents follow must point at files and sections that exist; third-party notices keep their own links."""
import re
import subprocess
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parent.parent
FROZEN = ('docs/licenses/',)
LINK = re.compile(r'\]\(([^)\s]+)\)')
HEADING = re.compile(r'#{1,6}\s+(.*)')
SCREENSHOTS = {'.jpg', '.jpeg', '.png', '.webp'}
UI_DOC = ROOT / 'docs' / 'features.md'
FEATURE_MAP = ROOT / '.claude' / 'skills' / 'verify' / 'features'
MAP_ENTRY = re.compile(r'- `[a-z-]+`: ')
MAP_LABEL = re.compile(r"`(?:desc=)?([A-Z][A-Za-z' ]+)`")
BOLD = re.compile(r'\*\*([^*]+)\*\*')
STRING_LITERAL = re.compile(r'"((?:[^"\\\n]|\\.)*)"')
XML_TEXT = re.compile(r'>([^<]+)<')
# Bold spans in features.md that are not a label the app draws: lead-ins, gestures, and example text.
NOT_LABELS = {
    'sorting', 'album, artist and playlist pages', 'song menu', 'swipe a song', 'shuffle and repeat',
    'in the background', 'covers and lyrics offline', 'saving progress', 'saving 3 of 12 \u00b7 view',
    'all \u00b7 downloads \u00b7 cached', 'saving \u00b7 42%', 'when tauon can\'t be reached',
    'lossless streams', 'muon \u03b2',
}


def app_text():
    """Every string literal and resource string the app ships, lowercased."""
    main = ROOT / 'app' / 'src' / 'main'
    found = []
    for path in main.rglob('*.kt'):
        found += STRING_LITERAL.findall(path.read_text())
    for path in (main / 'res').rglob('*.xml'):
        found += XML_TEXT.findall(path.read_text())
    return '\n'.join(found).lower()


def unknown_labels(doc, shipped):
    found = []
    for number, line in enumerate(doc.read_text().splitlines(), 1):
        for span in BOLD.findall(line):
            label = span.rstrip(':').lower()
            if label not in NOT_LABELS and label not in shipped:
                found.append(f'{doc.relative_to(ROOT)}:{number}: **{span}** is not text in the app')
    return found


def unknown_map_labels(doc, shipped, every_line=False):
    """Labels in the map's Sub-features lists; its recipes also name songs and artists, which the app does not ship."""
    return [f'{doc.relative_to(ROOT)}:{number}: `{label}` is not text in the app'
            for number, line in enumerate(doc.read_text().splitlines(), 1) if every_line or MAP_ENTRY.match(line)
            for label in MAP_LABEL.findall(line) if label.lower() not in shipped]


def live_docs():
    tracked = subprocess.check_output(['git', 'ls-files', '*.md'], cwd=ROOT, text=True).split()
    return [ROOT / path for path in tracked if not path.startswith(FROZEN)]


def slug(heading):
    """GitHub's anchor for a heading."""
    text = re.sub(r'[`*_]', '', heading.strip().lower())
    return re.sub(r'[^\w\- ]', '', text).replace(' ', '-')


def anchors(path):
    return {slug(match.group(1)) for line in path.read_text().splitlines() if (match := HEADING.match(line))}


def broken_links(doc):
    found = []
    for number, line in enumerate(doc.read_text().splitlines(), 1):
        for target in LINK.findall(line):
            if re.match(r'[a-z]+:', target):
                continue
            path, _, fragment = target.partition('#')
            resolved = (doc.parent / path) if path else doc
            if not resolved.exists():
                found.append(f'{doc.relative_to(ROOT)}:{number}: {target} does not exist')
            elif fragment and resolved.suffix == '.md' and fragment not in anchors(resolved):
                found.append(f'{doc.relative_to(ROOT)}:{number}: {target} names no heading in {path or "this file"}')
    return found


class DocsTest(unittest.TestCase):
    def test_links_resolve(self):
        broken = [problem for doc in live_docs() for problem in broken_links(doc)]
        self.assertEqual(broken, [], 'Point each link at the file or heading that replaced it, or delete the '
                                     'sentence if nothing did:\n' + '\n'.join(broken))

    def test_bold_labels_exist_in_app(self):
        missing = unknown_labels(UI_DOC, app_text())
        self.assertEqual(missing, [], 'features.md bolds only labels the app shows. Rename each to the app\'s '
                                      'current text, or delete the sentence if the control is gone. A bold span '
                                      'that is not a label goes in NOT_LABELS in this file:\n' + '\n'.join(missing))

    def test_feature_map_labels_exist_in_app(self):
        shipped = app_text()
        missing = [problem for doc in sorted(FEATURE_MAP.glob('*.md')) for problem in unknown_map_labels(doc, shipped)]
        missing += [problem for doc in sorted((ROOT / 'docs' / 'design').glob('gen-*/screen-map.md'))
                    for problem in unknown_map_labels(doc, shipped, every_line=True)]
        self.assertEqual(missing, [], 'The verify map lists only controls this branch ships. A phone may run a lab '
                                      'build with more: leave those out, or rename the label to the app\'s current '
                                      'text:\n' + '\n'.join(missing))

    def test_current_designs_are_screenshots_only(self):
        current = ROOT / 'docs' / 'design' / 'current'
        other = [path.name for path in current.iterdir() if path.suffix.lower() not in SCREENSHOTS
                 and path.name != 'README.md']
        self.assertEqual(other, [], 'docs/design/current/ holds real device screenshots only; put proposals '
                                    'and mockups in docs/design/gen-N-<descriptor>/.')


if __name__ == '__main__':
    unittest.main()

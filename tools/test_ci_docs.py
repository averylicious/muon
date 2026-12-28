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
PACKAGED_LICENSES = ROOT / 'app' / 'src' / 'main' / 'assets' / 'licenses'
BOLD = re.compile(r'\*\*([^*]+)\*\*')
STRING_LITERAL = re.compile(r'"((?:[^"\\\n]|\\.)*)"')
# How the app names a control: its lab rows, settings rows and menu items.
CONTROL = re.compile(r'(?:LabSwitch|LabSlider|LabChoice|dial)\(\s*"([^"$]+)"|headline = "([^"$]+)"'
                     r'|DropdownMenuItem\(text = \{ Text\("([^"$]+)"\)')
# A choice's options, from the function that labels them.
CHOICE = re.compile(r'fun (\w+)Label\([^)]*\)[^=\n]*= when \(\w+\) \{(.*?)\n\}', re.DOTALL)
OPTION = re.compile(r'-> "([^"$]+)"')
XML_TEXT = re.compile(r'>([^<]+)<')
# Bold spans in features.md that are not a label the app draws: lead-ins, gestures, and example text.
NOT_LABELS = {
    'sorting', 'album, artist and playlist pages', 'song menu', 'swipe a song', 'shuffle and repeat',
    'in the background', 'covers and lyrics offline', 'download progress', 'downloading 3 of 12 \u00b7 view',
    'all \u00b7 downloads \u00b7 cached', 'downloading \u00b7 42%', 'when tauon can\'t be reached',
    'lossless streams', 'muon \u03b2',
}



def unlisted_libraries(build, notices):
    """Maven groups the app is built with that the notices leave out. Libraries they bring along need a look by hand."""
    groups = set(re.findall(r'^\s*implementation\((?:platform\()?"([^":]+):', build, re.M))
    return sorted(group for group in groups
                  if group not in notices and not (group.startswith('androidx.') and 'androidx.*' in notices))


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


def kotlin():
    return '\n'.join(path.read_text() for path in sorted((ROOT / 'app' / 'src' / 'main' / 'java').rglob('*.kt')))


def unmapped_controls(source, guide):
    names = {name for found in CONTROL.findall(source) for name in found if name}
    return sorted(name for name in names if name.lower() not in guide.lower())


def names_option(line, option):
    """In backticks or bold, or in a list such as (Auto, Light, Dark)."""
    return re.search(r'(?:[`(]|\*\*|, )' + re.escape(option) + r'(?:[`,)]|\*\*)', line) is not None


def partial_choices(source, lines):
    """(line number, choice, options it leaves out) where a line lists some of a choice's options but not all."""
    choices = [(name, OPTION.findall(body)) for name, body in CHOICE.findall(source)]
    found = []
    for number, line in lines:
        for name, options in choices:
            left_out = [option for option in options if not names_option(line, option)]
            if left_out and len(options) - len(left_out) >= 2:
                found.append((number, name, left_out))
    return found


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

    def test_feature_map_names_every_control(self):
        guide = '\n'.join(doc.read_text() for doc in FEATURE_MAP.glob('*.md'))
        missing = unmapped_controls(kotlin(), guide)
        self.assertEqual(missing, [], 'The verify map leaves out controls the app has. Add each to its screen in '
                                      '.claude/skills/verify/features/: ' + ', '.join(missing))

    def test_choices_are_listed_whole(self):
        source = kotlin()
        partial = []
        for doc in (UI_DOC, *sorted(FEATURE_MAP.glob('*.md'))):
            lines = [(number, line) for number, line in enumerate(doc.read_text().splitlines(), 1)
                     if doc == UI_DOC or MAP_ENTRY.match(line)]
            partial += [f'{doc.relative_to(ROOT)}:{number}: {name} also has {", ".join(left_out)}'
                        for number, name, left_out in partial_choices(source, lines)]
        self.assertEqual(partial, [], 'A list of options names them all. Add the ones the app has gained:\n' + '\n'.join(partial))

    def test_current_designs_are_screenshots_only(self):
        current = ROOT / 'docs' / 'design' / 'current'
        other = [path.name for path in current.iterdir() if path.suffix.lower() not in SCREENSHOTS
                 and path.name != 'README.md']
        self.assertEqual(other, [], 'docs/design/current/ holds real device screenshots only; put proposals '
                                    'and mockups in docs/design/gen-N-<descriptor>/.')

    def test_app_packages_the_same_licenses(self):
        read = lambda folder: {path.name: path.read_bytes() for path in folder.glob('*.txt')}
        packaged = read(PACKAGED_LICENSES)
        self.assertEqual(read(ROOT / 'docs' / 'licenses'), packaged,
                         'Copy docs/licenses/*.txt to app/src/main/assets/licenses/, so the app shows the same licenses.')
        self.assertEqual(packaged['Muon-MIT.txt'], (ROOT / 'LICENSE').read_bytes(), 'Muon-MIT.txt is a copy of LICENSE.')

    def test_every_library_is_in_the_notices(self):
        self.assertEqual(unlisted_libraries((ROOT / 'app' / 'build.gradle.kts').read_text(),
                                            (PACKAGED_LICENSES / 'THIRD-PARTY-NOTICES.txt').read_text()), [],
                         'Add each library, its owner and its license to both copies of THIRD-PARTY-NOTICES.txt.')

    def test_a_new_library_is_noticed(self):
        build = 'implementation("androidx.media3:media3-session:1")\n    implementation("io.example:thing:2")\n    testImplementation("junit:junit:4")'
        self.assertEqual(unlisted_libraries(build, 'Media3 (androidx.*)'), ['io.example'])


if __name__ == '__main__':
    unittest.main()

"""Docs agents follow must point at files and sections that exist; the archive keeps its old links."""
import re
import subprocess
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parent.parent
FROZEN = ('docs/archive/', 'docs/licenses/')
LINK = re.compile(r'\]\(([^)\s]+)\)')
HEADING = re.compile(r'#{1,6}\s+(.*)')
SCREENSHOTS = {'.jpg', '.jpeg', '.png', '.webp'}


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

    def test_current_designs_are_screenshots_only(self):
        current = ROOT / 'docs' / 'design' / 'current'
        other = [path.name for path in current.iterdir() if path.suffix.lower() not in SCREENSHOTS
                 and path.name != 'README.md']
        self.assertEqual(other, [], 'docs/design/current/ holds real device screenshots only; put proposals '
                                    'and mockups in docs/design/gen-N-<descriptor>/.')


if __name__ == '__main__':
    unittest.main()

#!/usr/bin/env python3
"""Fails when the app has more than it needs (AGENTS.md): code nothing in the app uses, a second place that
opens saved-song storage, arithmetic guarding against numbers no library reaches, or a sentence explaining
each option of a choice.

  python3 tools/check_overbuilding.py           # this checkout; the same command runs in CI
  python3 tools/check_overbuilding.py <folder>  # another copy of the repository
"""
from collections import Counter
from pathlib import Path
import re
import sys

from check_comments import c_like_scan

STORAGE_OWNER = 'OfflineShelves.kt'
OPENS_STORAGE = re.compile(r'\b(?:SimpleCache|StandaloneDatabaseProvider|SQLiteOpenHelper)\(|\bSQLiteDatabase\s*\.\s*(?:open|create)')
OVERFLOW = re.compile(r'\b(?:add|subtract|multiply)Exact\(|\b(?:Long|Int)\.MAX_VALUE\s*[-/]')
LABELED = re.compile(r'\bfun \w*Label\(\w+: (?P<type>\w+)\)|\benum class (?P<own>\w+)\([^)]*\blabel: String')
WHEN = re.compile(r'\bwhen\b[^{}]*\{(?P<branches>[^{}]*)\}')
SENTENCE = re.compile(r'\b(?P<type>\w+)\.\w+\s*->\s*"(?P<text>[^"\n]*)"')
MODIFIERS = r'(?P<modifiers>(?:(?:@[\w.:]+(?:\([^)\n]*\))?|[a-z]+)[ \t]+)*?)'
DECLARATION = re.compile(r'^[ \t]*' + MODIFIERS + r'(?:fun|val|var|class|object|interface|typealias)[ \t]+(?:<[^>\n]*>[ \t]*)?'
                         r'(?:[\w.]+(?:<[^\n(]*?>)?\??\.)?(?P<name>\w+)', re.MULTILINE)
WORD = re.compile(r'\w+')
# Called by Android, Media3 or Kotlin rather than by name.
CALLED_FROM_OUTSIDE = re.compile(r'\b(?:override|operator)\b|@Preview\b')


def problems(root):
    main = root / 'app' / 'src' / 'main'
    code = {path: c_like_scan(path.read_text(encoding='utf-8'))[2] for path in sorted(main.rglob('*.kt'))}
    uses = Counter(WORD.findall((main / 'AndroidManifest.xml').read_text(encoding='utf-8')))
    for text in code.values():
        uses.update(WORD.findall(text))
    labeled = {match['type'] or match['own'] for text in code.values() for match in LABELED.finditer(text)}
    found = []

    def report(path, text, at, message):
        found.append((path.relative_to(root).as_posix(), text.count('\n', 0, at) + 1, message))

    for path, text in code.items():
        for match in DECLARATION.finditer(text):
            if uses[match['name']] == 1 and not CALLED_FROM_OUTSIDE.search(match['modifiers']):
                report(path, text, match.start('name'), f'nothing in the app uses {match["name"]}: delete it, or move it '
                                                        'into the tests if only they need it')
        if path.name != STORAGE_OWNER:
            for match in OPENS_STORAGE.finditer(text):
                report(path, text, match.start(), f'only {STORAGE_OWNER} opens saved-song storage: use OfflineStore. If '
                                                  'Muon needs another store, ask the user first')
        for match in OVERFLOW.finditer(text):
            report(path, text, match.start(), 'no library is long or large enough to overflow a Long: use plain + and *')
        for match in WHEN.finditer(text):
            told = {}
            for branch in SENTENCE.finditer(match['branches']):
                if branch['type'] in labeled and len(branch['text'].split()) > 2:
                    told.setdefault(branch['type'], set()).add(branch['text'])
            for option, sentences in told.items():
                if len(sentences) > 1:
                    report(path, text, match.start(), f'{option} has labels, so its options need no sentence each: delete them. For a '
                                                      'cost, what is sent, or why one is unavailable, use Caption')
    return found


def main():
    root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).resolve().parent.parent
    found = problems(root)
    for path, line, message in found:
        print(f'{path}:{line}: {message}')
    print(f'Overbuilding check: {len(found)} problems.')
    return 1 if found else 0


if __name__ == '__main__':
    sys.exit(main())

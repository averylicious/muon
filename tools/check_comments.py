#!/usr/bin/env python3
"""Checks code comments on lines a change adds, so older code never blocks a push (AGENTS.md).

Errors: issue or PR numbers, and KDoc `[Symbol]` links naming nothing in the code.
Warnings: dates (a pinned checksum's review date can be fair), KDoc on private declarations, and
comment-only edits that make comments longer.

  python3 tools/check_comments.py --base origin/main   # locally, before pushing
  python3 tools/check_comments.py --github             # in CI; picks bases from the push event
"""
import argparse
import io
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tokenize

C_LIKE = {'.kt', '.kts', '.java'}
SUFFIXES = C_LIKE | {'.py'}
LONG_LIVED = ('main', 'gen-4-progressive-blur')
SHA = re.compile(r'[0-9a-f]{40}')
# Issue numbers run to five digits; six or eight digits is a colour.
ISSUE = re.compile(r'(?<![\w#&])#\d{2,5}(?![\w])|\b(?:issue|PR|pull request)\s+#?\d+\b'
                   r'|github\.com/[\w.-]+/[\w.-]+/(?:issues|pull)/\d+', re.IGNORECASE)
# A date inside a path ("docs/archive/audits/2026-10-01-…") is a pointer, not history.
DATE = re.compile(r'(?<![/\w-])20\d\d-[01]\d-[0-3]\d(?![\w-])')
LINK = re.compile(r'\[([A-Za-z_][\w.]*)\](?![(\[])')
IDENTIFIER = re.compile(r'[A-Za-z_]\w*')
PRIVATE = re.compile(r'^\s*(?:@\S+\s+)*private\b')
COMMENT_LINE = re.compile(r'^\s*(?://|/\*|\*|#)')
ANNOTATION_ONLY = re.compile(r'^\s*@\S+\s*$')


def git(*args):
    return subprocess.check_output(['git', *args], text=True, stderr=subprocess.PIPE)


def c_like_comments(text):
    """Map line number to the comment text on it, and return the text with comments blanked."""
    comments, code = {}, []
    i, line, n = 0, 1, len(text)
    depth = 0  # Kotlin block comments nest.
    while i < n:
        ch = text[i]
        if depth:
            if text.startswith('/*', i):
                depth += 1; comments[line] = comments.get(line, '') + '/*'; i += 2; continue
            if text.startswith('*/', i):
                depth -= 1; comments[line] = comments.get(line, '') + '*/'; i += 2; continue
            if ch == '\n':
                line += 1; code.append('\n')
            else:
                comments[line] = comments.get(line, '') + ch
            i += 1
        elif text.startswith('//', i):
            end = text.find('\n', i)
            end = n if end < 0 else end
            comments[line] = comments.get(line, '') + text[i:end]
            i = end
        elif text.startswith('/*', i):
            depth = 1; comments[line] = comments.get(line, '') + '/*'; i += 2
        elif text.startswith('"""', i):
            end = text.find('"""', i + 3)
            end = n if end < 0 else end + 3
            line += text.count('\n', i, end); code.append(text[i:end]); i = end
        elif ch in '"\'':
            j = i + 1
            while j < n and text[j] not in (ch, '\n'):
                j += 2 if text[j] == '\\' else 1
            code.append(text[i:j + 1]); i = j + 1
        else:
            if ch == '\n':
                line += 1
            code.append(ch); i += 1
    return comments, ''.join(code)


def python_comments(text):
    """Comments and docstrings by line; a docstring is a string standing alone as a statement."""
    comments = {}
    try:
        tokens = list(tokenize.generate_tokens(io.StringIO(text).readline))
    except (tokenize.TokenError, SyntaxError):
        return comments
    previous = tokenize.NEWLINE
    for index, token in enumerate(tokens):
        if token.type == tokenize.COMMENT:
            comments[token.start[0]] = comments.get(token.start[0], '') + token.string
        elif (token.type == tokenize.STRING and previous in (tokenize.NEWLINE, tokenize.INDENT,
                                                             tokenize.DEDENT, tokenize.NL)
              and index + 1 < len(tokens) and tokens[index + 1].type in (tokenize.NEWLINE, tokenize.ENDMARKER)):
            for offset, part in enumerate(token.string.split('\n')):
                row = token.start[0] + offset
                comments[row] = comments.get(row, '') + part
        if token.type not in (tokenize.COMMENT, tokenize.NL):
            previous = token.type
    return comments


def added_lines(base, head, paths=None):
    """{path: set of line numbers in head} for lines the diff from base adds."""
    out = git('diff', '-U0', '--no-renames', '--no-color', base, head, '--', *(paths or []))
    added, path = {}, None
    for line in out.splitlines():
        if line.startswith('+++ '):
            path = line[6:] if line.startswith('+++ b/') else None
        elif line.startswith('@@') and path:
            match = re.search(r'\+(\d+)(?:,(\d+))?', line)
            start, count = int(match.group(1)), int(match.group(2) or 1)
            added.setdefault(path, set()).update(range(start, start + count))
    return {p: lines for p, lines in added.items() if Path(p).suffix in SUFFIXES}


def grown_comment_edits(base, head, path):
    """Line numbers of hunks that change only comments and leave them longer."""
    out = git('diff', '-U0', '--no-renames', '--no-color', base, head, '--', path)
    grown, hunk = [], None

    def close():
        if hunk and hunk['minus'] and hunk['plus']:
            lines = hunk['minus'] + hunk['plus']
            if all(COMMENT_LINE.match(l) or not l.strip() for l in lines) and \
                    sum(map(len, hunk['plus'])) > sum(map(len, hunk['minus'])):
                grown.append(hunk['at'])

    for line in out.splitlines():
        if line.startswith('@@'):
            close()
            hunk = {'at': int(re.search(r'\+(\d+)', line).group(1)), 'minus': [], 'plus': []}
        elif hunk and line.startswith('-') and not line.startswith('---'):
            hunk['minus'].append(line[1:])
        elif hunk and line.startswith('+') and not line.startswith('+++'):
            hunk['plus'].append(line[1:])
    close()
    return grown


def known_identifiers(head):
    names = set()
    for path in git('ls-tree', '-r', '--full-tree', '--name-only', head).splitlines():
        if Path(path).suffix in C_LIKE:
            names.update(IDENTIFIER.findall(c_like_comments(git('show', f'{head}:{path}'))[1]))
    return names


def check(bases, head='HEAD'):
    """Return (errors, warnings) as (path, line, message), for lines added relative to every base."""
    per_base = [added_lines(base, head) for base in bases]
    added = {path: set.intersection(*(lines.get(path, set()) for lines in per_base))
             for path in set().union(*per_base)}
    errors, warnings, names = [], [], None
    # The nearest base, so a branch's warnings cover its own edits and not its parent track's.
    nearest = bases[min(range(len(bases)), key=lambda i: sum(map(len, per_base[i].values())))]
    for path, lines in sorted(added.items()):
        if not lines:
            continue
        text = git('show', f'{head}:{path}')
        source = text.splitlines()
        comments = python_comments(text) if path.endswith('.py') else c_like_comments(text)[0]
        for number in sorted(lines):
            comment = comments.get(number)
            if not comment:
                continue
            if ISSUE.search(comment):
                errors.append((path, number, 'issue or PR number in a comment: put history in the '
                                             'commit or PR, or point to a docs/issues/ file'))
            if DATE.search(comment):
                warnings.append((path, number, 'date in a comment: comments describe the code as it stands'))
            if path.endswith(('.kt', '.kts')) and '[' in comment:
                names = names if names is not None else known_identifiers(head)
                for target in LINK.findall(comment):
                    if target.split('.')[0] not in names:
                        errors.append((path, number, f'KDoc link [{target}] names nothing in the code'))
            if comment.lstrip().startswith('/**') and path.endswith(('.kt', '.java')):
                after = next((l for l in source[number:] if l.strip() and not COMMENT_LINE.match(l)
                              and not ANNOTATION_ONLY.match(l)), '')
                if PRIVATE.match(after):
                    warnings.append((path, number, 'KDoc on a private declaration: callers outside the '
                                                   'file never read it; keep only a why as a // comment'))
        for number in grown_comment_edits(nearest, head, path):
            warnings.append((path, number, 'comment-only edit made comments longer: trim by deleting, '
                                           'do not reword'))
    return errors, warnings


def ancestor(commit, head):
    return subprocess.run(['git', 'merge-base', '--is-ancestor', commit, head],
                          stderr=subprocess.DEVNULL).returncode == 0


def github_bases(event_name, ref, head, event):
    """Bases for a push: the push itself on long-lived branches, otherwise where the branch left them."""
    if event_name != 'push' or not ref.startswith('refs/heads/') or event.get('deleted'):
        return []
    branch = ref[len('refs/heads/'):]
    if branch in LONG_LIVED:
        before = event.get('before', '')
        if SHA.fullmatch(before) and before != '0' * 40 and ancestor(before, head):
            return [before]
        return [f'{head}^'] if ancestor(f'{head}^', head) else []
    bases = []
    for name in LONG_LIVED:
        try:
            bases.append(git('merge-base', head, f'refs/remotes/origin/{name}').strip())
        except subprocess.CalledProcessError:
            continue
    return bases


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--base', action='append', help='compare with this commit (repeatable)')
    parser.add_argument('--github', action='store_true', help='pick bases from the GitHub push event')
    args = parser.parse_args()
    if args.github:
        event = json.loads(Path(os.environ['GITHUB_EVENT_PATH']).read_text())
        bases = github_bases(os.environ['GITHUB_EVENT_NAME'], os.environ['GITHUB_REF'],
                             os.environ['GITHUB_SHA'], event)
        if not bases:
            print('No comparison base for this event; nothing to check.')
            return
    elif args.base:
        bases = args.base
    else:
        parser.error('pass --base or --github')
    errors, warnings = check(bases)
    for kind, found in (('warning', warnings), ('error', errors)):
        for path, line, message in found:
            print(f'::{kind} file={path},line={line}::{message}' if args.github else f'{path}:{line}: {kind}: {message}')
    print(f'Comment check: {len(errors)} errors, {len(warnings)} warnings on added lines.')
    if errors:
        sys.exit(1)


if __name__ == '__main__':
    main()

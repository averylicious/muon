#!/usr/bin/env python3
"""Checks code comments on lines a change adds, so older code never blocks a push (AGENTS.md).

Errors: issue or PR numbers, and KDoc `[Symbol]` links naming nothing in the code.
Warnings: dates (a pinned checksum's review date can be fair), KDoc on private declarations, and
comment-only edits that make comments longer.

  python3 tools/check_comments.py --base origin/main    # locally, against committed branch diff
  python3 tools/check_comments.py --working-tree        # locally, against uncommitted edits
  python3 tools/check_comments.py --auto-base           # git pre-push hook against origin tracks
  python3 tools/check_comments.py --claude-hook         # Claude Code PostToolUse / Stop hook
  python3 tools/check_comments.py --github              # in CI; picks bases from the push event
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


def repo_root():
    return Path(git('rev-parse', '--show-toplevel').strip())


def normalize_paths(paths, root):
    resolved_root = root.resolve()
    normalized = []
    for raw in paths:
        candidate = Path(raw)
        try:
            full = candidate.resolve() if candidate.is_absolute() else (Path.cwd() / candidate).resolve()
            rel = full.relative_to(resolved_root).as_posix()
        except ValueError:
            continue
        if rel not in normalized:
            normalized.append(rel)
    return normalized


def c_like_scan(text):
    """Map line number to all comment text and KDoc text on it, and return comments-blanked code."""
    comments, kdoc_comments, code = {}, {}, []
    i, line, n = 0, 1, len(text)
    depth = 0  # Kotlin block comments nest.
    in_kdoc = False
    while i < n:
        ch = text[i]
        if depth:
            if text.startswith('/*', i):
                depth += 1
                comments[line] = comments.get(line, '') + '/*'
                if in_kdoc:
                    kdoc_comments[line] = kdoc_comments.get(line, '') + '/*'
                i += 2; continue
            if text.startswith('*/', i):
                depth -= 1
                comments[line] = comments.get(line, '') + '*/'
                if in_kdoc:
                    kdoc_comments[line] = kdoc_comments.get(line, '') + '*/'
                if depth == 0:
                    in_kdoc = False
                i += 2; continue
            if ch == '\n':
                line += 1; code.append('\n')
            else:
                comments[line] = comments.get(line, '') + ch
                if in_kdoc:
                    kdoc_comments[line] = kdoc_comments.get(line, '') + ch
            i += 1
        elif text.startswith('//', i):
            end = text.find('\n', i)
            end = n if end < 0 else end
            comments[line] = comments.get(line, '') + text[i:end]
            i = end
        elif text.startswith('/*', i):
            depth = 1
            in_kdoc = text.startswith('/**', i) and not text.startswith('/**/', i)
            comments[line] = comments.get(line, '') + '/*'
            if in_kdoc:
                kdoc_comments[line] = kdoc_comments.get(line, '') + '/*'
            i += 2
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
    return comments, kdoc_comments, ''.join(code)


def c_like_comments(text):
    """Map line number to the comment text on it, and return the text with comments blanked."""
    comments, _, code = c_like_scan(text)
    return comments, code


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


def added_lines(base, head='HEAD', paths=None):
    """{path: set of line numbers in head} for lines the diff from base adds; head=None checks working tree."""
    if paths is not None and not paths:
        return {}
    if head is None:
        root = repo_root()
        out = git('-C', str(root), 'diff', '-U0', '--no-renames', '--no-color', base, '--', *(paths or []))
    else:
        root = None
        out = git('diff', '-U0', '--no-renames', '--no-color', base, head, '--', *(paths or []))
    added, path = {}, None
    for line in out.splitlines():
        if line.startswith('+++ '):
            path = line[6:] if line.startswith('+++ b/') else None
        elif line.startswith('@@') and path:
            match = re.search(r'\+(\d+)(?:,(\d+))?', line)
            start, count = int(match.group(1)), int(match.group(2) or 1)
            added.setdefault(path, set()).update(range(start, start + count))
    if head is None:
        untracked = git('-C', str(root), 'ls-files', '--others', '--exclude-standard', '--', *(paths or []))
        for raw_path in untracked.splitlines():
            if Path(raw_path).suffix in SUFFIXES and (root / raw_path).is_file():
                line_count = len((root / raw_path).read_text(encoding='utf-8', errors='replace').splitlines())
                if line_count:
                    added.setdefault(raw_path, set()).update(range(1, line_count + 1))
    return {p: lines for p, lines in added.items() if Path(p).suffix in SUFFIXES}


def grown_comment_edits(base, head, path):
    """Line numbers of hunks that change only comments and leave them longer."""
    if head is None:
        out = git('-C', str(repo_root()), 'diff', '-U0', '--no-renames', '--no-color', base, '--', path)
    else:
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


def known_identifiers(head='HEAD'):
    names = set()
    if head is None:
        root = repo_root()
        for path in git('-C', str(root), 'ls-files', '--cached', '--others', '--exclude-standard').splitlines():
            file_path = root / path
            if Path(path).suffix in C_LIKE and file_path.is_file():
                text = file_path.read_text(encoding='utf-8', errors='replace')
                names.update(IDENTIFIER.findall(c_like_comments(text)[1]))
        return names
    for path in git('ls-tree', '-r', '--full-tree', '--name-only', head).splitlines():
        if Path(path).suffix in C_LIKE:
            names.update(IDENTIFIER.findall(c_like_comments(git('show', f'{head}:{path}'))[1]))
    return names


def check(bases, head='HEAD', paths=None):
    """Return (errors, warnings) as (path, line, message), for lines added relative to every base."""
    if not bases:
        return [], []
    root = repo_root() if (head is None or paths is not None) else None
    normalized = normalize_paths(paths, root) if paths is not None else None
    if paths is not None and not normalized:
        return [], []
    per_base = [added_lines(base, head, paths=normalized) for base in bases]
    added = {path: set.intersection(*(lines.get(path, set()) for lines in per_base))
             for path in set().union(*per_base)}
    errors, warnings, names = [], [], None
    # The nearest base, so a branch's warnings cover its own edits and not its parent track's.
    nearest = bases[min(range(len(bases)), key=lambda i: sum(map(len, per_base[i].values())))]
    for path, lines in sorted(added.items()):
        if not lines:
            continue
        if head is None:
            file_path = root / path
            if not file_path.is_file():
                continue
            text = file_path.read_text(encoding='utf-8', errors='replace')
        else:
            text = git('show', f'{head}:{path}')
        source = text.splitlines()
        if path.endswith('.py'):
            comments, kdoc_comments = python_comments(text), {}
        else:
            comments, kdoc_comments, _ = c_like_scan(text)
        for number in sorted(lines):
            comment = comments.get(number)
            if not comment:
                continue
            if ISSUE.search(comment):
                errors.append((path, number, 'issue or PR number in a comment: put history in the '
                                             'commit or PR, or point to a docs/issues/ file'))
            if DATE.search(comment):
                warnings.append((path, number, 'date in a comment: comments describe the code as it stands'))
            kdoc = kdoc_comments.get(number, '')
            if path.endswith(('.kt', '.kts')) and '[' in kdoc:
                names = names if names is not None else known_identifiers(head)
                for target in LINK.findall(kdoc):
                    if target.split('.')[0] not in names:
                        errors.append((path, number, f'KDoc link [{target}] names nothing in the code'))
            if kdoc.lstrip().startswith('/**') and path.endswith(('.kt', '.java')):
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


def local_bases(head='HEAD'):
    """Merge-bases between head and each available long-lived remote track."""
    bases = []
    for name in LONG_LIVED:
        try:
            base = git('merge-base', head, f'refs/remotes/origin/{name}').strip()
        except subprocess.CalledProcessError:
            continue
        if base and base not in bases:
            bases.append(base)
    return bases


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
    return local_bases(head)


def run_claude_hook(raw_stdin, stream=None):
    """Handle Claude Code PostToolUse / Stop JSON on stdin; exit 2 blocks on errors, 0 allows."""
    out = sys.stderr if stream is None else stream
    try:
        payload = json.loads(raw_stdin) if raw_stdin.strip() else {}
    except json.JSONDecodeError:
        return 0
    if not isinstance(payload, dict) or payload.get('stop_hook_active'):
        return 0
    paths = None
    tool_input = payload.get('tool_input')
    if isinstance(tool_input, dict):
        file_path = tool_input.get('file_path')
        if not isinstance(file_path, str) or Path(file_path).suffix not in SUFFIXES:
            return 0
        paths = [file_path]
    errors, warnings = check(['HEAD'], head=None, paths=paths)
    for kind, found in (('warning', warnings), ('error', errors)):
        for path, line, message in found:
            print(f'{path}:{line}: {kind}: {message}', file=out)
    if errors:
        print(f'Comment check blocked: {len(errors)} errors, {len(warnings)} warnings on added lines.', file=out)
        return 2
    return 0


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--base', action='append', help='compare with this commit (repeatable)')
    parser.add_argument('--auto-base', action='store_true', help='pick merge-bases from origin tracks')
    parser.add_argument('--working-tree', action='store_true', help='check uncommitted working-tree edits')
    parser.add_argument('--files', nargs='+', help='limit check to specific file paths')
    parser.add_argument('--claude-hook', action='store_true', help='read Claude Code hook payload from stdin')
    parser.add_argument('--github', action='store_true', help='pick bases from the GitHub push event')
    args = parser.parse_args()
    if args.claude_hook:
        sys.exit(run_claude_hook(sys.stdin.read()))
    head = None if args.working_tree else 'HEAD'
    if args.github:
        event = json.loads(Path(os.environ['GITHUB_EVENT_PATH']).read_text())
        bases = github_bases(os.environ['GITHUB_EVENT_NAME'], os.environ['GITHUB_REF'],
                             os.environ['GITHUB_SHA'], event)
        if not bases:
            print('No comparison base for this event; nothing to check.')
            return
    elif args.base:
        bases = args.base
    elif args.auto_base:
        bases = local_bases('HEAD')
        if not bases:
            print('No origin track refs found; nothing to check.')
            return
    elif args.working_tree:
        bases = ['HEAD']
    else:
        parser.error('pass --base, --auto-base, --working-tree, --claude-hook, or --github')
    errors, warnings = check(bases, head=head, paths=args.files)
    for kind, found in (('warning', warnings), ('error', errors)):
        for path, line, message in found:
            print(f'::{kind} file={path},line={line}::{message}' if args.github else f'{path}:{line}: {kind}: {message}')
    print(f'Comment check: {len(errors)} errors, {len(warnings)} warnings on added lines.')
    if errors:
        sys.exit(1)


if __name__ == '__main__':
    main()

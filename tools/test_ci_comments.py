"""The comment check on added lines, against real Git histories."""
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from check_comments import (
    DATE,
    ISSUE,
    c_like_comments,
    c_like_scan,
    check,
    github_bases,
    local_bases,
    python_comments,
    run_claude_hook,
)


class CommentTextTest(unittest.TestCase):
    def test_kotlin_strings_are_not_comments(self):
        comments, code = c_like_comments('val url = "https://x/#123" // real\n/* a /* nested */ b */ val y = 1\n')
        self.assertEqual(comments, {1: '// real', 2: '/* a /* nested */ b */'})
        self.assertIn('val y = 1', code)
        self.assertNotIn('real', code)

    def test_raw_strings_span_lines(self):
        comments, _ = c_like_comments('val s = """\n// not a comment\n"""\n// one\n')
        self.assertEqual(comments, {4: '// one'})

    def test_kdoc_is_separated_from_line_and_plain_block_comments(self):
        text = '// [LineRef]\n/* [BlockRef] */\n/**/ val x = 1\n/** [KdocRef] */ // [TailRef]\n'
        comments, kdoc, _ = c_like_scan(text)
        self.assertEqual(sorted(comments), [1, 2, 3, 4])
        self.assertEqual(kdoc, {4: '/** [KdocRef] */'})

    def test_python_comments_and_docstrings_but_not_other_strings(self):
        text = '"""Module #12."""\nx = "#34"  # tail\n\n\ndef f():\n    """Doc\n    more."""\n    return "#56"\n'
        comments = python_comments(text)
        self.assertEqual(sorted(comments), [1, 2, 6, 7])
        self.assertIn('#12', comments[1])
        self.assertEqual(comments[2], '# tail')


class PatternTest(unittest.TestCase):
    def test_issue_numbers(self):
        for text in ('// fixed (#213)', '// see issue 658', '# PR #12', '// github.com/a/b/pull/9'):
            self.assertTrue(ISSUE.search(text), text)
        for text in ('// #1 signer', '// colour #121212', '// a&#38;b', '// step 2 of 3'):
            self.assertFalse(ISSUE.search(text), text)

    def test_dates_but_not_dated_paths(self):
        self.assertTrue(DATE.search('// changed on 2026-11-10'))
        self.assertFalse(DATE.search('// see docs/archive/audits/2026-10-01-card-availability.md'))


class RepoTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.addCleanup(temp.cleanup)
        old = Path.cwd()
        os.chdir(temp.name)
        self.addCleanup(os.chdir, old)
        for args in (('init', '-q', '-b', 'main'), ('config', 'user.name', 'CI test'),
                     ('config', 'user.email', 'ci@example.invalid'), ('config', 'commit.gpgsign', 'false'),
                     ('config', 'gc.auto', '0'), ('config', 'maintenance.auto', 'false')):
            self.git(*args)

    def git(self, *args):
        return subprocess.check_output(['git', *args], text=True).strip()

    def commit(self, files):
        for name, text in files.items():
            Path(name).parent.mkdir(parents=True, exist_ok=True)
            Path(name).write_text(text)
        self.git('add', '-A')
        self.git('commit', '-q', '-m', 'change')
        return self.git('rev-parse', 'HEAD')

    def test_only_added_lines_are_checked(self):
        base = self.commit({'A.kt': '// Old note (#12).\nclass Shelf\n'})
        self.commit({'A.kt': '// Old note (#12).\nclass Shelf\n'
                             '/** Uses [Shelf] and [Gone]; logged (#77). */\nfun f() = "#99"\n'})
        errors, warnings = check([base])
        self.assertEqual(sorted(message[:24] for _, line, message in errors if line == 3),
                         ['KDoc link [Gone] names n', 'issue or PR number in a '])
        self.assertFalse(any(line in (1, 4) for _, line, _ in errors))
        self.assertEqual(warnings, [])

    def test_private_kdoc_and_grown_comment_edits_warn(self):
        base = self.commit({'B.kt': '// Short.\nval a = 1\n'})
        self.commit({'B.kt': '// Short, but now with a much longer rewording.\nval a = 1\n'
                             '/** Why. */\n@Volatile\nprivate var b = 2\n'})
        errors, warnings = check([base])
        self.assertEqual(errors, [])
        self.assertEqual(sorted(line for _, line, _ in warnings), [1, 3])

    def test_feature_branches_skip_lines_their_track_already_had(self):
        root = self.commit({'C.kt': 'val c = 1\n'})
        self.git('update-ref', 'refs/remotes/origin/main', root)
        self.git('checkout', '-q', '-b', 'gen-4-progressive-blur')
        track = self.commit({'C.kt': 'val c = 1\n// Track note (#45).\n'})
        self.git('update-ref', 'refs/remotes/origin/gen-4-progressive-blur', track)
        self.git('checkout', '-q', '-b', 'claude/topic')
        head = self.commit({'C.kt': 'val c = 1\n// Track note (#45).\n// Branch note.\n'})
        bases = github_bases('push', 'refs/heads/claude/topic', head, {'before': track})
        self.assertEqual(bases, [root, track])
        self.assertEqual(check(bases), ([], []))

    def test_long_lived_branches_check_the_push(self):
        before = self.commit({'D.py': 'x = 1\n'})
        head = self.commit({'D.py': 'x = 1  # Since 2026-12-01 (#12).\n'})
        bases = github_bases('push', 'refs/heads/main', head, {'before': before})
        self.assertEqual(bases, [before])
        errors, warnings = check(bases)
        self.assertEqual([line for _, line, _ in errors], [1])
        self.assertEqual([line for _, line, _ in warnings], [1])
        self.assertEqual(github_bases('push', 'refs/tags/v1.0.0', head, {}), [])
        self.assertEqual(github_bases('workflow_dispatch', 'refs/heads/main', head, {}), [])

    def test_bracketed_text_outside_kdoc_is_not_a_link_error(self):
        base = self.commit({'E.kt': 'class Existing\n'})
        self.commit({'E.kt': 'class Existing\n'
                             '// Maps [MissingInLine] to indices.\n'
                             '/* Also [MissingInBlock] */\n'
                             '/** Valid [Existing] and broken [MissingInKdoc]. */\n'
                             'fun f() = 1\n'})
        errors, warnings = check([base])
        self.assertEqual([(line, msg[:35]) for _, line, msg in errors],
                         [(4, 'KDoc link [MissingInKdoc] names not')])
        self.assertEqual(warnings, [])

    def test_working_tree_checks_modified_and_untracked_files(self):
        self.commit({'F.kt': 'class Base\n'})
        Path('F.kt').write_text('class Base\n/** Uses [DraftType] and [Ghost]. */\nfun g() = 1\n')
        Path('NewFile.kt').write_text('class DraftType\n// Added for #42.\n')
        errors, warnings = check(['HEAD'], head=None)
        self.assertEqual(sorted((p, line, msg[:18]) for p, line, msg in errors),
                         [('F.kt', 2, 'KDoc link [Ghost] '), ('NewFile.kt', 2, 'issue or PR number')])
        self.assertEqual(warnings, [])

        scoped_errors, _ = check(['HEAD'], head=None, paths=['F.kt'])
        self.assertEqual([(p, line) for p, line, _ in scoped_errors], [('F.kt', 2)])

    def test_claude_hook_blocks_errors_allows_warnings_and_guards_stop_loop(self):
        self.commit({'G.kt': 'val x = 1\n'})
        target = str(Path('G.kt').resolve())

        # Non-code file exits cleanly without blocking.
        buf = io.StringIO()
        code = run_claude_hook(json.dumps({'tool_input': {'file_path': str(Path('README.md').resolve())}}), buf)
        self.assertEqual(code, 0)
        self.assertEqual(buf.getvalue(), '')

        # Warning-only edit reports warning but does not block.
        Path('G.kt').write_text('val x = 1\n/** Private doc. */\nprivate val y = 2\n')
        buf = io.StringIO()
        code = run_claude_hook(json.dumps({'tool_input': {'file_path': target}}), buf)
        self.assertEqual(code, 0)
        self.assertIn('warning:', buf.getvalue())

        # Error edit blocks with exit code 2 on PostToolUse and Stop.
        Path('G.kt').write_text('val x = 1\n// Broken (#99).\n')
        buf = io.StringIO()
        code = run_claude_hook(json.dumps({'tool_input': {'file_path': target}}), buf)
        self.assertEqual(code, 2)
        self.assertIn('error:', buf.getvalue())

        buf = io.StringIO()
        code = run_claude_hook(json.dumps({'hook_event_name': 'Stop', 'stop_hook_active': False}), buf)
        self.assertEqual(code, 2)
        self.assertIn('G.kt:2: error:', buf.getvalue())

        # Active stop hook exits 0 to prevent infinite loops.
        buf = io.StringIO()
        code = run_claude_hook(json.dumps({'hook_event_name': 'Stop', 'stop_hook_active': True}), buf)
        self.assertEqual(code, 0)
        self.assertEqual(buf.getvalue(), '')

    def test_local_bases_deduplicates_available_origin_tracks(self):
        root = self.commit({'H.kt': 'val h = 1\n'})
        self.git('update-ref', 'refs/remotes/origin/main', root)
        self.git('update-ref', 'refs/remotes/origin/gen-4-progressive-blur', root)
        self.assertEqual(local_bases('HEAD'), [root])


if __name__ == '__main__':
    unittest.main()

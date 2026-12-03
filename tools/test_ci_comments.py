"""The comment check on added lines, against real Git histories."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from check_comments import DATE, ISSUE, c_like_comments, check, github_bases, python_comments


class CommentTextTest(unittest.TestCase):
    def test_kotlin_strings_are_not_comments(self):
        comments, code = c_like_comments('val url = "https://x/#123" // real\n/* a /* nested */ b */ val y = 1\n')
        self.assertEqual(comments, {1: '// real', 2: '/* a /* nested */ b */'})
        self.assertIn('val y = 1', code)
        self.assertNotIn('real', code)

    def test_raw_strings_span_lines(self):
        comments, _ = c_like_comments('val s = """\n// not a comment\n"""\n// one\n')
        self.assertEqual(comments, {4: '// one'})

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


if __name__ == '__main__':
    unittest.main()

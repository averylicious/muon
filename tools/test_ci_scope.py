"""Exercise real Git histories so docs commits cannot hide unmerged application work."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

import ci_scope


class ScopeTest(unittest.TestCase):
    def setUp(self):
        # Git can still be writing to .git (auto gc or maintenance) when cleanup runs, which made
        # the removal fail with "Directory not empty" on a CI runner. Turn those off, and don't let
        # a leftover temp file fail a test that passed.
        temp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.addCleanup(temp.cleanup)
        old = Path.cwd()
        os.chdir(temp.name)
        self.addCleanup(os.chdir, old)
        self.git('init', '-q', '-b', 'main')
        self.git('config', 'user.name', 'CI test')
        self.git('config', 'user.email', 'ci@example.invalid')
        self.git('config', 'commit.gpgsign', 'false')
        self.git('config', 'gc.auto', '0')
        self.git('config', 'maintenance.auto', 'false')
        self.base = self.commit('README.md', '# Hello\n')
        self.git('update-ref', 'refs/remotes/origin/main', self.base)

    def git(self, *args):
        return subprocess.check_output(['git', *args], stderr=subprocess.PIPE).decode().strip()

    def commit(self, name, content):
        path = Path(name)
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content)
        self.git('add', '.')
        self.git('commit', '-qm', 'test')
        return self.git('rev-parse', 'HEAD')

    def scope(self, head, before=None, ref='refs/heads/docs'):
        return ci_scope.classify('push', ref, head, {'before': before or self.base})[0]

    def test_docs_and_new_docs_branch_skip(self):
        head = self.commit('docs/a guide.md', '# Guide\n')
        self.assertFalse(self.scope(head))
        self.assertFalse(self.scope(head, '0' * 40))
        self.assertFalse(self.scope(head, ref='refs/heads/main'))

    def test_docs_after_code_on_feature_branch_still_build(self):
        code = self.commit('app/Thing.kt', 'class Thing')
        head = self.commit('README.md', '# Updated\n')
        self.assertTrue(self.scope(head, code))

    def test_docs_pushed_to_main_after_code_skip(self):
        # The push that brought the code has a run of its own, which later pushes never cancel.
        code = self.commit('app/Thing.kt', 'class Thing')
        head = self.commit('docs/note.md', '# Note\n')
        self.assertFalse(self.scope(head, code, ref='refs/heads/main'))

    def docs_merge(self, path='app/Thing.kt', main_docs=False, previous_code=False):
        self.git('checkout', '-qb', 'docs')
        if previous_code:
            self.commit('app/Feature.kt', 'class Feature')
        before = self.commit('docs/note.md', '# Note\n')
        self.git('checkout', 'main')
        code = self.commit(path, 'main update')
        if main_docs:
            self.commit('README.md', '# Main note\n')
        self.git('update-ref', 'refs/remotes/origin/main', 'HEAD')
        self.git('checkout', 'docs')
        self.git('merge', '--no-ff', '-m', 'Refresh main', 'main')
        return before, self.git('rev-parse', 'HEAD'), code

    def test_docs_merge_of_main_skips(self):
        for path in ['app/Thing.kt', 'tools/check.py', 'docs/signing-certificates.txt']:
            with self.subTest(path=path):
                # Each fixture starts a separate real history.
                before, head, _ = self.docs_merge(path=path)
                build, reason, paths = ci_scope.classify(
                    'push', 'refs/heads/docs', head, {'before': before})
                self.assertFalse(build)
                self.assertIn("main's own run builds what it brought in", reason)
                self.assertEqual({'docs/note.md'}, paths)
                self.git('checkout', 'main')
                self.git('branch', '-D', 'docs')

    def test_docs_merge_after_main_and_main_docs_skips(self):
        before, head, _ = self.docs_merge(main_docs=True)
        self.assertFalse(self.scope(head, before))

    def test_docs_merge_with_feature_code_still_builds(self):
        before, head, _ = self.docs_merge(previous_code=True)
        self.assertTrue(self.scope(head, before))

    def test_removing_previous_feature_code_during_merge_still_builds(self):
        before, _, _ = self.docs_merge(previous_code=True)
        self.git('rm', 'app/Feature.kt')
        self.git('commit', '-qm', 'Remove feature code')
        self.assertTrue(self.scope(self.git('rev-parse', 'HEAD'), before))

    def test_force_push_replacing_docs_history_with_main_builds(self):
        before, head, code = self.docs_merge()
        self.git('checkout', '-qb', 'replacement', code)
        replacement = self.commit('docs/replacement.md', '# Replacement\n')
        self.assertTrue(self.scope(replacement, before))

    def test_docs_head_missing_current_main_still_builds(self):
        before, head, _ = self.docs_merge()
        self.git('checkout', 'main')
        self.commit('README.md', '# New main note\n')
        self.git('update-ref', 'refs/remotes/origin/main', 'HEAD')
        self.assertTrue(self.scope(head, before))

    def test_multi_commit_push_includes_code(self):
        self.commit('app/Thing.kt', 'class Thing')
        head = self.commit('docs/note.md', '# Note\n')
        self.assertTrue(self.scope(head, ref='refs/heads/main'))

    def test_sensitive_and_unknown_paths_build(self):
        for path in ['app/a.md', '.github/workflows/android.yml', 'gradle/x',
                     'tools/x.py', 'docs/generate.py', 'docs/signing-certificates.txt', '.gitignore', 'unknown.file']:
            with self.subTest(path=path):
                self.assertFalse(ci_scope.is_documentation(path))
        for path in ['AGENTS.md', 'CLAUDE.md', 'docs/design/dark/player.png', '.github/pull_request_template.md']:
            self.assertTrue(ci_scope.is_documentation(path))

    def test_rename_from_code_to_docs_builds(self):
        code = self.commit('app/code.kt', 'class Code')
        self.git('update-ref', 'refs/remotes/origin/main', code)
        Path('docs').mkdir()
        self.git('mv', 'app/code.kt', 'docs/code.md')
        self.git('commit', '-qm', 'move')
        self.assertTrue(self.scope(self.git('rev-parse', 'HEAD'), code))

    def test_docs_deletion_can_skip(self):
        Path('README.md').unlink()
        self.git('add', '-u')
        self.git('commit', '-qm', 'delete')
        self.assertFalse(self.scope(self.git('rev-parse', 'HEAD')))

    def test_force_push_compares_removed_code(self):
        code = self.commit('app/code.kt', 'class Code')
        self.git('reset', '--hard', self.base)
        head = self.commit('docs/note.md', '# Note')
        self.assertTrue(self.scope(head, code))

    def test_unknown_history_or_empty_diff_builds(self):
        self.assertTrue(self.scope(self.base))
        self.assertTrue(self.scope(self.base, 'f' * 40))
        self.assertTrue(self.scope(self.base, '--bad-revision'))
        self.git('update-ref', '-d', 'refs/remotes/origin/main')
        head = self.commit('README.md', '# Updated')
        self.assertTrue(self.scope(head))

    def test_deleted_branch_needs_no_apks(self):
        self.assertFalse(ci_scope.classify('push', 'refs/heads/old', self.base,
                                          {'deleted': True, 'after': '0' * 40})[0])

    def test_manual_and_tag_always_build(self):
        for event, ref in [('workflow_dispatch', 'refs/heads/docs'), ('push', 'refs/tags/v1.0.0')]:
            self.assertTrue(ci_scope.classify(event, ref, self.base, {})[0])

    def test_document_checks(self):
        Path('docs').mkdir()
        path = Path('docs/check.md')
        path.write_text('Heading\n=======\n~~~text\n```\n~~~~\n')
        ci_scope.check_documents([str(path), 'docs/deleted.md'])
        for bad in ['```python\nmissing close', '<<<<<<< HEAD\ntext', 'bad\0text']:
            path.write_text(bad)
            with self.assertRaises(ValueError):
                ci_scope.check_documents([str(path)])
        path.write_bytes(b'\xff')
        with self.assertRaises(UnicodeError):
            ci_scope.check_documents([str(path)])


if __name__ == '__main__':
    unittest.main()

"""Protect the wrapper check and its ordering before cache restore/signing in every Gradle workflow."""
import hashlib
from pathlib import Path
import re
import tempfile
import unittest

from verify_gradle_wrapper import verify_wrapper
from workflow_text import gradle_jobs


ROOT = Path(__file__).resolve().parents[1]


class WrapperVerificationTest(unittest.TestCase):
    def test_reviewed_tracked_wrapper_passes(self):
        verify_wrapper(ROOT / 'gradle/wrapper/gradle-wrapper.jar')

    def test_modified_missing_and_symlinked_wrappers_are_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'wrapper.jar'
            original = b'approved fixture'
            expected = hashlib.sha256(original).hexdigest()
            path.write_bytes(original)
            verify_wrapper(path, expected)
            path.write_bytes(original + b'changed')
            with self.assertRaises(ValueError):
                verify_wrapper(path, expected)
            path.unlink()
            with self.assertRaises(ValueError):
                verify_wrapper(path, expected)
            target = Path(directory) / 'target.jar'
            target.write_bytes(original)
            path.symlink_to(target)
            with self.assertRaises(ValueError):
                verify_wrapper(path, expected)

    def test_all_gradle_workflows_check_before_cache_restore_and_gradle(self):
        for name, workflow in gradle_jobs():
            with self.subTest(job=name):
                blocks = workflow.split('      - name: ')
                guard = next(block for block in blocks if block.startswith('Verify wrapper before Gradle cache restore'))
                self.assertIn('run: python3 tools/verify_gradle_wrapper.py', guard)
                self.assertNotIn('continue-on-error', guard)
                self.assertNotIn('if:', guard)
                index = workflow.index('run: python3 tools/verify_gradle_wrapper.py')
                self.assertLess(index, workflow.index('uses: gradle/actions/setup-gradle@'))
                self.assertLess(index, workflow.index('./gradlew'))
                self.assertNotIn('continue-on-error', workflow)
                self.assertNotIn('if: always()', blocks[blocks.index(guard) + 1])
                if 'Restore ' in workflow:
                    self.assertLess(index, workflow.index('- name: Restore '))

    def test_all_gradle_workflows_verify_fresh_temurin_archives(self):
        pins = set()
        for name, workflow in gradle_jobs():
            with self.subTest(job=name):
                setup = next(block for block in workflow.split('      - name: ')
                             if block.startswith('Set up Java 17'))
                match = re.search(r'uses: (actions/setup-java@[0-9a-f]{40})\b', setup)
                self.assertIsNotNone(match)
                pins.add(match.group(1))
                self.assertIn('distribution: temurin', setup)
                self.assertIn('verify-signature: true', setup)
                for bypass in ('continue-on-error', 'verify-signature-public-key:', 'jdk-file:', 'jdkFile:', 'cache:'):
                    self.assertNotIn(bypass, setup)
                # Keep one reviewed Java setup step; do not silently add a second runtime selection.
                self.assertEqual(workflow.count('uses: actions/setup-java@'), 1)
                self.assertLess(workflow.index('uses: actions/setup-java@'), workflow.index('./gradlew'))
        self.assertEqual(len(pins), 1)

if __name__ == '__main__':
    unittest.main()

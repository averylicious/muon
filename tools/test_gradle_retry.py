import sys
import unittest

import gradle_retry

MISSING_PLUGIN = """* What went wrong:
Plugin [id: 'org.jetbrains.kotlin.android', version: '2.2.21', apply: false] was not found in any of the following sources:
- Plugin Repositories (could not resolve plugin artifact 'org.jetbrains.kotlin.android:org.jetbrains.kotlin.android.gradle.plugin:2.2.21')
"""
FAILED_TEST = '> Task :app:testDebugUnitTest FAILED\nThere were failing tests.\n'


class GradleRetryTest(unittest.TestCase):
    def outcome(self, *results):
        """The exit code, how often Gradle ran, and the waits in between."""
        left = list(results)
        waits = []
        code = gradle_retry.run_with_retries(['./gradlew'], runner=lambda _: left.pop(0), sleep=waits.append)
        return code, len(results) - len(left), waits

    def test_a_good_build_runs_once(self):
        self.assertEqual(self.outcome((0, 'BUILD SUCCESSFUL')), (0, 1, []))

    def test_a_missing_plugin_is_tried_again(self):
        self.assertEqual(self.outcome((1, MISSING_PLUGIN), (0, 'BUILD SUCCESSFUL')), (0, 2, [15]))

    def test_it_gives_up_after_the_last_wait(self):
        self.assertEqual(self.outcome(*[(1, MISSING_PLUGIN)] * 3), (1, 3, [15, 45]))

    def test_a_failing_test_is_never_run_again(self):
        self.assertEqual(self.outcome((1, FAILED_TEST)), (1, 1, []))

    def test_a_real_failure_after_a_retry_stands(self):
        self.assertEqual(self.outcome((1, MISSING_PLUGIN), (1, FAILED_TEST)), (1, 2, [15]))

    def test_the_command_keeps_its_exit_code_and_output(self):
        code, output = gradle_retry.run([sys.executable, '-c', 'print("Could not GET x"); raise SystemExit(3)'])
        self.assertEqual(code, 3)
        self.assertTrue(gradle_retry.failed_to_download(output))


if __name__ == '__main__':
    unittest.main()

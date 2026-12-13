"""The required check passes only when the jobs this run's scope needs all succeeded."""
import unittest

from ci_gate import failures, main


def results(scope='success', test_lint='success', build_sign='success', build_stable='skipped'):
    return {'scope': scope, 'test-lint': test_lint, 'build-sign': build_sign, 'build-stable': build_stable}


class GateTest(unittest.TestCase):
    def test_passing_layouts(self):
        self.assertEqual([], failures(results(), 'true', 'canary'))
        self.assertEqual([], failures(results(), 'true', 'none'))
        self.assertEqual([], failures(results(build_sign='skipped', build_stable='success'), 'true', 'stable'))
        self.assertEqual([], failures(results(test_lint='skipped', build_sign='skipped'), 'false', ''))

    def test_any_failed_cancelled_or_skipped_required_job_fails(self):
        for bad in ('failure', 'cancelled', 'skipped', ''):
            with self.subTest(result=bad):
                self.assertTrue(failures(results(scope=bad), 'true', 'canary'))
                self.assertTrue(failures(results(test_lint=bad), 'true', 'canary'))
                self.assertTrue(failures(results(build_sign=bad), 'true', 'none'))
                self.assertTrue(failures(results(build_sign='skipped', build_stable=bad), 'true', 'stable'))

    def test_wrong_build_job_for_the_channel_fails(self):
        self.assertTrue(failures(results(build_stable='success'), 'true', 'canary'))
        self.assertTrue(failures(results(build_sign='success', build_stable='success'), 'true', 'stable'))
        self.assertTrue(failures(results(), 'true', 'stable'))

    def test_documentation_runs_must_skip_every_build_job(self):
        self.assertTrue(failures(results(build_sign='skipped'), 'false', ''))
        self.assertTrue(failures(results(test_lint='skipped', build_sign='skipped', build_stable='failure'),
                                 'false', ''))

    def test_unexpected_scope_outputs_fail_closed(self):
        for build_apks, channel in [('', ''), ('True', 'canary'), ('true', ''), ('true', 'Stable')]:
            with self.subTest(build_apks=build_apks, channel=channel):
                self.assertTrue(failures(results(), build_apks, channel))

    def test_main_reads_job_results_from_the_environment(self):
        env = {'SCOPE_RESULT': 'success', 'BUILD_APKS': 'true', 'CHANNEL': 'canary',
               'TEST_LINT_RESULT': 'success', 'BUILD_SIGN_RESULT': 'success', 'BUILD_STABLE_RESULT': 'skipped'}
        from contextlib import redirect_stdout
        from io import StringIO
        with redirect_stdout(StringIO()):
            main(env)
            with self.assertRaisesRegex(SystemExit, 'test-lint: failure'):
                main({**env, 'TEST_LINT_RESULT': 'failure'})


if __name__ == '__main__':
    unittest.main()

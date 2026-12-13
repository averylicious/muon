"""Signing keys reach only the build jobs that need them; the release key only Stable tags.

Separate jobs keep secrets away from unit tests and full lint; they do not isolate the build jobs
from the source they build (docs/ci.md).
"""
from pathlib import Path
import re
import unittest

from workflow_text import app_tasks, jobs, step, steps

ROOT = Path(__file__).resolve().parents[1]
WORKFLOW = (ROOT / '.github/workflows/android.yml').read_text()
JOBS = jobs(WORKFLOW)
CHECKS = {':app:testDebugUnitTest', ':app:testReleaseUnitTest', ':app:lintDebug', ':app:lintRelease'}
SIGNED = {':app:assembleDebug', ':app:assembleRelease'}
BUILD_APKS = "needs.scope.outputs.build_apks == 'true'"


def condition(job):
    return re.search(r'(?m)^    if: (.+)$', JOBS[job]).group(1)


def artifact_name(outputs):
    """Evaluate the actual upload expression's `a && 'x' || ... || 'y'` form with these scope outputs."""
    upload = step(JOBS['build-sign'], 'Upload debug APK')
    expression = re.search(r"name: app-\$\{\{ (.+?) \}\}-\$\{\{ github\.sha \}\}", upload).group(1)
    for alternative in expression.split(' || '):
        parts = alternative.split(' && ')
        if len(parts) == 1:
            return parts[0].strip("'")
        condition_, value = parts
        key, expected = re.fullmatch(r"needs\.scope\.outputs\.(\w+) == '(\w+)'", condition_).groups()
        if outputs[key] == expected:
            return value.strip("'")
    raise AssertionError('Expression has no default name')


class JobLayoutTest(unittest.TestCase):
    def test_jobs_and_the_required_check_name(self):
        self.assertEqual(['scope', 'test-lint', 'build-sign', 'build-stable', 'gate', 'publish'], list(JOBS))
        self.assertEqual(re.findall(r'(?m)^    name: Build, test and sign$', WORKFLOW), ['    name: Build, test and sign'])
        self.assertIn('    name: Build, test and sign\n', JOBS['gate'])
        for job in ('test-lint', 'build-sign', 'build-stable'):
            self.assertIn('    needs: scope\n', JOBS[job])

    def test_scope_job_runs_no_gradle_sdk_or_secrets(self):
        scope = JOBS['scope']
        for forbidden in ('./gradlew', 'setup-java', 'sdkmanager', 'secrets.', 'environment:'):
            self.assertNotIn(forbidden, scope)
        self.assertIn("unittest discover -s tools -p 'test_ci*.py'", scope)

    def test_build_jobs_split_by_channel(self):
        self.assertEqual(BUILD_APKS, condition('test-lint'))
        self.assertEqual(f"{BUILD_APKS} && needs.scope.outputs.channel != 'stable'", condition('build-sign'))
        self.assertEqual(f"{BUILD_APKS} && needs.scope.outputs.channel == 'stable'", condition('build-stable'))

    def test_gate_requires_every_job_and_cannot_be_skipped(self):
        gate = JOBS['gate']
        self.assertIn('    needs: [scope, test-lint, build-sign, build-stable]\n', gate)
        self.assertEqual('always()', condition('gate'))
        self.assertIn('run: python3 -I tools/ci_gate.py', gate)
        for job, variable in [('scope', 'SCOPE_RESULT'), ('test-lint', 'TEST_LINT_RESULT'),
                              ('build-sign', 'BUILD_SIGN_RESULT'), ('build-stable', 'BUILD_STABLE_RESULT')]:
            self.assertIn(f'{variable}: ${{{{ needs.{job}.result }}}}', gate)
        self.assertNotIn('secrets.', gate)
        self.assertNotIn('continue-on-error', WORKFLOW)

    def test_publish_waits_for_the_gate(self):
        publish = JOBS['publish']
        self.assertIn('    needs: [scope, gate]\n', publish)
        self.assertIn("!cancelled() && needs.gate.result == 'success'", publish)
        self.assertNotIn('always()', publish)


class SigningScopeTest(unittest.TestCase):
    def test_tests_and_lint_run_in_a_job_without_secrets(self):
        job = JOBS['test-lint']
        for forbidden in ('secrets.', 'KEYSTORE', 'PASSWORD', 'environment:'):
            self.assertNotIn(forbidden, job)
        self.assertEqual(CHECKS, app_tasks(job))
        self.assertIn('./gradlew --no-daemon', step(job, 'Run unit tests and lint'))

    def test_build_jobs_only_assemble(self):
        for name in ('build-sign', 'build-stable'):
            with self.subTest(job=name):
                self.assertEqual(SIGNED, app_tasks(JOBS[name]))
        gradle = [name for name, job in JOBS.items() if './gradlew' in job]
        self.assertEqual(['test-lint', 'build-sign', 'build-stable'], gradle)

    def test_non_stable_jobs_never_reference_the_release_key(self):
        for name, job in JOBS.items():
            if name != 'build-stable':
                with self.subTest(job=name):
                    self.assertNotIn('MUON_RELEASE', job)
                    self.assertNotIn('RELEASE_KEYSTORE', job)
                    self.assertNotIn('RELEASE_PASSWORD', job)
                    self.assertNotIn('environment:', job)
        self.assertEqual(re.findall(r'\$\{\{ secrets\.(\w+) \}\}', JOBS['build-sign']),
                         ['MUON_DEBUG_KEYSTORE_BASE64'])

    def test_release_key_only_in_the_release_environment(self):
        stable = JOBS['build-stable']
        self.assertIn('    environment: release\n', stable)
        self.assertEqual(WORKFLOW.count('environment:'), 1)
        self.assertEqual(sorted(set(re.findall(r'\$\{\{ secrets\.(\w+) \}\}', stable))),
                         ['MUON_DEBUG_KEYSTORE_BASE64', 'MUON_RELEASE_KEYSTORE_BASE64', 'MUON_RELEASE_PASSWORD'])

    def test_secrets_appear_only_in_key_restoration_and_signed_assemble(self):
        holders = [(name, block.splitlines()[0]) for name, job in JOBS.items()
                   for block in steps(job) if '${{ secrets.' in block]
        self.assertEqual([('build-sign', 'Restore debug signing key'), ('build-stable', 'Restore signing keys'),
                          ('build-stable', 'Build signed APKs')], holders)
        for name in ('build-sign', 'build-stable'):
            job = JOBS[name]
            names = [block.splitlines()[0] for block in steps(job)]
            cleanup = names.index('Remove signing files')
            self.assertIn('if: always()', step(job, 'Remove signing files'))
            self.assertEqual(cleanup, len(names) - 1)
            self.assertLess(next(i for i, n in enumerate(names) if n.startswith('Restore')), cleanup)

    def test_stable_ancestry_is_rechecked_before_keys(self):
        names = [block.splitlines()[0] for block in steps(JOBS['build-stable'])]
        self.assertLess(names.index('Recheck Stable tag ancestry before signing'), names.index('Restore signing keys'))
        self.assertIn('fetch-depth: 0', step(JOBS['build-stable'], 'Check out source'))

    def test_non_stable_release_artifact_says_it_is_debug_signed(self):
        line = 'Signing: debug key (non-Stable CI verification build; Stable v* tags use muon-release)'
        self.assertIn(line, step(JOBS['build-sign'], 'Verify APK signatures and prepare artifacts'))
        self.assertNotIn('Signing:', JOBS['build-stable'])

    def test_diagnostic_artifact_has_a_distinct_name(self):
        self.assertEqual('debug', artifact_name({'diagnostic': 'false'}))
        self.assertEqual('diagnostic', artifact_name({'diagnostic': 'true'}))
        self.assertIn('name: app-debug-${{ github.sha }}', JOBS['build-stable'])
        self.assertIn("name: app-${{ needs.scope.outputs.channel == 'canary' && 'debug' || 'release' }}"
                      "-${{ github.sha }}", JOBS['publish'])


class GradleSigningTest(unittest.TestCase):
    def test_release_falls_back_to_the_debug_key_only_without_any_release_setting(self):
        gradle = (ROOT / 'app/build.gradle.kts').read_text()
        release = gradle[gradle.index('getByName("release") {'):gradle.index('create("benchmark")')]
        self.assertIn('signingConfig = signingConfigs.getByName(if (releaseKeystore != null) "release" else "debug")',
                      release)
        self.assertIn('if (releaseKeystore == null && providers.environmentVariable("MUON_RELEASE_PASSWORD").isPresent)',
                      gradle)
        self.assertIn('if (releaseKeystore != null && releaseKeystore.isBlank())', gradle)
        self.assertIn('storePassword = providers.environmentVariable("MUON_RELEASE_PASSWORD").get()', gradle)
        self.assertIn('keyAlias = "muon-release"', gradle)


if __name__ == '__main__':
    unittest.main()

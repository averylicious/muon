"""Keep the opt-in diagnostic build manual, branch-only, debuggable only in Canary and never published."""
import importlib.util
import os
from pathlib import Path
import sys
import tempfile
import unittest

TOOLS = Path(__file__).resolve().parent
ROOT = TOOLS.parent
sys.path.insert(0, str(TOOLS))
import diagnostic_mode as mode  # noqa: E402
from workflow_text import jobs  # noqa: E402

from release_channel import select as select_channel

spec = importlib.util.spec_from_file_location('verify_apks', TOOLS / 'verify-apks.py')
verify = importlib.util.module_from_spec(spec)
spec.loader.exec_module(verify)

WORKFLOW = (ROOT / '.github/workflows/android.yml').read_text()
JOBS = jobs(WORKFLOW)
SCOPE, PUBLISH = JOBS['scope'], JOBS['publish']
BUILDS = (JOBS['build-sign'], JOBS['build-stable'])


def env(event='workflow_dispatch', ref_type='branch', ref_name='topic', request='true', gradle=None, **extra):
    values = {'GITHUB_EVENT_NAME': event, 'GITHUB_REF_TYPE': ref_type, 'GITHUB_REF_NAME': ref_name,
              mode.DIAGNOSTIC_REQUEST_ENV: request, 'MUON_VERSION_CODE': '42', 'MUON_VERSION_NAME': '0.1.0', **extra}
    if gradle is not None:
        values[mode.DIAGNOSTIC_GRADLE_ENV] = gradle
    return values


def step(name, job=SCOPE):
    return next(block for block in job.split('      - name: ') if block.startswith(name))


class SelectionTest(unittest.TestCase):
    def test_only_an_explicit_manual_branch_request_is_diagnostic(self):
        self.assertTrue(mode.select('workflow_dispatch', 'branch', 'codex/topic', 'true'))
        for args in [('push', 'branch', 'codex/topic', ''), ('push', 'branch', 'main', ''),
                     ('push', 'tag', 'v1.2.3', ''), ('workflow_dispatch', 'branch', 'main', 'false'),
                     ('workflow_dispatch', 'tag', 'v1.2.3', 'false'),
                     ('workflow_dispatch', 'branch', 'codex/topic', 'false')]:
            with self.subTest(args=args):
                self.assertFalse(mode.select(*args))

    def test_requests_that_could_publish_fail_rather_than_being_ignored(self):
        for ref_type, ref_name in [('branch', 'main'), ('tag', 'v1.2.3'), ('tag', 'topic')]:
            with self.subTest(ref=ref_name), self.assertRaises(ValueError):
                mode.select('workflow_dispatch', ref_type, ref_name, 'true')

    def test_invalid_or_unexpected_input_fails_closed(self):
        for request in ['True', 'TRUE', '1', 'yes', ' true', 'true\n', 'false ', '0', '']:
            with self.subTest(request=request), self.assertRaises(ValueError):
                mode.select('workflow_dispatch', 'branch', 'topic', request)
        # A push has no inputs, so any value came from somewhere else.
        for request in ['true', 'false', 'x']:
            with self.subTest(push=request), self.assertRaises(ValueError):
                mode.select('push', 'branch', 'topic', request)
        for event, ref_type, ref_name in [('pull_request', 'branch', 'topic'), ('schedule', 'branch', 'topic'),
                                          ('', 'branch', 'topic'), ('workflow_dispatch', '', 'topic'),
                                          ('workflow_dispatch', 'branch', '')]:
            with self.subTest(event=event, ref_type=ref_type), self.assertRaises(ValueError):
                mode.select(event, ref_type, ref_name, 'false')

    def test_step_writes_gradle_setting_output_and_summary(self):
        for values, expected in [(env(), 'true'), (env(request='false'), 'false'),
                                 (env(event='push', ref_name='main', request=''), 'false')]:
            with self.subTest(expected=expected), tempfile.TemporaryDirectory() as temp:
                files = {key: Path(temp, key) for key in ['GITHUB_ENV', 'GITHUB_OUTPUT', 'GITHUB_STEP_SUMMARY']}
                mode.main({**values, 'GITHUB_SHA': 'a' * 40, **{key: str(path) for key, path in files.items()}})
                self.assertEqual(files['GITHUB_ENV'].read_text(), f'{mode.DIAGNOSTIC_GRADLE_ENV}={expected}\n')
                self.assertEqual(files['GITHUB_OUTPUT'].read_text(), f'diagnostic={expected}\n')
                summary = files['GITHUB_STEP_SUMMARY']
                if expected == 'true':
                    text = summary.read_text()
                    for phrase in ['debugging enabled', f'app-diagnostic-{"a" * 40}', 'not representative',
                                   'Nothing is published', 'non-debuggable']:
                        self.assertIn(phrase, text)
                else:
                    self.assertFalse(summary.exists())


class ApkExpectationTest(unittest.TestCase):
    @staticmethod
    def badging(package, version_name, label, debuggable):
        return (f"package: name='{package}' versionCode='42' versionName='{version_name}' platformBuildVersionName='17'\n"
                f"application-label:'{label}'\n" + ('application-debuggable\n' if debuggable else ''))

    def check(self, expectation, debuggable, label=None, version=None):
        variant, package, expected_label, suffix, expected_debuggable = expectation
        verify.check_badging(variant, self.badging(package, version or '0.1.0' + suffix, label or expected_label,
                                                   debuggable),
                             package, expected_label, '42', '0.1.0' + suffix, expected_debuggable)

    def test_standard_identity_is_unchanged_and_never_debuggable(self):
        for values in [env(event='push', ref_name='main', request='', gradle='false'),
                       env(event='push', ref_type='tag', ref_name='v1.2.3', request='', gradle='false'),
                       env(request='false', gradle='false')]:
            with self.subTest(event=values['GITHUB_EVENT_NAME'], ref=values['GITHUB_REF_NAME']):
                debug, release = verify.expectations(values)
                self.assertEqual(debug, ('debug', 'dev.avery.muon.canary', 'Muon β', '-canary.42', False))
                self.assertEqual(release, ('release', 'dev.avery.muon', 'Muon', '', False))
                self.check(debug, False)
                self.check(release, False)
                for expectation in (debug, release):
                    with self.assertRaisesRegex(SystemExit, 'must not be debuggable'):
                        self.check(expectation, True)

    def test_diagnostic_canary_must_be_debuggable_and_release_must_not(self):
        debug, release = verify.expectations(env(gradle='true'))
        self.assertEqual(debug, ('debug', 'dev.avery.muon.diagnostic', 'Muon diag', '-canary.42-diagnostic', True))
        self.assertEqual(release, ('release', 'dev.avery.muon', 'Muon', '', False))
        self.check(debug, True)
        self.check(release, False)
        with self.assertRaisesRegex(SystemExit, 'debug: APK must be debuggable'):
            self.check(debug, False)
        with self.assertRaisesRegex(SystemExit, 'release: APK must not be debuggable'):
            self.check(release, True)
        with self.assertRaisesRegex(SystemExit, 'unexpected launcher label'):
            self.check(debug, True, label='Muon β')
        with self.assertRaisesRegex(SystemExit, 'unexpected versionName'):
            self.check(debug, True, version='0.1.0-canary.42')

    def test_diagnostic_and_normal_packages_cannot_be_substituted(self):
        diagnostic = verify.expectations(env(gradle='true'))[0]
        normal = verify.expectations(env(request='false', gradle='false'))[0]
        for expected, other in [(diagnostic, normal), (normal, diagnostic)]:
            variant, package, label, suffix, debuggable = expected
            with self.subTest(package=package), self.assertRaisesRegex(SystemExit, 'unexpected name'):
                verify.check_badging(variant, self.badging(other[1], '0.1.0' + suffix, label, debuggable),
                                     package, label, '42', '0.1.0' + suffix, debuggable)

    def test_gradle_setting_must_match_the_raw_event(self):
        for values in [env(gradle='false'), env(request='false', gradle='true'), env(),
                       env(event='push', ref_name='main', request='', gradle='true'),
                       env(event='push', ref_name='main', request='', gradle='')]:
            with self.subTest(values=values), self.assertRaises(ValueError):
                verify.expectations(values)
        with self.assertRaises(ValueError):
            verify.expectations(env(ref_name='main', gradle='true'))


class WorkflowTest(unittest.TestCase):
    def test_input_is_an_opt_in_boolean_and_triggers_are_unchanged(self):
        self.assertIn('  workflow_dispatch:\n    inputs:\n      diagnostic_debug:\n', WORKFLOW)
        block = WORKFLOW[WORKFLOW.index('      diagnostic_debug:'):WORKFLOW.index('\npermissions:')]
        self.assertIn('type: boolean', block)
        self.assertIn('default: false', block)
        self.assertEqual(WORKFLOW.count('inputs.diagnostic_debug'), 3)
        self.assertNotIn('pull_request', WORKFLOW)
        self.assertIn('permissions:\n  contents: read\n', WORKFLOW)

    def test_selection_precedes_sdk_and_signing_and_adds_no_secrets(self):
        selection = step('Select diagnostic build mode')
        self.assertIn('run: python3 tools/diagnostic_mode.py', selection)
        self.assertIn('MUON_DIAGNOSTIC_REQUEST: ${{ inputs.diagnostic_debug }}', selection)
        self.assertNotIn('secrets.', selection)
        self.assertNotIn('continue-on-error', WORKFLOW)
        self.assertLess(SCOPE.index('run: python3 tools/diagnostic_mode.py'),
                        SCOPE.index('- name: Select version and publication channel'))
        for later in ['uses: actions/setup-java@', 'sdkmanager', 'secrets.', './gradlew']:
            self.assertNotIn(later, SCOPE)
        for name in ('test-lint', 'build-sign', 'build-stable'):
            self.assertIn('    needs: scope\n', JOBS[name])
            self.assertIn('MUON_DIAGNOSTIC_DEBUG: ${{ needs.scope.outputs.diagnostic }}', JOBS[name])
        self.assertEqual(WORKFLOW.count('${{ secrets.'), 5)
        for job in BUILDS:
            self.assertIn('MUON_DIAGNOSTIC_REQUEST: ${{ inputs.diagnostic_debug }}',
                          step('Verify APK signatures and prepare artifacts', job))

    def test_diagnostic_build_has_no_channel_and_publish_job_refuses_it(self):
        version = step('Select version and publication channel')
        self.assertIn('DIAGNOSTIC: ${{ steps.diagnostic.outputs.diagnostic }}', version)
        self.assertEqual('none', select_channel('workflow_dispatch', 'branch', 'gen-5-living-surfaces', 'false', 'true'))
        with self.assertRaises(ValueError):
            select_channel('workflow_dispatch', 'branch', 'gen-5-living-surfaces', 'true', 'true')
        self.assertIn('diagnostic: ${{ steps.diagnostic.outputs.diagnostic }}', SCOPE)
        self.assertIn("needs.scope.outputs.diagnostic == 'false'\n"
                      "      && (needs.scope.outputs.channel == 'canary' || needs.scope.outputs.channel == 'stable')\n",
                      PUBLISH)
        self.assertIn('    permissions:\n      contents: write\n', PUBLISH)

    def test_artifacts_and_build_metadata_identify_the_mode(self):
        self.assertIn("name: app-${{ needs.scope.outputs.diagnostic == 'true' && 'diagnostic' || 'debug' }}"
                      "-${{ github.sha }}", JOBS['build-sign'])
        for job in BUILDS:
            self.assertIn('name: app-release-${{ github.sha }}', job)
        self.assertIn("name: app-${{ needs.scope.outputs.channel == 'canary' && 'debug' || 'release' }}"
                      "-${{ github.sha }}", PUBLISH)
        self.assertNotIn('Mode:', JOBS['build-stable'])
        prepare = step('Verify APK signatures and prepare artifacts', JOBS['build-sign'])
        self.assertIn('Version: %s-canary.%s-diagnostic\\nMode: diagnostic', prepare)
        self.assertIn("printf 'Commit: %s\\nRun: %s\\nVersion: %s-canary.%s\\n'", prepare)
        self.assertIn("printf 'Commit: %s\\nRun: %s\\nVersion: %s\\nSigning: debug key", prepare)
        self.assertEqual(prepare.count('Mode:'), 1)


class GradleTest(unittest.TestCase):
    def test_only_the_debug_build_type_can_be_debuggable(self):
        gradle = (ROOT / 'app/build.gradle.kts').read_text()
        self.assertEqual(gradle.count('MUON_DIAGNOSTIC_DEBUG'), 2)
        self.assertIn('.getOrElse("false")', gradle)
        self.assertIn('"true" -> true\n        "false" -> false\n        else -> throw GradleException', gradle)
        self.assertNotIn('findProperty', gradle)
        self.assertNotIn('gradleProperty', gradle)
        debug = gradle[gradle.index('getByName("debug") {'):gradle.index('getByName("release") {')]
        release = gradle[gradle.index('getByName("release") {'):gradle.index('create("benchmark")')]
        self.assertIn('isDebuggable = diagnosticDebug', debug)
        self.assertIn('isDebuggable = false', release)
        self.assertNotIn('diagnosticDebug', release)
        self.assertEqual(gradle.count('isDebuggable'), 2)
        self.assertEqual(gradle.count('diagnosticDebug'), 5)
        self.assertIn('applicationIdSuffix = if (diagnosticDebug) ".diagnostic" else ".canary"', debug)

    def test_event_logger_attaches_only_in_a_debuggable_app(self):
        source = (ROOT / 'app/src/main/java/dev/avery/muon').glob('*.kt')
        uses = {path.name: text.count('EventLogger(') for path in source
                if 'EventLogger(' in (text := path.read_text())}
        self.assertEqual({'PlaybackService.kt': 1}, uses)
        service = (ROOT / 'app/src/main/java/dev/avery/muon/PlaybackService.kt').read_text()
        self.assertIn('if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) '
                      'player.addAnalyticsListener(EventLogger("MuonPlayer"))', service)




class PackagedManifestIntegrationTest(unittest.TestCase):
    """The merged verifier must keep the export gate in ordinary and diagnostic runs."""

    @staticmethod
    def manifest(package, playback_exported=False):
        return f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{package}">
          <application>
            <activity android:name="dev.avery.muon.MainActivity" android:exported="true" />
            <service android:name="dev.avery.muon.PlaybackService" android:exported="{str(playback_exported).lower()}" />
            <service android:name="dev.avery.muon.MuonDownloadService" android:exported="false" />
            <service android:name="dev.avery.muon.MuonCardDownloadService" android:exported="false" />
          </application>
        </manifest>'''

    def run_verifier(self, diagnostic, playback_exported=False, tag=False, release_cert=None):
        from unittest.mock import patch
        from contextlib import redirect_stdout
        from io import StringIO
        values = env(request='true' if diagnostic else 'false',
                     gradle='true' if diagnostic else 'false', ANDROID_HOME='/sdk')
        if tag:
            values = env(event='push', ref_type='tag', ref_name='v1.2.3', request='', gradle='false',
                         ANDROID_HOME='/sdk')
        expected = {row[0]: row for row in verify.expectations(values)}
        fingerprints = (ROOT / 'docs/signing-certificates.txt').read_text().splitlines()
        manifests = []

        def tool_output(args, **kwargs):
            variant = 'debug' if Path(args[-1]).name == 'app-debug.apk' else 'release'
            _, package, label, suffix, debuggable = expected[variant]
            if Path(args[0]).name == 'apksigner':
                identity = release_cert if variant == 'release' and release_cert else \
                    verify.signing_identity(variant, values)
                cert = next(line.split(': ', 1)[1] for line in fingerprints
                            if line.lower().startswith(identity))
                self.assertIn('--verbose', args)
                return f'Number of signers: 1\nV2 Signer: certificate SHA-256 digest: {cert}\n'
            if Path(args[0]).name == 'aapt':
                return ApkExpectationTest.badging(package, '0.1.0' + suffix, label, debuggable)
            self.assertEqual(args[1:3], ['manifest', 'print'])
            self.assertEqual(Path(args[0]).name, 'apkanalyzer')
            manifests.append(package)
            return self.manifest(package, playback_exported)

        with patch.object(verify.subprocess, 'check_output', side_effect=tool_output), redirect_stdout(StringIO()):
            verify.main(Path('/sdk/build-tools'), values)
        return manifests

    def test_both_build_modes_verify_both_packaged_manifests(self):
        for diagnostic in (False, True):
            with self.subTest(diagnostic=diagnostic):
                self.assertEqual(self.run_verifier(diagnostic),
                                 ['dev.avery.muon.diagnostic' if diagnostic else 'dev.avery.muon.canary',
                                  'dev.avery.muon'])

    def test_release_apk_is_pinned_to_the_debug_key_except_on_stable_tags(self):
        self.assertEqual('debug', verify.signing_identity('release', env(request='false', gradle='false')))
        self.assertEqual('debug', verify.signing_identity('release', env(event='push', ref_name='main', request='')))
        self.assertEqual('release', verify.signing_identity('release', env(event='push', ref_type='tag',
                                                                           ref_name='v1.2.3', request='')))
        self.assertEqual('debug', verify.signing_identity('debug', env(event='push', ref_type='tag',
                                                                       ref_name='v1.2.3', request='')))
        self.run_verifier(False)
        self.run_verifier(True)
        self.run_verifier(False, tag=True)

    def test_debug_signed_release_apk_fails_on_a_stable_tag(self):
        with self.assertRaisesRegex(SystemExit, 'release: unexpected signing certificate'):
            self.run_verifier(False, tag=True, release_cert='debug')

    def test_release_key_fails_outside_a_stable_tag(self):
        for diagnostic in (False, True):
            with self.subTest(diagnostic=diagnostic), \
                    self.assertRaisesRegex(SystemExit, 'release: unexpected signing certificate'):
                self.run_verifier(diagnostic, release_cert='release')

    def test_ordinary_exported_playback_service_fails_the_actual_verifier(self):
        with self.assertRaisesRegex(ValueError, 'Unapproved exported'):
            self.run_verifier(False, playback_exported=True)

    def test_debuggable_diagnostic_does_not_exempt_service_exports(self):
        with self.assertRaisesRegex(ValueError, 'Unapproved exported'):
            self.run_verifier(True, playback_exported=True)


if __name__ == '__main__':
    unittest.main()

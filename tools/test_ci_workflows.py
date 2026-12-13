"""Workflow trigger, permission and pinning rules that are easy to loosen by accident."""
from pathlib import Path
import re
import unittest


ROOT = Path(__file__).resolve().parents[1]
WORKFLOWS = ROOT / '.github/workflows'


def triggers(workflow):
    return workflow.split('\non:\n', 1)[1].split('\npermissions:', 1)[0]


class WorkflowRulesTest(unittest.TestCase):
    def test_every_action_is_pinned_to_a_full_commit_sha(self):
        for path in sorted(WORKFLOWS.glob('*.yml')):
            with self.subTest(workflow=path.name):
                for target in re.findall(r'uses:\s*(\S+)', path.read_text()):
                    self.assertRegex(target, r'^[\w.-]+/[\w./-]+@[0-9a-f]{40}$')

    def test_baseline_profile_is_manual_only(self):
        on = triggers((WORKFLOWS / 'baseline-profile.yml').read_text())
        self.assertIn('workflow_dispatch:', on)
        for event in ('push', 'pull_request', 'schedule', 'workflow_run'):
            self.assertNotRegex(on, rf'(?m)^\s+{event}\w*:')

    def test_dependency_graph_runs_only_on_reviewed_main_without_secrets(self):
        workflow = (WORKFLOWS / 'dependency-graph.yml').read_text()
        on = triggers(workflow)
        self.assertIn('workflow_dispatch:', on)
        self.assertIn('branches: [main]', on)
        self.assertNotIn('pull_request', workflow)
        self.assertNotIn('secrets.', workflow)
        self.assertIn('\npermissions:\n  contents: read\n', workflow)
        job = workflow.split('\njobs:\n', 1)[1]
        self.assertEqual(re.findall(r'(?m)^\s+(\w[\w-]*): write$', job), ['contents'])
        self.assertIn('persist-credentials: false', workflow)

    def test_dependency_graph_matches_reviewed_toolchain_and_guards(self):
        android = (WORKFLOWS / 'android.yml').read_text()
        workflow = (WORKFLOWS / 'dependency-graph.yml').read_text()
        for action in ('actions/checkout', 'actions/setup-java'):
            pin = re.search(rf'uses: ({action}@[0-9a-f]{{40}})', android).group(1)
            self.assertIn(f'uses: {pin}', workflow)
        self.assertIn('verify-signature: true', workflow)
        submit = workflow.index('uses: gradle/actions/dependency-submission@')
        self.assertLess(workflow.index('run: python3 tools/verify_gradle_wrapper.py'), submit)
        self.assertLess(workflow.index('uses: actions/setup-java@'), submit)
        self.assertIn('cache-disabled: true', workflow[submit:])
        self.assertNotIn('./gradlew', workflow)
        self.assertNotIn('continue-on-error', workflow)

    def test_dependabot_groups_monthly_action_updates(self):
        config = (ROOT / '.github/dependabot.yml').read_text()
        self.assertIn('package-ecosystem: github-actions', config)
        self.assertIn('directory: /', config)
        self.assertIn('interval: monthly', config)
        self.assertIn("patterns: ['*']", config)
        self.assertEqual(config.count('package-ecosystem:'), 1)


if __name__ == '__main__':
    unittest.main()

"""tools/restore_github_settings.sh against a fake gh: idempotent writes, nothing written in a dry run."""
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / 'tools/restore_github_settings.sh'
REPO = 'repos/owner/repo'

FAKE_GH = r'''#!/usr/bin/env python3
import json, os, sys
args = sys.argv[2:]
method, path, jq, body, i = 'GET', None, None, None, 0
while i < len(args):
    if args[i] == '-X': method = args[i + 1]; i += 2
    elif args[i] == '--jq': jq = args[i + 1]; i += 2
    elif args[i] == '--input': body = json.loads(sys.stdin.read()); i += 2
    elif args[i].startswith('-'): i += 1
    else: path = args[i]; i += 1
with open(os.environ['FAKE_GH_LOG'], 'a') as log:
    log.write(json.dumps({'method': method, 'path': path, 'body': body}) + '\n')
if method != 'GET':
    sys.exit(0)
state = json.load(open(os.environ['FAKE_GH_STATE']))
key = path.split('?')[0]
if key not in state:
    print('gh: Not Found (HTTP 404)', file=sys.stderr); sys.exit(1)
if jq:
    for item in state[key]: print(f"{item['id']}\t{item['name']}")
else:
    print(json.dumps(state[key]))
'''


class RestoreSettingsTest(unittest.TestCase):
    def run_script(self, state, *args):
        with tempfile.TemporaryDirectory() as temp:
            gh = Path(temp, 'gh')
            gh.write_text(FAKE_GH)
            gh.chmod(0o755)
            Path(temp, 'state.json').write_text(json.dumps(state))
            log = Path(temp, 'log')
            log.touch()
            env = {**os.environ, 'PATH': f'{temp}:{os.environ["PATH"]}', 'FAKE_GH_LOG': str(log),
                   'FAKE_GH_STATE': str(Path(temp, 'state.json'))}
            result = subprocess.run(['bash', str(SCRIPT), *args, 'owner/repo'], env=env,
                                    capture_output=True, text=True)
            self.assertEqual(0, result.returncode, result.stderr)
            return [json.loads(line) for line in log.read_text().splitlines()], result.stdout

    def writes(self, calls):
        return [(c['method'], c['path'].removeprefix(REPO)) for c in calls if c['method'] != 'GET']

    def test_dry_run_only_reads(self):
        calls, out = self.run_script({f'{REPO}/rulesets': []}, '--dry-run')
        self.assertEqual([], self.writes(calls))
        self.assertIn('Dry run: nothing was changed.', out)
        self.assertIn('DRY RUN: POST repos/owner/repo/rulesets', out)

    def test_fresh_repository_creates_everything(self):
        calls, _ = self.run_script({f'{REPO}/rulesets': []})
        self.assertEqual([
            ('PUT', '/actions/permissions'), ('PUT', '/actions/permissions/workflow'),
            ('PUT', '/vulnerability-alerts'), ('PUT', '/automated-security-fixes'),
            ('PUT', '/environments/release'), ('POST', '/environments/release/deployment-branch-policies'),
            ('POST', '/rulesets'), ('POST', '/rulesets'), ('PUT', '/branches/main/protection')],
            self.writes(calls))
        bodies = {c['path'].removeprefix(REPO): c['body'] for c in calls if c['method'] == 'PUT'}
        self.assertTrue(bodies['/actions/permissions']['sha_pinning_required'])
        self.assertEqual('read', bodies['/actions/permissions/workflow']['default_workflow_permissions'])
        self.assertFalse(bodies['/actions/permissions/workflow']['can_approve_pull_request_reviews'])
        self.assertEqual({'protected_branches': False, 'custom_branch_policies': True},
                         bodies['/environments/release']['deployment_branch_policy'])
        rulesets = [c['body'] for c in calls if c['method'] == 'POST' and c['path'].endswith('/rulesets')]
        self.assertEqual(['refs/heads/gen-4-progressive-blur'], rulesets[0]['conditions']['ref_name']['include'])
        checks = rulesets[0]['rules'][1]['parameters']['required_status_checks']
        self.assertEqual(['Build, test and sign', 'Branch direction'], [c['context'] for c in checks])
        self.assertEqual('tag', rulesets[1]['target'])
        self.assertEqual(['deletion', 'update', 'non_fast_forward'], [r['type'] for r in rulesets[1]['rules']])
        main = bodies['/branches/main/protection']['required_status_checks']
        self.assertEqual(['Build, test and sign', 'Branch direction'], [c['context'] for c in main['checks']])

    def test_rerun_updates_in_place_keeps_reviewers_and_removes_other_policies(self):
        state = {
            f'{REPO}/rulesets': [{'id': 7, 'name': 'Protect gen-4-progressive-blur'},
                                 {'id': 9, 'name': 'Protect Stable v* tags'}],
            f'{REPO}/environments/release': {'protection_rules': [
                {'type': 'required_reviewers', 'prevent_self_review': False,
                 'reviewers': [{'type': 'User', 'reviewer': {'id': 42, 'login': 'owner'}}]}]},
            f'{REPO}/environments/release/deployment-branch-policies': {'branch_policies': [
                {'id': 1, 'name': 'v*', 'type': 'tag'}, {'id': 2, 'name': 'main', 'type': 'branch'}]},
        }
        calls, _ = self.run_script(state)
        writes = self.writes(calls)
        self.assertNotIn('POST', [method for method, _ in writes])
        self.assertIn(('PUT', '/rulesets/7'), writes)
        self.assertIn(('PUT', '/rulesets/9'), writes)
        self.assertIn(('DELETE', '/environments/release/deployment-branch-policies/2'), writes)
        self.assertNotIn(('DELETE', '/environments/release/deployment-branch-policies/1'), writes)
        environment = next(c['body'] for c in calls if c['path'] == f'{REPO}/environments/release'
                           and c['method'] == 'PUT')
        self.assertEqual([{'type': 'User', 'id': 42}], environment['reviewers'])

    def test_script_holds_no_credentials_and_fails_fast(self):
        text = SCRIPT.read_text()
        self.assertIn('set -euo pipefail', text)
        self.assertTrue(os.access(SCRIPT, os.X_OK))
        for token in ('ghp_', 'github_pat_', 'GH_TOKEN=', 'GITHUB_TOKEN=', 'Authorization'):
            self.assertNotIn(token, text)


if __name__ == '__main__':
    unittest.main()

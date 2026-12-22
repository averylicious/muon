import unittest

import status


def pr(number, title='fix: something', body='', rollup=(), base='main', head='claude/x', draft=False,
       mergeable='MERGEABLE'):
    return {'number': number, 'title': title, 'body': body, 'statusCheckRollup': list(rollup), 'baseRefName': base,
            'headRefName': head, 'isDraft': draft, 'mergeable': mergeable, 'labels': []}


DATA = {
    'heads': {'main': {'sha': 'a' * 40, 'subject': 'Merge #1', 'date': '2026-12-22T00:00:00Z',
                       'runs': [{'name': 'Android APKs', 'status': 'completed', 'conclusion': 'success'}]}},
    'releases': [{'tagName': '0.4.1-canary.2143', 'isPrerelease': True, 'publishedAt': '2026-12-22T06:00:00Z'},
                 {'tagName': 'v0.4.0', 'isPrerelease': False, 'publishedAt': '2026-12-20T00:00:00Z'}],
    'prs': [pr(924, 'Lab (DO NOT MERGE yet)', head='claude/lab'),
            pr(963, body='Left open for the user\'s review.', head='claude/no-prose'),
            pr(970, rollup=[{'name': 'a', 'conclusion': 'FAILURE'}, {'name': 'b', 'conclusion': 'SUCCESS'}],
               mergeable='CONFLICTING')],
    'issues': [{'number': 83, 'title': 'Measure profiles', 'milestone': {'title': '0.3'}},
               {'number': 961, 'title': 'Tucked tabs', 'milestone': None}],
    'worktrees': 'worktree /w/lab\nHEAD x\nbranch refs/heads/claude/lab\n\n'
                 'worktree /w/old\nHEAD y\nbranch refs/heads/codex/old\n\nworktree /w/gone\nHEAD z\ndetached\n',
}


class RenderTest(unittest.TestCase):
    def setUp(self):
        self.text = status.render(DATA)

    def test_latest_stable_and_canary_even_when_canary_is_newer(self):
        self.assertIn('Stable: v0.4.0', self.text)
        self.assertIn('Canary: 0.4.1-canary.2143', self.text)

    def test_prs_the_user_held_are_flagged(self):
        self.assertIn('#924 Lab (DO NOT MERGE yet)  [main, no checks, LEAVE OPEN]', self.text)
        self.assertIn('#963 fix: something  [main, no checks, LEAVE OPEN]', self.text)
        self.assertIn('#970 fix: something  [main, failing, CONFLICTS]', self.text)

    def test_issues_without_a_milestone_come_last(self):
        self.assertLess(self.text.index('0.3:'), self.text.index('No milestone:'))

    def test_only_worktrees_with_an_open_pr_are_listed(self):
        self.assertIn('claude/lab  /w/lab', self.text)
        self.assertNotIn('/w/old', self.text)
        self.assertIn('2 more with no open PR', self.text)


class ChecksTest(unittest.TestCase):
    def test_one_failure_fails(self):
        self.assertEqual(status.checks([{'name': 'a', 'conclusion': 'SUCCESS'},
                                        {'name': 'b', 'conclusion': 'FAILURE'}]), 'failing')

    def test_a_superseded_cancelled_run_does_not_count(self):
        cancelled = {'workflowName': 'Branch policy', 'name': 'Branch direction', 'conclusion': 'CANCELLED',
                     'startedAt': '2026-12-17T17:21:42Z'}
        rerun = {**cancelled, 'conclusion': 'SUCCESS', 'startedAt': '2026-12-17T17:21:47Z'}
        self.assertEqual(status.checks([rerun, cancelled]), 'passing')
        self.assertEqual(status.checks([cancelled]), 'failing')

    def test_unfinished_check_is_running(self):
        self.assertEqual(status.checks([{'name': 'a', 'conclusion': 'SUCCESS'},
                                        {'name': 'b', 'status': 'IN_PROGRESS', 'conclusion': ''}]),
                         'running')

    def test_skipped_and_neutral_pass(self):
        self.assertEqual(status.checks([{'name': 'a', 'conclusion': 'SKIPPED'}, {'name': 'b', 'conclusion': 'NEUTRAL'},
                                        {'context': 'c', 'state': 'SUCCESS'}]), 'passing')


if __name__ == '__main__':
    unittest.main()

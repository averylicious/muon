"""A Canary goes out only when someone asks for it, and a push never releases one."""
from pathlib import Path
import unittest

from release_channel import TRACKS, select

WORKFLOW = (Path(__file__).resolve().parents[1] / '.github/workflows/android.yml').read_text()


class ReleaseChannelTest(unittest.TestCase):
    def test_a_push_never_releases_a_canary(self):
        for branch in [*TRACKS, 'claude/topic']:
            self.assertEqual('none', select('push', 'branch', branch, '', 'false'))

    def test_a_manual_run_releases_one_only_when_asked(self):
        for branch in TRACKS:
            self.assertEqual('none', select('workflow_dispatch', 'branch', branch, 'false', 'false'))
            self.assertEqual('canary', select('workflow_dispatch', 'branch', branch, 'true', 'false'))

    def test_stable_tags_release_stable(self):
        self.assertEqual('stable', select('push', 'tag', 'v0.4.0', '', 'false'))

    def test_requests_that_cannot_be_met_fail(self):
        for case in [('workflow_dispatch', 'branch', 'claude/topic', 'true', 'false'),
                     ('workflow_dispatch', 'branch', 'gen-5-living-surfaces', 'true', 'true'),
                     ('workflow_dispatch', 'tag', 'v0.4.0', 'true', 'false'),
                     ('push', 'branch', 'main', 'true', 'false'),
                     ('workflow_dispatch', 'branch', 'main', 'yes', 'false'),
                     ('workflow_dispatch', 'branch', 'main', 'true', ''),
                     ('push', 'tag', 'v0.4', '', 'false')]:
            with self.subTest(case=case), self.assertRaises(ValueError):
                select(*case)

    def test_the_workflow_asks_and_never_cuts_a_main_or_release_run_short(self):
        self.assertIn('      publish_canary:\n', WORKFLOW)
        self.assertIn('MUON_PUBLISH_CANARY: ${{ inputs.publish_canary }}', WORKFLOW)
        self.assertIn('channel=$(python3 tools/release_channel.py)', WORKFLOW)
        self.assertIn("group: android-${{ (github.ref == 'refs/heads/main' || inputs.publish_canary) "
                      "&& github.run_id || github.ref }}", WORKFLOW)


if __name__ == '__main__':
    unittest.main()

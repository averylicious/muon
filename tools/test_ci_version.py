"""The versionName CI builds use, from release-please's state (#829)."""
import unittest

from next_version import build_version


class BuildVersionTest(unittest.TestCase):
    def test_a_stable_tag_builds_as_itself_when_the_release_pr_has_merged(self):
        self.assertEqual(build_version('tag', 'v0.4.0', '0.4.0\n', released_tagged=True), '0.4.0')

    def test_a_stable_tag_ahead_of_version_txt_is_refused(self):
        with self.assertRaisesRegex(ValueError, 'merge the release PR'):
            build_version('tag', 'v0.4.0', '0.3.0', released_tagged=True)

    def test_a_malformed_tag_is_refused(self):
        with self.assertRaisesRegex(ValueError, 'vMAJOR.MINOR.PATCH'):
            build_version('tag', 'v0.4', '0.4.0', released_tagged=False)

    def test_canary_follows_the_open_release_pr(self):
        self.assertEqual(build_version('branch', 'main', '0.3.0', True, pending='0.4.0\n'), '0.4.0')

    def test_without_a_release_pr_canary_names_the_next_patch(self):
        self.assertEqual(build_version('branch', 'main', '0.3.0', True), '0.3.1')
        # A stale or unreadable release branch is ignored rather than going backwards.
        self.assertEqual(build_version('branch', 'main', '0.3.0', True, pending='0.2.0'), '0.3.1')
        self.assertEqual(build_version('branch', 'main', '0.3.0', True, pending='not a version'), '0.3.1')

    def test_a_merged_but_untagged_release_is_what_canary_leads_up_to(self):
        self.assertEqual(build_version('branch', 'main', '0.4.0', False, pending='0.4.1'), '0.4.0')

    def test_version_txt_must_be_a_version(self):
        with self.assertRaises(ValueError):
            build_version('branch', 'main', '', True)

    def test_comparison_is_numeric_not_textual(self):
        self.assertEqual(build_version('branch', 'main', '0.9.0', True, pending='0.10.0'), '0.10.0')


if __name__ == '__main__':
    unittest.main()

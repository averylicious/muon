import unittest
from pathlib import Path

import check_pr_body


TEMPLATE = Path(__file__).resolve().parent.parent / '.github' / 'pull_request_template.md'
WHO = '- Implementation: Claude Opus 5.6; Claude Code in T3 Code\n'


class PrBodyTest(unittest.TestCase):
    def test_reviews_that_happened_pass(self):
        for review in ('Self-review by Claude Opus 5.6: read the full diff; fixed `forget` leaving the phone muted.',
                       'Subagent review by Gemini 4 Neon: two findings, both fixed.',
                       'Independent review by the user: tested on the Pixel, approved.'):
            with self.subTest(review):
                self.assertEqual(check_pr_body.problems(f'{WHO}- Review: {review}\r\n'), [])

    def test_several_reviews_can_be_listed(self):
        body = WHO + '- Review: Self-review by Opus: read the diff.\n- Review: Independent review by Astra: approved.\n'
        self.assertEqual(check_pr_body.problems(body), [])

    def test_a_review_that_has_not_happened_fails(self):
        for review in ('Pending user-requested Astra review.', 'Pending parent audit', 'Self-review by Opus:', 'LGTM'):
            with self.subTest(review):
                self.assertIn('Self-review by <model>', ' '.join(check_pr_body.problems(f'{WHO}- Review: {review}\n')))

    def test_the_untouched_template_fails_on_both_fields(self):
        self.assertEqual(len(check_pr_body.problems(TEMPLATE.read_text())), 2)


if __name__ == '__main__':
    unittest.main()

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

    def test_many_new_guards_need_a_case_that_was_seen(self):
        diff = ('diff --git a/app/src/main/java/A.kt b/app/src/main/java/A.kt\n+++ b/app/src/main/java/A.kt\n'
                '+        } catch (failure: Throwable) { quarantined = true; throw failure }\n'
                '+    check(!quarantined) { "Close is uncertain" }\n+    val songs = saved.checked()\n'
                'diff --git a/app/src/test/java/B.kt b/app/src/test/java/B.kt\n+    throw AssertionError()\n')
        guards = check_pr_body.added_guards(diff)
        self.assertEqual(guards, 3)
        body = WHO + '- Review: Self-review by Opus: read the diff.\n'
        self.assertEqual(check_pr_body.problems(body, guards - 1), [])
        self.assertIn('gains 3 guards', ' '.join(check_pr_body.problems(body, guards)))
        self.assertIn('gains 3 guards', ' '.join(check_pr_body.problems(body + '- New guards: a close could fail\n', guards)))
        self.assertEqual(check_pr_body.problems(
            body + '- New guards: every song failed after Tauon closed mid-save, seen on the POCO\n', guards), [])

    def test_moving_or_removing_guards_adds_none(self):
        diff = ('diff --git a/app/src/main/java/A.kt b/app/src/main/java/A.kt\n'
                '-    require(count > 0)\n-    throw failure\n+    require(count > 0)\n')
        self.assertEqual(check_pr_body.added_guards(diff), -1)

    def test_a_new_look_says_where_else_it_belongs_and_how_it_is_sideways(self):
        switch = ('diff --git a/app/src/main/java/A.kt b/app/src/main/java/A.kt\n+++ b/app/src/main/java/A.kt\n'
                  + '+    Icon(download, Modifier.size(20.dp))\n' * check_pr_body.MUCH_DRAWN)
        drawn = check_pr_body.drawn_lines(switch)
        self.assertEqual(drawn, check_pr_body.MUCH_DRAWN)
        body = WHO + '- Review: Self-review by Opus: read the diff.\n'
        self.assertEqual(check_pr_body.problems(body, drawn=drawn - 1), [])
        for missing in ('', '- Elsewhere: nowhere\n', '- Elsewhere: <!-- other screens; sideways -->\n'):
            with self.subTest(missing):
                self.assertIn('the same kind of piece', ' '.join(check_pr_body.problems(body + missing, drawn=drawn)))
        self.assertEqual(check_pr_body.problems(
            body + '- Elsewhere: the shuffle button under it has the same size; sideways: both in one column\n', drawn=drawn), [])

    def test_code_that_draws_nothing_needs_no_such_line(self):
        diff = ('diff --git a/app/src/main/java/A.kt b/app/src/main/java/A.kt\n' + '+    val songs = saved.checked()\n' * 40
                + '-    Icon(download, Modifier.size(20.dp))\n' * 40
                + 'diff --git a/app/src/test/java/B.kt b/app/src/test/java/B.kt\n' + '+    Text("Hi", Modifier.padding(4.dp))\n' * 40)
        self.assertEqual(check_pr_body.drawn_lines(diff), 0)


if __name__ == '__main__':
    unittest.main()

"""Checks that a PR description says who wrote the change and who reviewed it, why it adds guards, and where else a new
look belongs.

  gh pr view <n> --json body --jq .body | python3 tools/check_pr_body.py [the PR's diff as a file]

CI passes the description in PR_BODY and the source branch in PR_SOURCE.
"""
import os
from pathlib import Path
import re
import sys


COMMENT = re.compile(r'<!--.*?-->', re.DOTALL)
FIELD = re.compile(r'^[-*] (Implementation|Review|New guards|Elsewhere):[ \t]*(.*)$', re.MULTILINE)
REVIEW = re.compile(r'(?:Self-review|Subagent review|Independent review) by [^:\n]+: \S')
FORMS = ('"Self-review by <model>: <what it read and found>", "Subagent review by <model>: <result>" or '
         '"Independent review by <the user or another session\'s model>: <result>"')
GUARD = re.compile(r'\bcatch\s*\(|\bthrow\b|\b(?:require|check)(?:NotNull)?\s*\(|\bconst val \w*(?:MAX|LIMIT|BUDGET)')
SEEN = re.compile(r'\S.*\bseen (?:in|on|by) \S')
# Fewer are part of ordinary code; about one PR in fifteen adds this many.
MANY_GUARDS = 3
DRAWN = re.compile(r'\.dp\b|@Composable|\bModifier\b|Shape\b|\bmotion[A-Z]|\b(?:Icon|Text)\(')
# A look that changes in fewer places is a repair.
MUCH_DRAWN = 10


def app_lines(diff):
    in_app = False
    for line in diff.splitlines():
        if line.startswith('diff --git '):
            in_app = ' b/app/src/main/' in line and line.endswith('.kt')
        elif in_app and line[:1] in ('+', '-') and not line.startswith(('+++', '---')):
            yield line


def added_guards(diff):
    """Guards the app gains, less those it loses."""
    return sum(len(GUARD.findall(line)) * (1 if line[0] == '+' else -1) for line in app_lines(diff))


def drawn_lines(diff):
    return sum(line[0] == '+' and bool(DRAWN.search(line)) for line in app_lines(diff))


def problems(body, guards=0, drawn=0):
    fields = {'Implementation': [], 'Review': [], 'New guards': [], 'Elsewhere': []}
    for name, value in FIELD.findall(COMMENT.sub('', body.replace('\r\n', '\n'))):
        fields[name].append(value.strip())
    found = []
    if not any(fields['Implementation']):
        found.append('Fill in "- Implementation:" with the model, the tool or client, and the effort if known.')
    if not any(fields['Review']):
        found.append(f'Fill in "- Review:" with a review that happened: {FORMS}.')
    found += [f'"- Review: {value}" does not say who reviewed and what they found. Use {FORMS}.'
              for value in fields['Review'] if value and not REVIEW.match(value)]
    if guards >= MANY_GUARDS and not any(SEEN.search(value) for value in fields['New guards']):
        found.append(f'The app gains {guards} guards (catch, throw, require, check or a limit). Delete those without a '
                     'real case, or add "- New guards: <what went wrong without them>, seen in <issue, test, phone or '
                     'library source>".')
    if drawn >= MUCH_DRAWN and not any('sideways' in value.lower() for value in fields['Elsewhere']):
        found.append('This changes how the app looks. Find the other screens with the same kind of piece, bring them along, and add '
                     '"- Elsewhere: <those screens, and what each got or why it stays>; sideways: <what you saw there>". '
                     'If nothing looks different, say that, sideways too.')
    return found


def main():
    if os.environ.get('PR_SOURCE', '').startswith('release-please--'):
        print('Release PR: its description is generated.')
        return 0
    body = os.environ['PR_BODY'] if 'PR_BODY' in os.environ else sys.stdin.read()
    diff = Path(sys.argv[1]).read_text(errors='replace') if len(sys.argv) > 1 else ''
    found = problems(body, added_guards(diff), drawn_lines(diff))
    print('\n'.join(found) or 'The description names its author and reviewer.')
    return 1 if found else 0


if __name__ == '__main__':
    sys.exit(main())

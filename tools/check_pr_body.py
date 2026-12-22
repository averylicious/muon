"""Checks that a PR description says who wrote the change and who reviewed it.

  gh pr view <n> --json body --jq .body | python3 tools/check_pr_body.py

CI passes the description in PR_BODY and the source branch in PR_SOURCE.
"""
import os
import re
import sys


COMMENT = re.compile(r'<!--.*?-->', re.DOTALL)
FIELD = re.compile(r'^[-*] (Implementation|Review):[ \t]*(.*)$', re.MULTILINE)
REVIEW = re.compile(r'(?:Self-review|Subagent review|Independent review) by [^:\n]+: \S')
FORMS = ('"Self-review by <model>: <what it read and found>", "Subagent review by <model>: <result>" or '
         '"Independent review by <the user or another session\'s model>: <result>"')


def problems(body):
    fields = {'Implementation': [], 'Review': []}
    for name, value in FIELD.findall(COMMENT.sub('', body.replace('\r\n', '\n'))):
        fields[name].append(value.strip())
    found = []
    if not any(fields['Implementation']):
        found.append('Fill in "- Implementation:" with the model, the tool or client, and the effort if known.')
    if not any(fields['Review']):
        found.append(f'Fill in "- Review:" with a review that happened: {FORMS}.')
    found += [f'"- Review: {value}" does not say who reviewed and what they found. Use {FORMS}.'
              for value in fields['Review'] if value and not REVIEW.match(value)]
    return found


def main():
    if os.environ.get('PR_SOURCE', '').startswith('release-please--'):
        print('Release PR: its description is generated.')
        return 0
    body = os.environ['PR_BODY'] if 'PR_BODY' in os.environ else sys.stdin.read()
    found = problems(body)
    print('\n'.join(found) or 'The description names its author and reviewer.')
    return 1 if found else 0


if __name__ == '__main__':
    sys.exit(main())

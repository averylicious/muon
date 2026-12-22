"""Where Muon stands right now, read live from GitHub and the local worktrees.

  python3 tools/status.py

Prints branch heads with their CI, the latest Stable and Canary, open PRs with their checks, open issues by
milestone, and this machine's worktrees. Nothing is stored: run it again for a fresh view.
"""
import json
import re
import subprocess
import sys


REPO = 'averylicious/muon'
TRACKS = ('main', 'gen-5-living-surfaces')
HOLD = re.compile(r'do not merge|leave (?:it |this (?:pr )?)?open|left open', re.IGNORECASE)


def gh(*args):
    return json.loads(subprocess.check_output(['gh', *args], text=True))


def collect():
    heads = {}
    for branch in TRACKS:
        commit = gh('api', f'repos/{REPO}/branches/{branch}')['commit']
        runs = gh('api', f'repos/{REPO}/actions/runs?head_sha={commit["sha"]}')['workflow_runs']
        heads[branch] = {
            'sha': commit['sha'],
            'subject': commit['commit']['message'].splitlines()[0],
            'date': commit['commit']['committer']['date'],
            'runs': [{'name': run['name'], 'status': run['status'], 'conclusion': run['conclusion']} for run in runs],
        }
    worktrees = subprocess.run(['git', 'worktree', 'list', '--porcelain'], capture_output=True, text=True).stdout
    return {
        'heads': heads,
        'releases': gh('release', 'list', '-R', REPO, '--limit', '30',
                       '--json', 'tagName,isPrerelease,publishedAt'),
        'prs': gh('pr', 'list', '-R', REPO, '--state', 'open', '--limit', '50',
                  '--json', 'number,title,baseRefName,headRefName,isDraft,mergeable,statusCheckRollup,body,labels'),
        'issues': gh('issue', 'list', '-R', REPO, '--state', 'open', '--limit', '300',
                     '--json', 'number,title,milestone'),
        'worktrees': worktrees,
    }


def checks(rollup):
    """One word for a PR's checks: passing, failing, running or none. A rerun replaces the run before it."""
    latest = {}
    for check in sorted(rollup, key=lambda check: check.get('startedAt') or ''):
        latest[check.get('workflowName'), check.get('name') or check.get('context')] = check
    states = [(check.get('conclusion') or check.get('state') or check.get('status') or '').upper() for check in latest.values()]
    if not states:
        return 'no checks'
    if any(state in ('FAILURE', 'ERROR', 'CANCELLED', 'TIMED_OUT', 'ACTION_REQUIRED') for state in states):
        return 'failing'
    if any(state in ('', 'PENDING', 'QUEUED', 'IN_PROGRESS', 'EXPECTED') for state in states):
        return 'running'
    return 'passing'


def run_summary(runs):
    if not runs:
        return 'no CI run'
    return ', '.join(f'{run["name"]} {run["conclusion"] or run["status"]}' for run in runs)


def worktree_lines(porcelain, open_branches):
    """Worktrees whose branch has an open PR; the rest are only counted, since old sessions leave many."""
    shown, others, path = [], 0, None
    for line in porcelain.splitlines():
        if line.startswith('worktree '):
            path = line.split(' ', 1)[1]
        elif line.startswith('branch '):
            branch = line.split('refs/heads/', 1)[1]
            if branch in open_branches:
                shown.append(f'  {branch}  {path}')
            else:
                others += 1
        elif line == 'detached':
            others += 1
    if others:
        shown.append(f'  {others} more with no open PR (`git worktree list`)')
    return shown


def render(data):
    out = ['## Tracks']
    for branch, head in data['heads'].items():
        out.append(f'  {branch}: {head["sha"][:8]} {head["date"][:10]} "{head["subject"]}"')
        out.append(f'    CI: {run_summary(head["runs"])}')

    out.append('## Releases')
    stable = next((r for r in data['releases'] if not r['isPrerelease']), None)
    canary = next((r for r in data['releases'] if r['isPrerelease']), None)
    for label, release in (('Stable', stable), ('Canary', canary)):
        out.append(f'  {label}: {release["tagName"]} ({release["publishedAt"][:10]})' if release else f'  {label}: none')

    out.append(f'## Open PRs ({len(data["prs"])})')
    for pr in sorted(data['prs'], key=lambda pr: pr['number']):
        notes = [pr['baseRefName'], checks(pr['statusCheckRollup'] or [])]
        if pr.get('mergeable') == 'CONFLICTING':
            notes.append('CONFLICTS')
        if pr['isDraft']:
            notes.append('draft')
        held = HOLD.search(pr['title']) or HOLD.search(pr['body'] or '') or any(
            HOLD.search(label['name']) for label in pr['labels'])
        if held:
            notes.append('LEAVE OPEN')
        out.append(f'  #{pr["number"]} {pr["title"]}  [{", ".join(notes)}]')

    out.append(f'## Open issues ({len(data["issues"])})')
    groups = {}
    for issue in data['issues']:
        groups.setdefault((issue['milestone'] or {}).get('title') or 'No milestone', []).append(issue)
    for milestone in sorted(groups, key=lambda name: (name == 'No milestone', name)):
        out.append(f'  {milestone}:')
        for issue in sorted(groups[milestone], key=lambda issue: issue['number']):
            out.append(f'    #{issue["number"]} {issue["title"]}')

    out.append('## Worktrees here')
    out.extend(worktree_lines(data['worktrees'], {pr['headRefName'] for pr in data['prs']}) or ['  none'])
    return '\n'.join(out)


def main():
    try:
        print(render(collect()))
    except (subprocess.CalledProcessError, FileNotFoundError) as error:
        print(f'status: could not read GitHub ({error}); is `gh auth status` logged in?', file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())

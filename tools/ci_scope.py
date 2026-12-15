"""Conservative, dependency-free selection of documentation-only push checks."""
import json
import os
from pathlib import Path, PurePosixPath
import re
import subprocess


ROOT_DOCS = {'README.md', 'AGENTS.md', 'CLAUDE.md', 'CHANGELOG.md', 'CONTRIBUTING.md', 'LICENSE'}
DOC_SUFFIXES = {'.md', '.txt', '.png', '.jpg', '.jpeg', '.svg', '.webp', '.gif', '.pdf'}
SHA = re.compile(r'[0-9a-f]{40}')
CANARY = re.compile(r'\d+\.\d+\.\d+-canary\.(\d+)')
# A verification input: never counts as prose, even under docs/. Add future ones here.
SIGNING_CERTIFICATES = 'docs/signing-certificates.txt'


def is_documentation(path):
    if path == SIGNING_CERTIFICATES:
        return False
    p = PurePosixPath(path)
    return (path in ROOT_DOCS or path == '.github/pull_request_template.md'
            or (p.parts[0] == 'docs' and p.suffix.lower() in DOC_SUFFIXES))


def git(*args):
    return subprocess.check_output(['git', *args], stderr=subprocess.PIPE)


def changed_paths(base, head):
    # No rename detection: moving app code into docs must still count as code deletion.
    return set(git('diff', '--name-only', '--no-renames', '-z', base, head, '--')
               .decode('utf-8').rstrip('\0').split('\0')) - {''}


def published_canaries():
    """Map complete published Canary tags to the immutable commit recorded by our publisher."""
    repo = os.environ.get('GITHUB_REPOSITORY', '')
    if not re.fullmatch(r'[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+', repo):
        raise ValueError('Unknown repository for publication lookup')
    pages = json.loads(subprocess.check_output(
        ['gh', 'api', '--paginate', '--slurp', f'repos/{repo}/releases?per_page=100'],
        stderr=subprocess.PIPE, text=True, timeout=30))
    if not isinstance(pages, list) or any(not isinstance(page, list) for page in pages):
        raise ValueError('Invalid release-list response')
    published = {}
    for page in pages:
        for release in page:
            if not isinstance(release, dict):
                raise ValueError('Invalid release entry')
            tag = release.get('tag_name')
            target = release.get('target_commitish')
            if (not isinstance(tag, str) or not CANARY.fullmatch(tag)
                    or not isinstance(target, str) or not SHA.fullmatch(target)
                    or release.get('draft') is not False
                    or release.get('prerelease') is not True
                    or not release.get('published_at')):
                continue
            assets = release.get('assets')
            if not isinstance(assets, list):
                continue
            uploaded = {asset['name'] for asset in assets if isinstance(asset, dict)
                        and isinstance(asset.get('name'), str) and asset.get('state') == 'uploaded'
                        and type(asset.get('size')) is int and asset['size'] > 0}
            current_assets = {f'muon-{tag}-universal-debug.apk', 'SHA256SUMS'}
            legacy_assets = {f'muon-canary-{tag}.apk', 'SHA256SUMS', 'BUILD.txt'}
            if current_assets <= uploaded or legacy_assets <= uploaded:
                published[tag] = target
    return published


def last_canary(head):
    """Newest reachable tag with a complete published release at the same commit, or None."""
    tags = git('tag', '--merged', head, '--list', '*-canary.*').decode('utf-8').split()
    published = published_canaries()
    numbered = []
    for tag in tags:
        match = CANARY.fullmatch(tag)
        if (match and tag in published
                and git('rev-parse', tag + '^{commit}').decode().strip() == published[tag]):
            numbered.append((int(match.group(1)), tag))
    return max(numbered)[1] if numbered else None


def classify(event_name, ref, head, event):
    """Return (build_apks, reason, changed paths). Unknown history builds, never skips."""
    if event_name != 'push' or not ref.startswith('refs/heads/'):
        return True, 'Manual, tag or non-branch event: full build.', set()
    if event.get('deleted'):
        return False, 'Deleted branch: no APK build required.', set()
    if not SHA.fullmatch(head):
        return True, 'Unknown head commit: full build.', set()
    try:
        paths = set()
        before = event.get('before', '')
        if before and before != '0' * 40:
            if not SHA.fullmatch(before):
                raise ValueError('Invalid before SHA')
            paths.update(changed_paths(before, head))
        elif ref == 'refs/heads/main':
            raise ValueError('No previous main commit')
        if ref == 'refs/heads/main':
            # A newer push cancels a main run still in progress, so app work merged just before a
            # docs-only merge would never reach a Canary. Compare with the last Canary published too.
            tag = last_canary(head)
            if tag is None:
                raise ValueError('No reachable Canary publication baseline')
            paths.update(changed_paths(tag, head))
        if ref != 'refs/heads/main':
            # Include all unmerged feature work even when the last push only edits docs.
            main = git('rev-parse', 'refs/remotes/origin/main').decode().strip()
            base = git('merge-base', head, main).decode().strip()
            branch_paths = changed_paths(base, head)
            paths.update(branch_paths)
            if (paths and any(not is_documentation(p) for p in paths)
                    and branch_paths and all(is_documentation(p) for p in branch_paths)
                    and base == main and before and before != '0' * 40):
                # A docs branch can inherit already-built app changes when it merges main.
                # Do not erase the push comparison for force pushes or previous feature work.
                git('merge-base', '--is-ancestor', before, head)
                previous_base = git('merge-base', before, main).decode().strip()
                previous_paths = changed_paths(previous_base, before)
                if all(is_documentation(p) for p in previous_paths):
                    tag = last_canary(base)
                    if tag is not None and all(is_documentation(p)
                                               for p in changed_paths(tag, base)):
                        return False, ('Only documentation branch changes; inherited main '
                                       'code already published in a verified Canary.'), {
                                           p for p in paths if is_documentation(p)}
        if paths and all(is_documentation(p) for p in paths):
            return False, 'Only documentation paths changed.', paths
        return True, 'Code/build/unknown paths or empty comparison: full build.', paths
    except (subprocess.SubprocessError, UnicodeError, ValueError, OSError):
        return True, 'Comparison or publication evidence unavailable: full build.', set()


def check_documents(paths):
    """Cheap checks for changed prose, without Java, SDKs or third-party packages."""
    for name in sorted(paths):
        path = Path(name)
        if path.suffix.lower() not in {'.md', '.txt'} or not path.is_file():
            continue
        text = path.read_text(encoding='utf-8')
        if '\0' in text or re.search(r'^(?:<{7}|>{7})(?: |$)', text, re.MULTILINE):
            raise ValueError(f'Invalid text or unresolved merge marker: {name}')
        # GitHub-style backtick and tilde fences; closing fences may be longer.
        fence = None
        for line in text.splitlines():
            match = re.match(r'^ {0,3}(`{3,}|~{3,})(.*)$', line)
            if not match:
                continue
            marks, rest = match.groups()
            if fence is None:
                fence = marks
            elif marks[0] == fence[0] and len(marks) >= len(fence) and not rest.strip():
                fence = None
        if fence:
            raise ValueError(f'Unclosed Markdown fence: {name}')


def main():
    event = json.loads(Path(os.environ['GITHUB_EVENT_PATH']).read_text())
    build, reason, paths = classify(os.environ['GITHUB_EVENT_NAME'],
                                    os.environ['GITHUB_REF'], os.environ['GITHUB_SHA'], event)
    print(reason)
    check_documents(p for p in paths if is_documentation(p))
    with open(os.environ['GITHUB_OUTPUT'], 'a') as output:
        output.write(f'build_apks={str(build).lower()}\n')
    with open(os.environ['GITHUB_STEP_SUMMARY'], 'a') as summary:
        summary.write(f'## CI scope\n\n{reason}\n\n')
        summary.write('Full signed Android build selected.\n' if build else
                      'Documentation checks passed. No SDK, signing secrets, APK artifacts or release for this run.\n')


if __name__ == '__main__':
    main()

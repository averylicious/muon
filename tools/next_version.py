#!/usr/bin/env python3
"""Prints the versionName a CI build uses, from release-please's state (#829).

A Stable tag builds as its own version, which must match version.txt: tag only after the release PR
has merged. Every other build is named after the release it leads up to:
  - version.txt itself while its tag does not exist yet (the release PR merged, Stable not tagged);
  - otherwise the version release-please's open release PR proposes, when that is newer;
  - otherwise the next patch, the smallest release that can follow.
Canary appends -canary.<run> in Gradle; versionCode stays the run number, so updates never depend on this.
"""
import argparse
import re
import sys

SEMVER = re.compile(r'(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)')


def parse(text):
    match = SEMVER.fullmatch((text or '').strip())
    return tuple(int(part) for part in match.groups()) if match else None


def build_version(ref_type, ref_name, released, released_tagged, pending=''):
    current = parse(released)
    if current is None:
        raise ValueError(f'version.txt must be MAJOR.MINOR.PATCH, not {released!r}')
    if ref_type == 'tag':
        tagged = parse(ref_name[1:]) if ref_name.startswith('v') else None
        if tagged is None:
            raise ValueError('Stable tags must be vMAJOR.MINOR.PATCH')
        if tagged != current:
            raise ValueError(f'{ref_name} does not match version.txt ({released.strip()}): '
                             'merge the release PR before tagging')
        return '.'.join(map(str, tagged))
    if not released_tagged:
        return '.'.join(map(str, current))
    proposed = parse(pending)
    if proposed is not None and proposed > current:
        return '.'.join(map(str, proposed))
    return f'{current[0]}.{current[1]}.{current[2] + 1}'


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--ref-type', required=True)
    parser.add_argument('--ref-name', required=True)
    parser.add_argument('--released', required=True, help="version.txt's contents")
    parser.add_argument('--released-tagged', required=True, choices=['true', 'false'])
    parser.add_argument('--pending', default='', help="the open release PR's version.txt, if any")
    args = parser.parse_args()
    try:
        print(build_version(args.ref_type, args.ref_name, args.released, args.released_tagged == 'true', args.pending))
    except ValueError as error:
        sys.exit(str(error))


if __name__ == '__main__':
    main()

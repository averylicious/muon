#!/usr/bin/env python3
"""Prints the channel a run releases to: stable, canary or none.

A Stable tag releases Stable. A Canary is released only by a manual run that asks for one, from a branch in TRACKS;
every other build stays an Actions artifact. A request that cannot be met fails the run before any signing job starts.
"""
import os
import re

# Branches a Canary may come from, and what its release title calls them.
TRACKS = {'main': 'main', 'gen-5-living-surfaces': 'Gen 5'}
STABLE_TAG = re.compile(r'v(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)')


def select(event, ref_type, ref_name, publish_canary, diagnostic):
    if publish_canary not in ('', 'true', 'false') or (event == 'push' and publish_canary):
        raise ValueError(f'publish_canary must be true or false from a manual run, not {publish_canary!r}')
    if diagnostic not in ('true', 'false'):
        raise ValueError(f'Unexpected diagnostic selection: {diagnostic!r}')
    asked = publish_canary == 'true'
    if ref_type == 'tag':
        if asked:
            raise ValueError('A Canary is released from a branch, not a tag')
        if not STABLE_TAG.fullmatch(ref_name):
            raise ValueError('Stable tags must be vMAJOR.MINOR.PATCH')
        return 'stable'
    if not asked:
        return 'none'
    if diagnostic == 'true':
        raise ValueError('A diagnostic build is never released')
    if ref_name not in TRACKS:
        raise ValueError(f'A Canary is released from {" or ".join(TRACKS)}, not {ref_name!r}')
    return 'canary'


if __name__ == '__main__':
    try:
        print(select(os.environ['GITHUB_EVENT_NAME'], os.environ['GITHUB_REF_TYPE'], os.environ['GITHUB_REF_NAME'],
                     os.environ.get('MUON_PUBLISH_CANARY', ''), os.environ['DIAGNOSTIC']))
    except (ValueError, KeyError) as error:
        raise SystemExit(f'Release channel selection failed: {error}')

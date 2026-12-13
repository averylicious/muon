#!/usr/bin/env python3
"""Pass the required "Build, test and sign" check only when every job this run needed succeeded."""
import os


def required(build_apks, channel):
    """The result each upstream job must have; anything unexpected fails closed."""
    if build_apks == 'false':
        return {'test-lint': 'skipped', 'build-sign': 'skipped', 'build-stable': 'skipped'}
    if build_apks != 'true' or channel not in ('canary', 'stable', 'none'):
        raise ValueError(f'unexpected scope outputs: build_apks={build_apks!r}, channel={channel!r}')
    stable = channel == 'stable'
    return {'test-lint': 'success',
            'build-sign': 'skipped' if stable else 'success',
            'build-stable': 'success' if stable else 'skipped'}


def failures(results, build_apks, channel):
    if results['scope'] != 'success':
        return [f"scope: {results['scope'] or 'missing'}"]
    try:
        expected = required(build_apks, channel)
    except ValueError as error:
        return [str(error)]
    return [f'{job}: {results[job] or "missing"}, expected {result}'
            for job, result in expected.items() if results[job] != result]


def main(env=os.environ):
    results = {'scope': env.get('SCOPE_RESULT', ''), 'test-lint': env.get('TEST_LINT_RESULT', ''),
               'build-sign': env.get('BUILD_SIGN_RESULT', ''), 'build-stable': env.get('BUILD_STABLE_RESULT', '')}
    problems = failures(results, env.get('BUILD_APKS', ''), env.get('CHANNEL', ''))
    for job, result in results.items():
        print(f'{job}: {result}')
    if problems:
        raise SystemExit('Build, test and sign failed:\n' + '\n'.join(problems))
    print('Every job this run needed succeeded.')


if __name__ == '__main__':
    main()

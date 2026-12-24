#!/usr/bin/env python3
"""Run a Gradle command, and run it again only when it failed to download something.

    python3 tools/gradle_retry.py ./gradlew --no-daemon :app:assembleDebug
"""
import re
import subprocess
import sys
import time

MISSING_PLUGIN = 'could not resolve plugin artifact'
# Gradle doesn't retry these by itself.
DOWNLOAD_FAILURES = (
    MISSING_PLUGIN,
    'Could not download ',
    'Could not GET ',
    'Could not HEAD ',
)
WAITS = (15, 45)
ANSWER = re.compile(r'^(?:Failed to get resource|Resource missing).*\[HTTP.*$', re.MULTILINE)


def failed_to_download(output):
    return any(message in output for message in DOWNLOAD_FAILURES)


def run(command):
    """Shows the output as it comes, and returns it with the exit code."""
    lines = []
    with subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors='replace') as process:
        for line in process.stdout:
            print(line, end='', flush=True)
            lines.append(line)
    return process.returncode, ''.join(lines)


def run_quietly(command):
    done = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors='replace')
    return done.returncode, done.stdout


def repository_answers(gradle, runner=run_quietly):
    """What each repository said. Gradle calls a plugin "not found" for a 403 or 429 too, and names the code only with --info."""
    _, output = runner([gradle, '--no-daemon', '--console=plain', '--info', 'help'])
    return list(dict.fromkeys(ANSWER.findall(output)))


def run_with_retries(command, runner=run, sleep=time.sleep, answers=repository_answers):
    code, output = runner(command)
    for attempt, wait in enumerate(WAITS):
        if code == 0 or not failed_to_download(output):
            return code
        if attempt == 0 and MISSING_PLUGIN in output:
            for answer in answers(command[0]):
                print(f'::warning::{answer}', flush=True)
        print(f'::warning::A download failed. Trying again in {wait} seconds.', flush=True)
        sleep(wait)
        code, output = runner(command)
    return code


if __name__ == '__main__':
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    sys.exit(run_with_retries(sys.argv[1:]))

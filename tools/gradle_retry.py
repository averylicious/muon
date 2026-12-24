#!/usr/bin/env python3
"""Run a Gradle command, and run it again only when it failed to download something.

    python3 tools/gradle_retry.py ./gradlew --no-daemon :app:assembleDebug
"""
import subprocess
import sys
import time

# Repositories now and then answer "not found" for a plugin that is there. Gradle doesn't retry that by itself.
DOWNLOAD_FAILURES = (
    'could not resolve plugin artifact',
    'Could not download ',
    'Could not GET ',
    'Could not HEAD ',
)
WAITS = (15, 45)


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


def run_with_retries(command, runner=run, sleep=time.sleep):
    code, output = runner(command)
    for wait in WAITS:
        if code == 0 or not failed_to_download(output):
            return code
        print(f'::warning::A download failed. Trying again in {wait} seconds.', flush=True)
        sleep(wait)
        code, output = runner(command)
    return code


if __name__ == '__main__':
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    sys.exit(run_with_retries(sys.argv[1:]))

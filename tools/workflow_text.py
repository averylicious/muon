"""Split workflow text into jobs and steps for the CI tests, without a YAML dependency."""
import re


def jobs(workflow):
    body = workflow.split('\njobs:\n', 1)[1]
    parts = re.split(r'(?m)^  ([\w-]+):\n', body)
    return dict(zip(parts[1::2], parts[2::2]))


def steps(job):
    return job.split('      - name: ')[1:]


def step(job, name):
    return next(block for block in steps(job) if block.startswith(name + '\n'))


def app_tasks(text):
    return set(re.findall(r'(?<!\S):app:\w+', text))


def gradle_jobs(root=None):
    """(workflow:job, text) for every job that runs Gradle in the Android and Baseline Profile workflows."""
    from pathlib import Path
    workflows = Path(root or Path(__file__).resolve().parents[1]) / '.github/workflows'
    found = [(f'{name}:{job}', text) for name in ('android.yml', 'baseline-profile.yml')
             for job, text in jobs((workflows / name).read_text()).items() if './gradlew' in text]
    names = [name for name, _ in found]
    assert names[:3] == ['android.yml:test-lint', 'android.yml:build-sign', 'android.yml:build-stable'], names
    assert len(names) == 4, names
    return found

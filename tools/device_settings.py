"""Save a test phone's settings before agent testing and put them back afterwards.

  python3 tools/device_settings.py save -s SERIAL      # keeps an existing baseline
  python3 tools/device_settings.py check [-s SERIAL]   # exit 1 lists what differs
  python3 tools/device_settings.py restore [-s SERIAL]
  python3 tools/device_settings.py forget [-s SERIAL]  # the user keeps the phone as it is now
  python3 tools/device_settings.py --hook claude|codex|agy  # PreToolUse saves, Stop blocks until restored

Baselines live outside the repository, keyed by the phone's hardware serial, so every worktree, agent and
adb serial of one phone shares one baseline: the state before the first agent touched it.
"""
import argparse
import datetime
import io
import json
import os
import re
import shlex
import subprocess
import sys
from pathlib import Path


SETTINGS = (
    ('system', 'accelerometer_rotation'),
    ('system', 'user_rotation'),
    ('system', 'font_scale'),
    ('system', 'screen_off_timeout'),
    ('system', 'show_touches'),
    ('system', 'pointer_location'),
    # Services before the master switch: Android turns accessibility off when the service list is empty.
    ('secure', 'enabled_accessibility_services'),
    ('secure', 'accessibility_enabled'),
    ('secure', 'accessibility_button_targets'),
    ('secure', 'accessibility_button_mode'),
    ('secure', 'accessibility_gesture_targets'),
    ('secure', 'accessibility_shortcut_target_service'),
    ('secure', 'accessibility_qs_targets'),
    ('global', 'window_animation_scale'),
    ('global', 'transition_animation_scale'),
    ('global', 'animator_duration_scale'),
    ('global', 'stay_on_while_plugged_in'),
)
NIGHT, SIZE, DENSITY, SPEAKER, MUTED = 'uimode/night', 'wm/size', 'wm/density', 'audio/speaker_volume', 'audio/music_muted'
SPEAKER_DEVICE = 2
ADB_COMMAND = re.compile(r'(?:^|[\s;&|(`])adb(?:\s|$)')
SERIAL_FLAG = re.compile(r'\badb\s+(?:-\w+\s+)*-s\s+(\S+)')
SERIAL_ENV = re.compile(r'\bANDROID_SERIAL=(\S+)')


def state_dir():
    configured = os.environ.get('MUON_DEVICE_SETTINGS_DIR')
    if configured:
        return Path(configured)
    base = os.environ.get('XDG_STATE_HOME') or Path.home() / '.local' / 'state'
    return Path(base) / 'muon' / 'device-settings'


def run_adb(args):
    return subprocess.run(['adb', *args], capture_output=True, text=True, timeout=30, check=True).stdout


def connected():
    serials = []
    for line in run_adb(['devices']).splitlines()[1:]:
        parts = line.split()
        if len(parts) >= 2 and parts[1] == 'device':
            serials.append(parts[0])
    return serials


def read_script():
    lines = ['echo "hardware=$(getprop ro.serialno)"', 'echo "model=$(getprop ro.product.model)"']
    lines += [f'echo "{ns}/{key}=$(settings get {ns} {key})"' for ns, key in SETTINGS]
    lines += [
        f'echo "{NIGHT}=$(cmd uimode night)"',
        f'echo "{SIZE}=$(wm size | grep Override)"',
        f'echo "{DENSITY}=$(wm density | grep Override)"',
        f'echo "{SPEAKER}=$(dumpsys audio | grep -A8 STREAM_MUSIC: | grep -m1 Current:)"',
        f'echo "{MUTED}=$(cmd audio is-stream-mute 3)"',
    ]
    return '; '.join(lines)


def parse(output):
    raw = dict(line.split('=', 1) for line in output.splitlines() if '=' in line)
    night = re.search(r'Night mode: (\w+)', raw.get(NIGHT, ''))
    size = re.search(r'Override size: (\S+)', raw.get(SIZE, ''))
    density = re.search(r'Override density: (\S+)', raw.get(DENSITY, ''))
    speaker = re.search(r'\(speaker\): (\d+)', raw.get(SPEAKER, ''))
    values = {f'{ns}/{key}': raw.get(f'{ns}/{key}', 'null') for ns, key in SETTINGS}
    values[NIGHT] = night.group(1) if night else 'unknown'
    values[SIZE] = size.group(1) if size else 'reset'
    values[DENSITY] = density.group(1) if density else 'reset'
    values[SPEAKER] = speaker.group(1) if speaker else 'unknown'
    # After the speaker volume: restoring the index leaves a muted stream silent.
    muted = raw.get(MUTED, '').strip()
    values[MUTED] = muted if muted in ('true', 'false') else 'unknown'
    return raw.get('hardware', '').strip(), raw.get('model', '').strip(), values


def read(serial):
    return parse(run_adb(['-s', serial, 'shell', read_script()]))


def restore_command(name, value):
    if name == NIGHT:
        return f'cmd uimode night {shlex.quote(value)}'
    if name in (SIZE, DENSITY):
        return f'wm {name.split("/")[1]} {shlex.quote(value)}'
    if name == SPEAKER:
        return f'cmd audio set-device-volume 3 {int(value)} {SPEAKER_DEVICE}'
    if name == MUTED:
        return 'cmd audio adj-mute 3' if value == 'true' else 'cmd audio adj-unmute 3'
    ns, key = name.split('/')
    if value == 'null':
        return f'settings delete {ns} {key}'
    return f'settings put {ns} {key} {shlex.quote(value)}'


def baseline_path(hardware):
    return state_dir() / f'{re.sub(r"[^A-Za-z0-9_.-]", "_", hardware)}.json'


def load_all():
    found = []
    for path in sorted(state_dir().glob('*.json')):
        try:
            found.append((path, json.loads(path.read_text())))
        except (OSError, json.JSONDecodeError):
            continue
    return found


def known_serial(serial):
    """Baseline already saved under this adb serial, so the hook needs no device round trip."""
    return any(serial in baseline.get('serials', ()) for _, baseline in load_all())


def save(serial):
    hardware, model, values = read(serial)
    if not hardware:
        return None
    path = baseline_path(hardware)
    if path.exists():
        baseline = json.loads(path.read_text())
        if serial not in baseline['serials']:
            baseline['serials'].append(serial)
            path.write_text(json.dumps(baseline, indent=1))
        return baseline
    baseline = {
        'hardware': hardware,
        'model': model,
        'serials': [serial],
        'saved': datetime.datetime.now(datetime.timezone.utc).isoformat(timespec='seconds'),
        'values': values,
    }
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(baseline, indent=1))
    return baseline


def differences(baseline, values):
    unreadable = {'unknown'}
    return [
        (name, before, values.get(name))
        for name, before in baseline['values'].items()
        if before not in unreadable and values.get(name) not in unreadable and values.get(name) != before
    ]


def reachable(baseline, online):
    """Newest adb serial of this phone that is online now; wireless ports change between sessions."""
    for serial in reversed(baseline['serials']):
        if serial in online:
            return serial
    return None


def selected(serial):
    found = load_all()
    if serial is None:
        return found
    return [(path, baseline) for path, baseline in found if serial in baseline['serials']]


def describe(baseline, diffs, serial):
    lines = [f'{baseline["model"] or baseline["hardware"]} ({serial}) differs from before testing '
             f'(saved {baseline["saved"]}):']
    lines += [f'  {name}: was {before!r}, now {now!r}' for name, before, now in diffs]
    lines.append(f'Put them back with `python3 tools/device_settings.py restore -s {serial}`. '
                 f'Run `forget -s {serial}` only if the user says to keep the phone as it is.')
    return '\n'.join(lines)


def check(serial=None, out=sys.stdout, clear=False):
    """Exit status: 0 when every reachable phone matches its baseline, 1 otherwise."""
    status = 0
    online = connected()
    for path, baseline in selected(serial):
        target = reachable(baseline, online)
        if target is None:
            print(f'{baseline["model"]} is not connected; its baseline from {baseline["saved"]} is kept.', file=out)
            continue
        diffs = differences(baseline, read(target)[2])
        if diffs:
            print(describe(baseline, diffs, target), file=out)
            status = 1
        elif clear:
            path.unlink()
    return status


def restore(serial=None, out=sys.stdout):
    status = 0
    online = connected()
    for path, baseline in selected(serial):
        target = reachable(baseline, online)
        if target is None:
            print(f'{baseline["model"]} is not connected; nothing restored.', file=out)
            status = 1
            continue
        diffs = differences(baseline, read(target)[2])
        if diffs:
            run_adb(['-s', target, 'shell', '; '.join(restore_command(name, before) for name, before, _ in diffs)])
        left = differences(baseline, read(target)[2])
        if left:
            print(describe(baseline, left, target), file=out)
            print('These did not take; tell the user which settings are still changed.', file=out)
            status = 1
            continue
        path.unlink()
        print(f'{baseline["model"]} ({target}) is back to how it was before testing.', file=out)
    return status


def expand(token, command):
    """`$S` or `${S}` from an assignment earlier in the same command, else the environment; None if unknown."""
    name = re.fullmatch(r'\$\{?(\w+)\}?', token)
    if not name:
        return token
    assigned = re.search(rf'(?:^|[\s;&|(])(?:export\s+)?{name.group(1)}=([^\s;&|)]+)', command)
    value = assigned.group(1).strip('\'"') if assigned else os.environ.get(name.group(1))
    return value or None


def target_serial(command):
    for pattern in (SERIAL_FLAG, SERIAL_ENV):
        found = pattern.search(command)
        if found:
            serial = expand(found.group(1).strip('\'"'), command)
            if serial:
                return serial
    env = os.environ.get('ANDROID_SERIAL')
    if env:
        return env
    online = connected()
    return online[0] if len(online) == 1 else None


def hook_event(payload):
    """Event name, shell command and loop guard from a Claude Code or Codex payload, or Antigravity's camelCase one."""
    if 'hookEventName' in payload:
        call = payload.get('toolCall') or {}
        command = (call.get('args') or {}).get('CommandLine') if call.get('name') == 'run_command' else None
        return payload['hookEventName'], command or '', bool(payload.get('continuationActive'))
    command = (payload.get('tool_input') or {}).get('command')
    return payload.get('hook_event_name'), command or '', bool(payload.get('stop_hook_active'))


def handle_hook(payload, out):
    """PreToolUse saves a baseline before a phone's first adb command; Stop returns True while a phone differs."""
    event, command, continuing = hook_event(payload)
    try:
        if event == 'PreToolUse':
            if ADB_COMMAND.search(command):
                serial = target_serial(command)
                if serial and not known_serial(serial) and serial in connected():
                    save(serial)
            return False
        if event != 'Stop' or continuing or not load_all():
            return False
        return bool(check(out=out, clear=True))
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        print(f'device_settings: {error}', file=out)
        return False


def run_hook(raw_stdin, runtime, stdout=sys.stdout, stderr=sys.stderr):
    """Claude Code and Codex block with exit 2 and the reason on stderr; Antigravity reads a JSON decision on stdout."""
    try:
        payload = json.loads(raw_stdin) if raw_stdin.strip() else {}
    except json.JSONDecodeError:
        payload = {}
    message = io.StringIO()
    blocked = isinstance(payload, dict) and handle_hook(payload, message)
    if runtime != 'agy':
        print(message.getvalue(), end='', file=stderr)
        return 2 if blocked else 0
    if blocked:
        decision = {'decision': 'continue', 'reason': message.getvalue()}
    elif isinstance(payload, dict) and payload.get('hookEventName') == 'PreToolUse':
        decision = {'decision': 'allow'}
    else:
        decision = {}
    print(json.dumps(decision), file=stdout)
    return 0


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('action', nargs='?', choices=('save', 'check', 'restore', 'forget'))
    parser.add_argument('-s', '--serial')
    parser.add_argument('--hook', choices=('claude', 'codex', 'agy'), help='read a hook payload from stdin')
    args = parser.parse_args()
    if args.hook:
        sys.exit(run_hook(sys.stdin.read(), args.hook))
    if args.action == 'save':
        serial = args.serial or target_serial('')
        if serial is None:
            parser.error('pass -s SERIAL when more than one phone is connected')
        baseline = save(serial)
        print(f'Baseline for {baseline["model"]} from {baseline["saved"]}.' if baseline else 'No phone answered.')
    elif args.action == 'check':
        sys.exit(check(args.serial))
    elif args.action == 'restore':
        sys.exit(restore(args.serial))
    elif args.action == 'forget':
        for path, baseline in selected(args.serial):
            path.unlink()
            print(f'Forgot the baseline for {baseline["model"]}; the phone stays as it is.')
    else:
        parser.error('pass an action or --hook')


if __name__ == '__main__':
    main()

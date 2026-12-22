"""Save a test phone's settings before agent testing and put them back afterwards.

  python3 tools/device_settings.py save -s SERIAL      # keeps an existing baseline; mutes media
  python3 tools/device_settings.py check [-s SERIAL]   # exit 1 lists what differs
  python3 tools/device_settings.py restore [-s SERIAL]
  python3 tools/device_settings.py forget [-s SERIAL]  # the user keeps the phone as it is now
  python3 tools/device_settings.py --hook claude|codex|agy  # PreToolUse saves and guards, Stop restores

Baselines live outside the repository, keyed by the phone's hardware serial, so every worktree, agent and
adb serial of one phone shares one baseline: the state before the first agent touched it.

The hook reads the shell command, so a phone command inside a script file or a Python program is not guarded.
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
import time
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
PHONE_TOOLS = ('adb', 'phone.py')
UNTOUCHING = {'devices', 'doctor', 'version', 'help', 'start-server', 'kill-server', 'connect', 'disconnect', 'pair', 'mdns'}
SHELLS = {'sh', 'bash', 'zsh', 'fish'}
WRAPPERS = {'env', 'timeout', 'sudo', 'nohup', 'setsid', 'time', 'exec', 'command', 'xargs', 'nice', 'python3', 'python',
            'do', 'then', 'else', 'elif', 'if', 'while', 'until', '!', '{'}
OPERATORS = ';&|()<>\n'
ASSIGNMENT = re.compile(r'(\w+)=(.*)', re.DOTALL)
HEREDOC = re.compile(r'<<-?[ \t]*([\'"]?)(\w+)\1([^\n]*)\n(.*?)\n[ \t]*\2(?=\n|$)', re.DOTALL)
STABLE = re.compile(r'\bdev\.avery\.muon(?![.\w])')
LOOKUP = re.compile(r'\s*(?:dumpsys|pidof|ps|grep|pm\s+(?:list|path|dump)|cmd\s+package\s+(?:list|resolve-activity))\b')
STABLE_ALLOWED = re.compile(r'\bMUON_STABLE_OK=1\b')
KEYEVENT = re.compile(r'\bkeyevent\b([^;|&\n]*)')
MEDIA_KEYS = {'79', '85', '86', '87', '88', '89', '90', '126', '127'}
RAW_INPUT = re.compile(r'\binput\s+(?:\w+\s+)?(?:tap|swipe|draganddrop|motionevent|text|roll|press)\b')
MEDIA_DISPATCH = re.compile(r'\bmedia(?:_session)?\s+dispatch\b')
MUON_PACKAGE = 'dev.avery.muon'
SESSION_IDLE = 30 * 60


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


def playing_packages(serial):
    """Muon apps whose own media session is playing; KDE Connect's mirror of the desktop is not one of them."""
    playing, package = set(), ''
    for line in run_adb(['-s', serial, 'shell', 'dumpsys media_session']).splitlines():
        line = line.strip()
        if line.startswith('package='):
            package = line.split('=', 1)[1]
        elif 'state=PlaybackState {state=PLAYING' in line and package.startswith(MUON_PACKAGE):
            playing.add(package)
    return playing


def media_command(serial, package, action):
    """Send play, pause, next or previous to one app's session. Returns why it could not, or None.

    A media key goes to whichever session Android ranks first, which can be KDE Connect's and so the desktop.
    `monitor` picks a session by tag, and every Media3 app uses the same tag.
    """
    listing = run_adb(['-s', serial, 'shell', 'cmd media_session list-sessions'])
    sessions = re.findall(r'tag=(.*), package=(\S+)', listing)
    tags = [tag for tag, owner in sessions if owner == package]
    if not tags:
        return f'{package} has no media session; open it first'
    sharing = [owner for tag, owner in sessions if tag == tags[0]]
    if len(sharing) > 1:
        return f'{" and ".join(sharing)} share one session tag, so adb cannot pick; tap the button in Muon'
    run_adb(['-s', serial, 'shell',
             f'(echo {action}; sleep 1; echo q) | cmd media_session monitor {shlex.quote(tags[0])}'])
    return None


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
        'playing': sorted(playing_packages(serial)),
        'sessions': {},
    }
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(baseline, indent=1))
    if values.get(MUTED) != 'true':
        run_adb(['-s', serial, 'shell', restore_command(MUTED, 'true')])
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


def check(serial=None, out=sys.stdout):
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
    return status


def pause_started_playback(serial, baseline):
    """Pause Muon apps that were not playing before testing, so unmuting is silent. Returns those still playing."""
    started = playing_packages(serial) - set(baseline.get('playing', ()))
    for package in started:
        media_command(serial, package, 'pause')
    return started & playing_packages(serial) if started else started


def restore_phone(path, baseline, serial, out):
    still_playing = pause_started_playback(serial, baseline)
    diffs = differences(baseline, read(serial)[2])
    if still_playing:
        diffs = [diff for diff in diffs if diff[0] not in (MUTED, SPEAKER)]
    if diffs:
        run_adb(['-s', serial, 'shell', '; '.join(restore_command(name, before) for name, before, _ in diffs)])
    left = differences(baseline, read(serial)[2])
    if still_playing:
        print(f'{", ".join(sorted(still_playing))} is still playing, so the phone stays muted. '
              'Tap Pause in it, then restore again.', file=out)
    if left:
        print(describe(baseline, left, serial), file=out)
        print('These did not take; tell the user which settings are still changed.', file=out)
    if left or still_playing:
        return 1
    path.unlink()
    print(f'{baseline["model"]} ({serial}) is back to how it was before testing.', file=out)
    return 0


def restore(serial=None, out=sys.stdout):
    status = 0
    online = connected()
    for path, baseline in selected(serial):
        target = reachable(baseline, online)
        if target is None:
            print(f'{baseline["model"]} is not connected; nothing restored.', file=out)
            status = 1
            continue
        status |= restore_phone(path, baseline, target, out)
    return status


def forget(serial=None, out=sys.stdout):
    """Keep the phone's settings as they are now, except the mute that `save` added."""
    status = 0
    online = connected()
    for path, baseline in selected(serial):
        target = reachable(baseline, online)
        if target and baseline['values'].get(MUTED) != 'true':
            if pause_started_playback(target, baseline):
                print('Muon is still playing, so the phone stays muted. Tap Pause in it, then forget again.', file=out)
                status = 1
                continue
            run_adb(['-s', target, 'shell', restore_command(MUTED, 'false')])
        path.unlink()
        print(f'Forgot the baseline for {baseline["model"]}; the phone stays as it is.', file=out)
    return status


def expand(token, command):
    """`$S` or `${S}` from an assignment earlier in the same command, else the environment; None if unknown."""
    name = re.fullmatch(r'\$\{?(\w+)\}?', token)
    if not name:
        return token
    assigned = re.search(rf'(?:^|[\s;&|(])(?:export\s+)?{name.group(1)}=([^\s;&|)]+)', command)
    value = assigned.group(1).strip('\'"') if assigned else os.environ.get(name.group(1))
    return value or None


def without_heredocs(command):
    """Drop heredoc text, which is usually a file being written, but keep it when adb or a shell will run it."""
    def replace(match):
        line = command[command.rfind('\n', 0, match.start()) + 1:match.start()]
        body, rest = shlex.quote(match.group(4)), match.group(3)
        if re.search(r'(?:^|[\s/])adb\s', line):
            return f' {body} {rest}'
        if re.search(rf'(?:^|[\s/])(?:{"|".join(SHELLS)})\s*$', line):
            return f' -c {body} {rest}'
        return rest
    return HEREDOC.sub(replace, command)


def phone_commands(command):
    """Arguments of each adb and phone.py call the shell would run; quoted text that only mentions adb is not one."""
    text = re.sub(r'^\s*#.*$', '', without_heredocs(command).replace('\\\n', ' '), flags=re.MULTILINE)
    lexer = shlex.shlex(text, posix=True, punctuation_chars=OPERATORS)
    lexer.whitespace, lexer.whitespace_split, lexer.commenters = ' \t\r', True, ''
    try:
        tokens = list(lexer)
    except ValueError:
        return [match.group(1).split() for match in re.finditer(r'(?:^|[\s;&|(`/])adb\s([^\n;&|]*)', text)]
    calls, segment = [], []
    for token in [*tokens, ';']:
        if set(token) - set(OPERATORS) or not token:
            segment.append(token)
            for nested in re.findall(r'\$\((.*)\)|`(.*)`', token, re.DOTALL):
                calls += phone_commands(nested[0] or nested[1])
            continue
        calls += segment_calls(segment)
        segment = []
    return calls


def segment_calls(words):
    wrapped = False
    for index, word in enumerate(words):
        name = word.rsplit('/', 1)[-1]
        if name in PHONE_TOOLS:
            return [words[index + 1:]]
        if name in SHELLS:
            scripts = [words[at + 1] for at in range(index, len(words) - 1) if re.fullmatch(r'-\w*c', words[at])]
            return phone_commands(scripts[0]) if scripts else []
        if name in WRAPPERS:
            wrapped = True
        elif not (ASSIGNMENT.fullmatch(word) or word == 'export'
                  or wrapped and re.fullmatch(r'-\S*|\d+(?:\.\d+)?[smhd]?', word)):
            return []
    return []


def touches_phone(args):
    skip = False
    for word in args:
        if skip or word.startswith('-'):
            skip = not skip and word in ('-s', '-t', '-H', '-P', '--package')
            continue
        return word not in UNTOUCHING
    return False


def target_serial(command):
    for args in phone_commands(command):
        if touches_phone(args) and '-s' in args[:-1]:
            serial = expand(args[args.index('-s') + 1], command)
            if serial:
                return serial
    assigned = re.search(r'\bANDROID_SERIAL=(\S+)', command)
    env = expand(assigned.group(1).strip('\'"'), command) if assigned else os.environ.get('ANDROID_SERIAL')
    if env:
        return env
    online = connected()
    return online[0] if len(online) == 1 else None


def acts_on_stable(text):
    """Looking Stable up is fine; anything else that names it could open, stop or replace the user's player."""
    remote = f' {text}'.split(' shell ', 1)[-1]
    return any(STABLE.search(part) and not LOOKUP.match(part) for part in re.split(r'[;|&\n]+', remote))


def refusal(command):
    """Why a phone command must not run, or None."""
    for args in phone_commands(command):
        text = re.sub(r'\$\{?\w+\}?', lambda name: expand(name.group(0), command) or name.group(0), ' '.join(args))
        if acts_on_stable(text) and not STABLE_ALLOWED.search(command):
            return ('dev.avery.muon is Muon Stable, the user\'s daily player. Use Muon Canary (dev.avery.muon.canary). Lookups such as dumpsys are fine. '
                    'Only if the user asked for Stable in this conversation, rerun with MUON_STABLE_OK=1 in front.')
        keys = [key for found in KEYEVENT.finditer(text) for key in re.split(r'[\s\'"]+', found.group(1))]
        if MEDIA_DISPATCH.search(text) or any(key in MEDIA_KEYS or 'MEDIA_' in key or 'HEADSETHOOK' in key for key in keys):
            return ('Media keys go to whichever app Android picks, which can be KDE Connect and so the user\'s desktop. '
                    'Use `python3 tools/phone.py -s SERIAL play|pause|next|previous`, which reaches Muon Canary only.')
        if 'script' not in args and 'shell' in args and RAW_INPUT.search(text):
            return ('Raw touches land on whatever is in front, which can be the user\'s own apps. '
                    'Use `python3 tools/phone.py -s SERIAL script \'input tap X Y; ...\'`, which checks before each one that Muon is.')
    return None


def hook_event(payload):
    """Event, shell command, loop guard and session from a Claude Code or Codex payload, or Antigravity's camelCase one."""
    if 'hookEventName' in payload:
        call = payload.get('toolCall') or {}
        command = (call.get('args') or {}).get('CommandLine') if call.get('name') == 'run_command' else None
        return (payload['hookEventName'], command or '', bool(payload.get('continuationActive')),
                payload.get('conversationId') or '')
    command = (payload.get('tool_input') or {}).get('command')
    return (payload.get('hook_event_name'), command or '', bool(payload.get('stop_hook_active')),
            payload.get('session_id') or '')


def before_command(command, session, out):
    """Refuse a forbidden phone command; otherwise save the baseline and note that this session uses the phone."""
    reason = refusal(command)
    if reason:
        print(reason, file=out)
        return True
    if not any(touches_phone(args) for args in phone_commands(command)):
        return False
    serial = target_serial(command)
    if serial and (known_serial(serial) or serial in connected()):
        if not known_serial(serial):
            save(serial)
        for path, baseline in selected(serial):
            baseline.setdefault('sessions', {})[session] = time.time()
            path.write_text(json.dumps(baseline, indent=1))
    return False


def after_session(session, out):
    """Restore each phone this session used, unless another session used it recently and may be mid-test."""
    failed = False
    online = None
    for path, baseline in load_all():
        sessions = baseline.get('sessions', {})
        if session not in sessions:
            continue
        online = connected() if online is None else online
        serial = reachable(baseline, online)
        if serial is None:
            print(f'{baseline["model"]} is not connected; its baseline from {baseline["saved"]} is kept.', file=out)
            continue
        if any(used > time.time() - SESSION_IDLE for other, used in sessions.items() if other != session):
            del sessions[session]
            path.write_text(json.dumps(baseline, indent=1))
            continue
        failed |= bool(restore_phone(path, baseline, serial, out))
    return failed


def handle_hook(payload, out):
    """True blocks: a refused command before it runs, or stopping while a phone could not be restored."""
    event, command, continuing, session = hook_event(payload)
    try:
        if event == 'PreToolUse':
            return before_command(command, session, out)
        if event in ('Stop', 'SessionEnd'):
            return after_session(session, out) and not continuing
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
    before = isinstance(payload, dict) and payload.get('hookEventName') == 'PreToolUse'
    if blocked:
        decision = {'decision': 'deny' if before else 'continue', 'reason': message.getvalue()}
    else:
        decision = {'decision': 'allow'} if before else {}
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
        sys.exit(forget(args.serial))
    else:
        parser.error('pass an action or --hook')


if __name__ == '__main__':
    main()

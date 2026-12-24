"""Drive Muon on a real phone over adb the way a user does, and keep the evidence.

  python3 tools/phone.py devices
  python3 tools/phone.py -s SERIAL doctor              # read-only: is this phone and build worth driving?
  python3 tools/phone.py -s SERIAL launch              # opens Muon Canary
  python3 tools/phone.py -s SERIAL ui [--grep TEXT]    # labelled nodes on screen: text, description, state, bounds
  python3 tools/phone.py -s SERIAL tap LABEL [--exact] [--nth N] [--hold] [--scroll N]
  python3 tools/phone.py -s SERIAL wait LABEL [--timeout SECONDS] [--gone]
  python3 tools/phone.py -s SERIAL swipe up|down|left|right
  python3 tools/phone.py -s SERIAL back
  python3 tools/phone.py -s SERIAL type TEXT           # into the focused field
  python3 tools/phone.py -s SERIAL untuck              # bring back tabs a scroll tucked away
  python3 tools/phone.py -s SERIAL script 'input tap 9 9; sleep 1'  # raw input, each step only while Muon is in front
  python3 tools/phone.py -s SERIAL shot RUN/STEP       # screenshot and UI tree under the evidence directory
  python3 tools/phone.py -s SERIAL mute                # mute media again, read back
  python3 tools/phone.py -s SERIAL play|pause|next|previous  # Muon's own session only; play needs media muted
  python3 tools/phone.py -s SERIAL restore             # put the phone's settings back; evidence stays

Every command that touches the phone first saves its settings baseline and mutes media (tools/device_settings.py), so a run
that starts with `tap` is covered too. Label lookups read the UiAutomator tree, which switches accessibility
services such as the Accessibility Menu off; `restore` turns them back on and drops the baseline, so the next
command saves a fresh one.
"""
import argparse
import fcntl
import json
import os
import re
import shlex
import subprocess
import sys
import time
import xml.etree.ElementTree as ElementTree
from pathlib import Path

import device_settings


CANARY = 'dev.avery.muon.canary'
TABS = ('Library', 'Search', 'Settings')
MEDIA_ACTIONS = ('play', 'pause', 'next', 'previous')
BOUNDS = re.compile(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]')
STATES = ('checked', 'selected', 'focused')


class PhoneError(Exception):
    pass


LEASE_IDLE = 180
LEASE_WAIT = 15


def started(pid):
    """When a process started, to tell it from a later one with its number; None once it is gone, or without /proc."""
    try:
        return Path(f'/proc/{pid}/stat').read_text().rsplit(')', 1)[1].split()[19]
    except OSError:
        return None


def claim(serial, wait=LEASE_WAIT):
    """
    One script drives a phone at a time. Each shell command an agent runs is a process session of its own, so a
    script's own steps pass, and a second script waits, then fails, until the first one ends. A terminal
    left open stops counting after LEASE_IDLE seconds without a phone command.
    """
    path = device_settings.state_dir() / f'{re.sub(r"[^A-Za-z0-9_.-]", "_", serial)}.lease'
    path.parent.mkdir(parents=True, exist_ok=True)
    session = os.getsid(0)
    deadline = time.monotonic() + wait
    while True:
        with open(path, 'a+') as file:
            fcntl.flock(file, fcntl.LOCK_EX)
            file.seek(0)
            try:
                holder = json.loads(file.read())
            except ValueError:
                holder = None
            if holder is None or holder['session'] == session or time.time() - holder['seen'] > LEASE_IDLE \
                    or started(holder['session']) != holder['started']:
                file.seek(0)
                file.truncate()
                json.dump({'session': session, 'started': started(session), 'seen': time.time()}, file)
                return
        if time.monotonic() >= deadline:
            raise PhoneError(f'another command (process {holder["session"]}) is still driving this phone, and would spoil '
                             'both. A tool call that timed out keeps running in the background: wait for it to '
                             'finish, or stop it, then run this again')
        time.sleep(0.5)


def evidence_dir():
    configured = os.environ.get('MUON_VERIFY_DIR')
    if configured:
        return Path(configured)
    base = os.environ.get('XDG_STATE_HOME') or Path.home() / '.local' / 'state'
    return Path(base) / 'muon' / 'verify'


def adb(serial, *args, binary=False, timeout=30):
    result = subprocess.run(['adb', '-s', serial, *args], capture_output=True, text=not binary, timeout=timeout)
    if result.returncode != 0:
        raise PhoneError(f'adb {" ".join(args)} failed: {result.stderr or result.stdout}')
    return result.stdout


def shell(serial, command, timeout=30):
    return adb(serial, 'shell', command, timeout=timeout)


# Replaces `input` on the phone, so the check and the touch are one step: the user can pick the phone up at any moment.
# A permission dialog Muon opened counts as Muon.
NOT_IN_FRONT = 'muon-not-in-front'
# A menu is a window of its own that names no app, so there the app behind it counts.
INPUT_GUARD = ('input() {{ w=$(dumpsys window | grep -E "mCurrentFocus|mFocusedApp"); '
               'echo "$w" | grep mCurrentFocus | grep -qE " ({package}|[a-z.]*permissioncontroller)/" '
               '|| {{ echo "$w" | grep mCurrentFocus | grep -q "Pop-Up Window" && echo "$w" | grep mFocusedApp | grep -qE " {package}/"; }} '
               '|| {{ echo {marker}; exit 9; }}; command input "$@"; }}; ')


def act(serial, package, script, timeout=60):
    guard = INPUT_GUARD.format(package=re.escape(package), marker=NOT_IN_FRONT)
    try:
        output = shell(serial, guard + script, timeout=timeout)
    except PhoneError as error:
        output = str(error)
        if NOT_IN_FRONT not in output:
            raise
    if NOT_IN_FRONT in output:
        raise PhoneError(f'{package} is not in front, so nothing was sent. The user may be using the phone: '
                         'stop, and ask before you open Muon over what they are doing')
    return output


def device_models(listing):
    """Serial and model of each phone in `adb devices -l`, read without opening a shell on any of them."""
    found = []
    for line in listing.splitlines()[1:]:
        parts = line.split()
        if len(parts) >= 2 and parts[1] == 'device':
            model = next((part.split(':', 1)[1] for part in parts if part.startswith('model:')), '?')
            found.append((parts[0], model.replace('_', ' ')))
    return found


def pick_serial(requested, online):
    """`-s`, then ANDROID_SERIAL, then the only connected phone; never a guess between several."""
    serial = requested or os.environ.get('ANDROID_SERIAL')
    if serial:
        if serial not in online:
            raise PhoneError(f'{serial} is not connected. Connected: {", ".join(online) or "none"}')
        return serial
    if len(online) == 1:
        return online[0]
    raise PhoneError(f'Pass -s SERIAL; connected: {", ".join(online) or "none"}. Run `devices` to see models.')


def parse_nodes(xml):
    """Labelled nodes in screen order. Compose puts a toggle's state on an unlabelled parent row and the
    label on a child Text, so each label takes the state of the nearest unlabelled checkable or clickable
    ancestor."""
    nodes = []

    def visit(element, owner):
        attrs = element.attrib
        match = BOUNDS.fullmatch(attrs.get('bounds', ''))
        node = None
        if match:
            node = {
                'text': attrs.get('text', ''),
                'desc': attrs.get('content-desc', ''),
                'bounds': tuple(int(value) for value in match.groups()),
                'clickable': attrs.get('clickable') == 'true',
                'scrollable': attrs.get('scrollable') == 'true',
                'checkable': attrs.get('checkable') == 'true',
                'enabled': attrs.get('enabled') != 'false',
            }
            node.update({state: attrs.get(state) == 'true' for state in STATES})
            labelled = bool(node['text'] or node['desc'])
            if labelled and owner and not (node['clickable'] or node['checkable']):
                for name in ('clickable', 'checkable', 'checked', 'selected'):
                    node[name] = node[name] or owner[name]
            named = labelled or any(child.get('text') or child.get('content-desc') for child in element.iter('node'))
            if labelled or node['scrollable'] or node['checkable'] and not named:
                nodes.append(node)
            if not labelled and (node['clickable'] or node['checkable']):
                owner = node
        for child in element.findall('node'):
            visit(child, owner)

    visit(ElementTree.fromstring(xml), None)
    return nodes


def describe(index, node):
    label = ' | '.join(part for part in (node['text'], node['desc'] and f'desc={node["desc"]}') if part).replace('\n', ' ')
    flags = [name for name in ('clickable', 'scrollable', *STATES) if node[name]]
    if node['checkable'] and not node['checked']:
        flags.append('unchecked')
    if not node['enabled']:
        flags.append('disabled')
    left, top, right, bottom = node['bounds']
    unnamed = '(scroll area)' if node['scrollable'] else '(switch with no label)'
    return f'[{index}] {label or unnamed}  {" ".join(flags)}  @{left},{top}-{right},{bottom}'


def matches(node, label, exact):
    fields = (node['text'], node['desc'])
    if exact:
        return label in fields
    return any(label.casefold() in field.casefold() for field in fields)


def find(nodes, label, exact=False, nth=0):
    """Exact text or description first, then substrings; `nth` picks among equal matches in screen order."""
    found = [node for node in nodes if matches(node, label, True)]
    if not found and not exact:
        found = [node for node in nodes if matches(node, label, False)]
    if nth >= len(found):
        return None
    return found[nth]


def dump(serial):
    for _ in range(3):
        output = adb(serial, 'exec-out', 'uiautomator', 'dump', '/dev/tty', timeout=40)
        start, end = output.find('<?xml'), output.rfind('</hierarchy>')
        if start >= 0 and end > start:
            return output[start:end + len('</hierarchy>')]
        time.sleep(1)
    raise PhoneError(f'uiautomator returned no tree: {output.strip()[:200]}')


def focused_package(serial):
    match = re.search(r'mCurrentFocus=Window\{\S+ \S+ ([^/\s}]+)', shell(serial, 'dumpsys window | grep mCurrentFocus'))
    return match.group(1) if match else None


def doctor(serial, package):
    """Exit 1 when the phone cannot be driven: app missing, screen off or locked."""
    problems = []
    model = shell(serial, 'getprop ro.product.model').strip()
    print(f'phone: {model} ({serial})')
    package_info = shell(serial, f'dumpsys package {package} | grep -E "versionName|versionCode" | head -2')
    if not package_info.strip():
        problems.append(f'{package} is not installed')
    else:
        print(f'app: {package} ' + ' '.join(line.strip() for line in package_info.splitlines()))
    pid = shell(serial, f'pidof {package} || true').strip()
    print(f'running: {pid or "no"}; focused: {focused_package(serial) or "unknown"}')
    power = shell(serial, 'dumpsys power | grep -m1 mWakefulness=')
    if 'Awake' not in power:
        problems.append('screen is off: run `adb shell input keyevent KEYCODE_WAKEUP`')
    if 'isKeyguardShowing=true' in shell(serial, 'dumpsys window | grep -m1 isKeyguardShowing'):
        problems.append('phone is locked: ask the user to unlock it')
    muted = shell(serial, 'cmd audio is-stream-mute 3').strip()
    volume = shell(serial, 'cmd audio get-stream-volume 3').strip().split()[-1]
    route = shell(serial, 'dumpsys audio | grep -A8 "STREAM_MUSIC:" | grep -m1 "Devices:"').strip()
    print(f'media: muted={muted} volume={volume} {route}')
    services = shell(serial, 'settings get secure enabled_accessibility_services').strip()
    print(f'accessibility services: {services}')
    baseline = device_settings.known_serial(serial)
    print(f'settings baseline: {"saved" if baseline else "not saved yet (launch saves it)"}')
    for problem in problems:
        print(f'PROBLEM: {problem}')
    return 1 if problems else 0


def home_package(serial):
    activity = shell(serial, 'cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME')
    return activity.strip().splitlines()[-1].split('/')[0]


def open_app(serial, package):
    """As its icon does, so a running app only comes forward. `monkey` would too, but it turns auto-rotate on."""
    launcher = '-a android.intent.action.MAIN -c android.intent.category.LAUNCHER'
    activity = shell(serial, f'cmd package resolve-activity --brief {launcher} {package}').strip().splitlines()[-1]
    if not activity.startswith(f'{package}/'):
        raise PhoneError(f'{package} is not installed, or has nothing to open')
    shell(serial, f'am start {launcher} -f 0x10200000 -n {activity}')


def launch(serial, package):
    front = focused_package(serial)
    if front and not front.startswith('dev.avery.muon') and front != home_package(serial):
        raise PhoneError(f'the user has {front} open; ask before you open Muon over it')
    shell(serial, 'input keyevent KEYCODE_WAKEUP')
    if 'isKeyguardShowing=true' in shell(serial, 'dumpsys window | grep -m1 isKeyguardShowing'):
        raise PhoneError('the phone is locked; ask the user to unlock it')
    open_app(serial, package)
    deadline = time.monotonic() + 15
    while time.monotonic() < deadline:
        if focused_package(serial) == package:
            print(f'ready: {package} has focus')
            return 0
        time.sleep(0.5)
    raise PhoneError(f'{package} did not take focus; focused: {focused_package(serial)}')


def tap(serial, package, label, exact, nth, hold=False, scroll=0):
    nodes = parse_nodes(dump(serial))
    node = find(nodes, label, exact, nth)
    for _ in range(scroll):
        if node is not None:
            break
        swipe(serial, package, 'up')
        time.sleep(0.8)
        nodes = parse_nodes(dump(serial))
        node = find(nodes, label, exact, nth)
    if node is None:
        labels = ', '.join(sorted({n['text'] or n['desc'] for n in nodes if n['text'] or n['desc']})[:40])
        raise PhoneError(f'no node labelled {label!r}. On screen: {labels}')
    left, top, right, bottom = node['bounds']
    x, y = (left + right) // 2, (top + bottom) // 2
    act(serial, package, f'input swipe {x} {y} {x} {y} 800' if hold else f'input tap {x} {y}')
    print(f'{"held" if hold else "tapped"} {describe(0, node)[4:]}')
    return 0


def wait(serial, label, timeout, gone, exact=False):
    deadline = time.monotonic() + timeout
    while True:
        present = find(parse_nodes(dump(serial)), label, exact) is not None
        if present != gone:
            print(f'{label!r} {"gone" if gone else "on screen"}')
            return 0
        if time.monotonic() > deadline:
            raise PhoneError(f'{label!r} still {"on screen" if gone else "missing"} after {timeout}s')
        time.sleep(0.5)


def type_text(serial, package, text):
    act(serial, package, 'input text ' + shlex.quote(text.replace(' ', '%s')))
    print(f'typed {text!r}')
    return 0


def untuck(serial, package):
    """The tucked nav capsule is missing from the UI tree; it sits left of the mini player, so tap there."""
    nodes = parse_nodes(dump(serial))
    # One match can be the page's own title.
    if sum(find(nodes, tab, exact=True) is not None for tab in TABS) > 1:
        print('tabs already showing')
        return 0
    player = find(nodes, 'Mini-player')
    if player is None:
        raise PhoneError('no mini player to find the tucked capsule by; scroll the list up instead')
    left, top, _, bottom = player['bounds']
    act(serial, package, f'input tap {left // 2 + 30} {(top + bottom) // 2}')
    print('tapped the tucked capsule')
    return 0


def swipe(serial, package, direction):
    width, height = (int(v) for v in re.search(r'(\d+)x(\d+)', shell(serial, 'wm size').splitlines()[-1]).groups())
    middle_x, middle_y = width // 2, height // 2
    reach_x, reach_y = width * 3 // 10, height // 5
    ends = {
        'up': (middle_x, middle_y + reach_y, middle_x, middle_y - reach_y),
        'down': (middle_x, middle_y - reach_y, middle_x, middle_y + reach_y),
        'left': (middle_x + reach_x, middle_y, middle_x - reach_x, middle_y),
        'right': (middle_x - reach_x, middle_y, middle_x + reach_x, middle_y),
    }
    act(serial, package, 'input swipe {} {} {} {} 600'.format(*ends[direction]))
    return 0


def shot(serial, name):
    target = evidence_dir() / name
    target.parent.mkdir(parents=True, exist_ok=True)
    png = target.with_suffix('.png')
    png.write_bytes(adb(serial, 'exec-out', 'screencap', '-p', binary=True))
    nodes = parse_nodes(dump(serial))
    tree = target.with_suffix('.ui.txt')
    tree.write_text(''.join(describe(i, node) + '\n' for i, node in enumerate(nodes)))
    print(png)
    print(tree)
    return 0


def mute(serial):
    shell(serial, 'cmd audio adj-mute 3')
    require_muted(serial)
    print('media muted')
    return 0


def require_muted(serial):
    if shell(serial, 'cmd audio is-stream-mute 3').strip() != 'true':
        raise PhoneError('media is not muted; run `mute`, and ask the user before playing anything if it does not take')


def media(serial, package, action):
    if action != 'pause':
        require_muted(serial)
    problem = device_settings.media_command(serial, package, action)
    if problem:
        raise PhoneError(problem)
    playing = package in device_settings.playing_packages(serial)
    if action in ('play', 'pause') and playing != (action == 'play'):
        raise PhoneError(f'{package} did not {action}')
    print(f'{package} is {"playing" if playing else "paused"}')
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('-s', dest='serial')
    parser.add_argument('--package', default=CANARY)
    commands = parser.add_subparsers(dest='command', required=True)
    commands.add_parser('devices')
    commands.add_parser('doctor')
    commands.add_parser('launch')
    ui = commands.add_parser('ui')
    ui.add_argument('--grep')
    for name in ('tap', 'wait'):
        command = commands.add_parser(name)
        command.add_argument('label')
        command.add_argument('--exact', action='store_true')
        command.add_argument('--nth', type=int, default=0)
        command.add_argument('--timeout', type=float, default=10)
        command.add_argument('--gone', action='store_true')
        command.add_argument('--hold', action='store_true', help='long-press instead of tapping')
        command.add_argument('--scroll', type=int, default=0, metavar='N', help='scroll down up to N times to find it')
    commands.add_parser('swipe').add_argument('direction', choices=('up', 'down', 'left', 'right'))
    commands.add_parser('back')
    commands.add_parser('untuck')
    commands.add_parser('type').add_argument('text')
    commands.add_parser('script').add_argument('script')
    commands.add_parser('shot').add_argument('name')
    commands.add_parser('mute')
    for name in MEDIA_ACTIONS:
        commands.add_parser(name)
    commands.add_parser('restore')
    args = parser.parse_args()

    try:
        online = device_settings.connected()
        if args.command == 'devices':
            listing = subprocess.run(['adb', 'devices', '-l'], capture_output=True, text=True, timeout=30).stdout
            for serial, model in device_models(listing):
                print(serial, model)
            return 0
        serial = pick_serial(args.serial, online)
        if args.command != 'doctor':
            claim(serial)
        if args.command == 'restore':
            if not device_settings.known_serial(serial):
                print('no settings baseline is saved for this phone, so there is nothing to put back; '
                      'check rotation, the Accessibility Menu and volume by hand')
                return 1
            return device_settings.restore(serial)
        if args.command != 'doctor':
            device_settings.save(serial)
        if args.command == 'doctor':
            return doctor(serial, args.package)
        if args.command == 'launch':
            return launch(serial, args.package)
        if args.command == 'ui':
            for index, node in enumerate(parse_nodes(dump(serial))):
                line = describe(index, node)
                if not args.grep or args.grep.casefold() in line.casefold():
                    print(line)
            return 0
        if args.command == 'tap':
            return tap(serial, args.package, args.label, args.exact, args.nth, args.hold, args.scroll)
        if args.command == 'wait':
            return wait(serial, args.label, args.timeout, args.gone, args.exact)
        if args.command == 'swipe':
            return swipe(serial, args.package, args.direction)
        if args.command == 'back':
            act(serial, args.package, 'input keyevent KEYCODE_BACK')
            return 0
        if args.command == 'script':
            print(act(serial, args.package, args.script), end='')
            return 0
        if args.command == 'type':
            return type_text(serial, args.package, args.text)
        if args.command == 'untuck':
            return untuck(serial, args.package)
        if args.command == 'shot':
            return shot(serial, args.name)
        if args.command in MEDIA_ACTIONS:
            return media(serial, args.package, args.command)
        return mute(serial)
    except (PhoneError, subprocess.SubprocessError, OSError) as error:
        print(f'phone: {error}', file=sys.stderr)
        return 2


if __name__ == '__main__':
    sys.exit(main())

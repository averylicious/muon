#!/usr/bin/env python3
"""Measure Muon on a real phone: the same moments on one build after another, and whether they differ.

  python3 tools/perf.py -s SERIAL run old --apk old.apk        # install, compile, go through every moment, keep the samples
  python3 tools/perf.py -s SERIAL run new --apk new.apk
  python3 tools/perf.py -s SERIAL run old-again --apk old2.apk # the old code once more, which shows how much the phone itself varies
  python3 tools/perf.py compare MODEL old,old-again new       # MODEL as in the files it saved, such as Pixel-8

The phone needs the user's go-ahead. Before the first run, put a song on in Muon and leave it paused: every run plays that one.
An installed build can only be replaced by a higher run number, unless adb is root: start another build of the old code for
old-again. Numbers come from Canary, never from Muon diag, which is several times slower.

A difference counts only when every sample of one side beats every sample of the other, and luck can't explain it: dozens of
values are compared at once, and with three samples a side one in ten of those would separate by chance.
"""
import argparse
import json
import math
import os
import pathlib
import re
import statistics
import subprocess
import sys
import time

ROOT = pathlib.Path(__file__).resolve().parent.parent
APP = 'dev.avery.muon.canary'
RUNS = pathlib.Path(os.environ.get('MUON_PERF_DIR', pathlib.Path.home() / '.local/state/muon/perf/runs'))
READER = sorted((pathlib.Path.home() / '.local/share/perfetto/prebuilts').glob('trace_processor_shell-*'))
# Android slows the phone down from 39 °C of skin temperature on. A run starts cool and stops before that.
COOL, WARM = 37.0, 38.5
RAILS = ('buffers { size_kb: 4096 } data_sources { config { name: "android.power" android_power_config '
         '{ battery_poll_ms: 1000 collect_power_rails: true } } } duration_ms: 5000')
POWER = ("select t.name, (max(c.value)-min(c.value))/1000.0/((max(c.ts)-min(c.ts))/1e9) from counter c "
         "join counter_track t on c.track_id=t.id where t.name glob 'power.*' group by 1;")
# What is compared, in the order it is shown: lower is better for all of them.
MEASURES = {'late': 'late frames', 'start_ms': 'ms to the first frame', 'ui_ms': 'ms of work on the screen thread, per frame',
            'ui_total_ms': 'ms of work on the screen thread, in all', 'ui_worst_ms': 'ms, the slowest frame', 'gpu_ms': 'ms of graphics, per frame',
            'cpu_ms': 'ms of processor time, per frame', 'cpu_mw': 'mW, processor', 'gpu_mw': 'mW, graphics', 'frames_at_rest': 'frames drawn while paused'}


def frames(text):
    """Every whole frame in `dumpsys gfxinfo <app> framestats`, oldest first."""
    heads, found = None, []
    for line in text.splitlines():
        cells = line.strip().split(',')
        if cells[0] == 'Flags':
            heads = cells
        elif heads and cells[0] == '0' and len(cells) >= len(heads) - 1:
            frame = {k: int(v) for k, v in zip(heads, cells) if v.lstrip('-').isdigit()}
            if 0 < frame['FrameCompleted'] < 1 << 62:
                found.append(frame)
    return sorted(found, key=lambda f: f['IntendedVsync'])


def summed_up(found):
    if not found:
        return {'frames': 0}
    work = [(f['SyncQueued'] - f['HandleInputStart']) / 1e6 for f in found]
    # Each frame's own graphics time: from the end of the one before it, if that was still being drawn.
    drawn = [(b['GpuCompleted'] - max(b['SwapBuffers'], a['GpuCompleted'])) / 1e6 for a, b in zip(found, found[1:])]
    return {'frames': len(found), 'late': sum(f['FrameCompleted'] > f['FrameDeadline'] for f in found),
            'ui_ms': round(statistics.median(work), 2), 'ui_worst_ms': round(max(work), 1), 'ui_total_ms': round(sum(work), 1),
            **({'gpu_ms': round(statistics.median(drawn), 2)} if drawn else {})}


def verdict(old, new):
    """better, worse or same. Fewer than three samples on a side can't tell."""
    if min(len(old), len(new)) < 3:
        return 'same'
    before, after = statistics.median(old), statistics.median(new)
    step, spread = abs(after - before), max(max(old) - min(old), max(new) - min(new))
    # Far apart for how much each side varies, or enough samples that they would rarely separate by chance.
    told_apart = step > 2 * spread or math.comb(len(old) + len(new), len(old)) >= 200
    if step <= 0.03 * abs(before) or not told_apart:
        return 'same'
    return 'better' if max(new) < min(old) else 'worse' if min(new) > max(old) else 'same'


def moved(samples):
    """The samples in which the moment really happened: a swipe that misses draws next to nothing, and looks wonderfully fast."""
    drawn = [s['frames'] for s in samples if 'frames' in s]
    usual = statistics.median_high(drawn) if drawn else 0
    return [s for s in samples if s.get('frames', usual) >= usual / 2]


class Phone:
    def __init__(self, serial):
        self.serial = serial
        self.root = self.shell('id -u').strip() == '0'
        self.model = self.shell('getprop ro.product.model').strip().replace(' ', '-')
        self.width, self.height = map(int, re.findall(r'(\d+)x(\d+)', self.shell('wm size'))[-1])

    def shell(self, command, timeout=60):
        return subprocess.run(['adb', '-s', self.serial, 'shell', command], capture_output=True, text=True, timeout=timeout,
                              stdin=subprocess.DEVNULL).stdout

    def muon(self, *args, must=True):
        """tools/phone.py, which touches the phone only while Muon is in front."""
        done = subprocess.run([sys.executable, str(ROOT / 'tools/phone.py'), '-s', self.serial, *args], capture_output=True, text=True,
                              stdin=subprocess.DEVNULL)
        if must and done.returncode:
            raise SystemExit(f'{args}: {(done.stdout + done.stderr)[-400:]}')
        return done.stdout + done.stderr

    def heat(self):
        # The cached list above it only changes when a limit is crossed.
        current = self.shell('dumpsys thermalservice').partition('Current temperatures from HAL')[2]
        skins = re.findall(r'Temperature\{mValue=([\d.]+), mType=3,', current)
        if skins:
            return round(max(map(float, skins)), 1)
        return int(re.search(r'temperature: (\d+)', self.shell('dumpsys battery'))[1]) / 10

    def cool(self, to=COOL):
        """Waits until the phone is cool enough; a warm one would be slow for a reason that isn't Muon."""
        for _ in range(60):
            heat = self.heat()
            if heat <= to:
                return
            time.sleep(5)
        if heat >= WARM:
            raise SystemExit(f'Still {heat} °C after five minutes. Let the phone cool down.')

    def install(self, apk):
        if self.root:
            subprocess.run(['adb', '-s', self.serial, 'push', apk, '/data/local/tmp/muon.apk'], check=True, capture_output=True)
            out = self.shell('pm install -r -d /data/local/tmp/muon.apk; rm /data/local/tmp/muon.apk', 180)
        else:
            out = subprocess.run(['adb', '-s', self.serial, 'install', '-r', apk], capture_output=True, text=True).stdout
        if 'Success' not in out:
            raise SystemExit(f'Not installed: {out[-400:]}')
        # Android compiles an app overnight; until then everything is several times slower.
        self.shell(f'am force-stop {APP}; am broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE '
                   f'{APP}/androidx.profileinstaller.ProfileInstallReceiver; sleep 1; cmd package compile -m speed-profile -f {APP}', 180)
        if 'speed-profile' not in self.shell(f"dumpsys package dexopt | grep -A3 '\\[{APP}\\]'"):
            raise SystemExit('Android did not compile it.')


class Run:
    def __init__(self, phone, label):
        self.phone, self.label, self.samples, self.song = phone, label, [], None
        self.up = f'input swipe {phone.width // 2} {phone.height * 73 // 100} {phone.width // 2} {phone.height // 4} 120'
        self.down = f'input swipe {phone.width // 2} {phone.height * 30 // 100} {phone.width // 2} {phone.height * 77 // 100} 120'

    def keep(self, moment, **values):
        self.samples.append({'moment': moment, **values})
        print(json.dumps(self.samples[-1]), flush=True)

    def gesture(self, moment, script, after=0.9, first=None):
        """Counts the frames of one gesture, or of its [first] seconds from the touch on."""
        out = self.phone.muon('script', f'dumpsys gfxinfo {APP} reset >/dev/null; {script}; sleep {after}; dumpsys gfxinfo {APP} framestats')
        found = frames(out)
        if first:
            touch = next((f['IntendedVsync'] for f in found if f.get('InputEventId')), None)
            found = [f for f in found if touch and touch <= f['IntendedVsync'] < touch + first * 1e9]
        self.keep(moment, **summed_up(found))
        if len(found) < 15:
            picture = RUNS / f'{self.label}-{self.phone.model}-{len(self.samples)}.png'
            picture.write_bytes(subprocess.run(['adb', '-s', self.phone.serial, 'exec-out', 'screencap', '-p'], capture_output=True).stdout)
            print(f'Hardly anything was drawn: {picture}', flush=True)

    def find(self, pattern):
        """The middle of the first thing on screen whose line matches."""
        for line in self.phone.muon('ui').splitlines():
            at = re.search(r'@(-?\d+),(-?\d+)-(\d+),(\d+)', line)
            if at and re.search(pattern, line):
                left, top, right, bottom = map(int, at.groups())
                return (left + right) // 2, (top + bottom) // 2
        raise SystemExit(f'Nothing on screen matches {pattern}')

    def start(self):
        self.phone.cool()
        self.phone.shell(f'am force-stop {APP}; sleep 1')
        out = self.phone.shell(f'am start -W -n {APP}/dev.avery.muon.MainActivity')
        self.phone.muon('wait', 'Playlists', '--exact', '--timeout', '20')
        self.keep('open Muon', start_ms=int(re.search(r'TotalTime: (\d+)', out)[1]))

    def library(self):
        for view in ('Songs', 'Albums'):
            for _ in range(4):
                self.start()
                self.phone.muon('tap', view, '--exact')
                time.sleep(2.2)
                self.gesture(f'{view}: the first scroll', self.up, after=0.3, first=0.3)
            for k in range(6):
                self.gesture(f'{view}: scrolling on', self.down if k % 2 else self.up)
        self.gesture('Albums: back up', '; '.join([self.down] * 3))
        x, y = self.find(r'\[\d+\] (?!desc=|\().*clickable +@\d+,(?:1[0-4]\d\d)-')
        for _ in range(4):
            self.gesture('opening an album', f'input tap {x} {y - self.phone.height // 22}', after=1)
            self.phone.muon('back')
            time.sleep(1)
        self.phone.muon('tap', 'Songs', '--exact')

    def search(self):
        for _ in range(4):
            self.phone.muon('untuck', must=False)
            x, y = self.find(r'\] (?:desc=)?Search ')
            self.gesture('opening Search', f'input tap {x} {y}')
            self.phone.muon('tap', 'Library', '--exact')
            time.sleep(1)

    def player(self):
        self.phone.muon('untuck', must=False)
        x, y = self.find(r'desc=Mini player')
        for k in range(4):
            self.gesture('opening the player', f'input tap {x} {y}')
            if k < 3:
                self.phone.muon('back')
                time.sleep(1)
        self.song = re.search(r'desc=Album artwork, (.*?)  ', self.phone.muon('ui'))[1]
        tray = self.find(r'desc=Lyrics ')
        for moment in ('the player, playing', 'open lyrics, playing'):
            if moment.startswith('open'):
                self.phone.muon('script', f'input tap {tray[0]} {tray[1]}; sleep 2')
            for _ in range(3):
                self.playing(moment)
        self.phone.muon('back')
        time.sleep(1)
        self.phone.muon('pause')
        time.sleep(6)
        out = self.phone.shell(f'dumpsys gfxinfo {APP} reset >/dev/null; sleep 4; dumpsys gfxinfo {APP}')
        self.keep('the player, paused', frames_at_rest=int(re.search(r'Total frames rendered: (\d+)', out)[1]))
        self.phone.muon('tap', 'Up next')
        time.sleep(1.5)
        for k in range(4):
            self.gesture('scrolling Up next', self.down if k % 2 else self.up)
        self.phone.muon('back')
        time.sleep(1)
        self.phone.muon('back')

    def playing(self, moment, seconds=5):
        """The song from its start, so every build draws the same beats."""
        if self.phone.heat() > COOL + 1:
            self.phone.muon('pause')
            self.phone.cool()
        # While the song is still loading, Play can seem not to have worked.
        if 'did not play' in self.phone.muon('play', must=False):
            time.sleep(3)
            self.phone.muon('play')
        time.sleep(3.5)
        self.phone.muon('previous')
        time.sleep(3)
        power = '' if self.phone.root or not READER else f"echo '{RAILS}' | perfetto --txt -c - -o /data/misc/perfetto-traces/mu.pftrace >/dev/null 2>&1 & "
        stat = "$(sed 's/.*) //' /proc/$P/stat)"
        out = self.phone.shell(f'P=$(pidof {APP}); {power}dumpsys gfxinfo {APP} reset >/dev/null; echo "A {stat}"; sleep {seconds}; '
                               f'echo "B {stat}"; dumpsys gfxinfo {APP} framestats; wait')
        used = [sum(map(int, re.search(rf'^{k} (.*)$', out, re.M)[1].split()[11:13])) * 10 for k in 'AB']
        count = int(re.search(r'Total frames rendered: (\d+)', out)[1])
        rails = self.rails() if power else {}
        sums = summed_up(frames(out))
        sums.pop('ui_total_ms', None)
        self.keep(moment, **sums, fps=round(count / seconds), cpu_ms=round((used[1] - used[0]) / max(count, 1), 2), **rails, heat=self.phone.heat())

    def rails(self):
        trace = RUNS / 'power.pftrace'
        subprocess.run(['adb', '-s', self.phone.serial, 'pull', '/data/misc/perfetto-traces/mu.pftrace', str(trace)], capture_output=True)
        self.phone.shell('rm -f /data/misc/perfetto-traces/mu.pftrace')
        query = RUNS / 'power.sql'
        query.write_text(POWER)
        out = subprocess.run([str(READER[-1]), '-q', str(query), str(trace)], capture_output=True, text=True).stdout
        mw = dict(re.findall(r'^"?power\.(?:rails\.)?([\w.]+)"?,([\d.]+)', out, re.M))
        return {f'{part}_mw': round(sum(float(v) for k, v in mw.items() if k.startswith(part))) for part in ('cpu', 'gpu')} if mw else {}

    def go(self, apk, moments):
        if apk:
            self.phone.install(apk)
        version = re.search(r'versionName=(\S+)', self.phone.shell(f'dumpsys package {APP}'))[1]
        print(f'{self.phone.model}, {version}, {self.phone.heat()} °C', flush=True)
        self.phone.shell(f'am force-stop {APP}')
        self.phone.muon('launch')
        self.phone.muon('wait', 'Playlists', '--exact', '--timeout', '20')
        try:
            for name in moments:
                getattr(self, name)()
        finally:
            self.phone.muon('pause', must=False)
            file = RUNS / f'{self.label}-{self.phone.model}.json'
            file.write_text(json.dumps({'label': self.label, 'version': version, 'song': self.song, 'samples': self.samples}, indent=1))
            print(f'{len(self.samples)} samples in {file}')


def compare(model, old, new, everything=False):
    sides = [[json.loads((RUNS / f'{label}-{model}.json').read_text()) for label in side] for side in (old, new)]
    songs = {run['song'] for side in sides for run in side if run['song']}
    if len(songs) > 1:
        raise SystemExit(f'Not the same song: {songs}')
    everything_measured = [s for side in sides for run in side for s in run['samples']]
    usable = [id(s) for m in {s['moment'] for s in everything_measured} for s in moved([s for s in everything_measured if s['moment'] == m])]
    values = [{} for _ in sides]
    for side, runs in zip(values, sides):
        for sample in (s for run in runs for s in run['samples'] if id(s) in usable):
            for measure in MEASURES:
                if measure in sample:
                    side.setdefault((sample['moment'], measure), []).append(sample[measure])
    print(f"{model}: {' and '.join(r['version'] for r in sides[0])} against {' and '.join(r['version'] for r in sides[1])}")
    if len(usable) < len(everything_measured):
        print(f'{len(everything_measured) - len(usable)} samples left out, as hardly anything was drawn in them')
    both = [key for key in values[0] if key in values[1]]
    verdicts = {key: verdict(values[0][key], values[1][key]) for key in both}
    moments = list(dict.fromkeys(moment for moment, _ in both))
    differing = [m for m in moments if everything or any(verdicts[k] != 'same' for k in both if k[0] == m)]
    for moment in differing:
        print(f'\n{moment}')
        for key in (k for k in both if k[0] == moment and (everything or verdicts[k] != 'same')):
            before, after = values[0][key], values[1][key]
            print(f'  {verdicts[key]:6} {statistics.median(before):8g} → {statistics.median(after):<8g} {MEASURES[key[1]]}  '
                  f'({len(before)} before: {min(before):g}–{max(before):g}, {len(after)} now: {min(after):g}–{max(after):g})')
    if len(differing) < len(moments):
        print(f"\nNo difference that the phone's own variation doesn't explain: {', '.join(m for m in moments if m not in differing)}")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('-s', dest='serial')
    commands = parser.add_subparsers(dest='command', required=True)
    run = commands.add_parser('run')
    run.add_argument('label')
    run.add_argument('--apk')
    run.add_argument('--moments', default='library,search,player')
    both = commands.add_parser('compare')
    both.add_argument('model')
    both.add_argument('old')
    both.add_argument('new')
    both.add_argument('--all', action='store_true', help='also show what stayed the same')
    args = parser.parse_args()
    RUNS.mkdir(parents=True, exist_ok=True)
    if args.command == 'compare':
        compare(args.model, args.old.split(','), args.new.split(','), args.all)
    else:
        if not args.serial:
            parser.error('run needs -s SERIAL')
        Run(Phone(args.serial), args.label).go(args.apk, args.moments.split(','))


if __name__ == '__main__':
    main()

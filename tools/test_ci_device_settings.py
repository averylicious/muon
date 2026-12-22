import io
import json
import os
import re
import shlex
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import device_settings


PIXEL = '192.168.100.70:5555'
PIXEL_MDNS = 'adb-39221FDJH00024-Q2sKvE._adb-tls-connect._tcp'
CANARY, STABLE = 'dev.avery.muon.canary', 'dev.avery.muon'
POCO = 'adb-3b34b8e6-cXqebP._adb-tls-connect._tcp'
MENU = 'com.android.systemui.accessibility.accessibilitymenu/com.android.systemui.accessibility.accessibilitymenu.AccessibilityMenuService'


class FakePhone:
    def __init__(self, hardware):
        self.hardware = hardware
        self.settings = {f'{ns}/{key}': 'null' for ns, key in device_settings.SETTINGS}
        self.settings.update({
            'system/accelerometer_rotation': '0',
            'secure/enabled_accessibility_services': MENU,
            'secure/accessibility_enabled': '1',
            'secure/accessibility_gesture_targets': MENU,
            'secure/accessibility_button_targets': '',
        })
        self.night, self.size, self.speaker, self.muted = 'auto', None, 11, False
        self.media = {CANARY: 'PAUSED', 'org.kde.kdeconnect_tp': 'PLAYING'}
        self.heard = []

    def play(self, package):
        self.media[package] = 'PLAYING'

    def sessions(self):
        return ''.join(f'    x/tag/1 (userId=0)\n      package={package}\n      active=true\n'
                       f'      state=PlaybackState {{state={state}(3), position=1}}\n' for package, state in self.media.items())

    def tags(self):
        return 'Sessions:\n' + ''.join(
            f'  tag={"kde" if "kde" in package else "androidx.media3.session.id."}, package={package}\n' for package in self.media)

    def monitor(self, script):
        action, tag = re.fullmatch(r'\(echo (\w+); sleep 1; echo q\) \| cmd media_session monitor (\S+)', script).groups()
        target = next(package for package in self.media if ('kde' in package) == (tag == 'kde'))
        self.media[target] = 'PLAYING' if action == 'play' else 'PAUSED'

    def output(self):
        lines = [f'hardware={self.hardware}', 'model=Pixel 8']
        lines += [f'{name}={value}' for name, value in self.settings.items()]
        lines += [
            f'{device_settings.NIGHT}=Night mode: {self.night}',
            f'{device_settings.SIZE}=' + (f'Override size: {self.size}' if self.size else ''),
            f'{device_settings.DENSITY}=',
            f'{device_settings.SPEAKER}=   Current: 2 (speaker): {self.speaker}, 80 (bt_a2dp): 12',
            f'{device_settings.MUTED}={str(self.muted).lower()}',
        ]
        return '\n'.join(lines)

    def apply(self, script):
        for command in script.split('; '):
            words = shlex.split(command)
            if words[:2] == ['settings', 'put']:
                self.settings[f'{words[2]}/{words[3]}'] = words[4]
            elif words[:2] == ['settings', 'delete']:
                self.settings[f'{words[2]}/{words[3]}'] = 'null'
            elif words[:3] == ['cmd', 'uimode', 'night']:
                self.night = words[3]
            elif words[:2] == ['wm', 'size']:
                self.size = None if words[2] == 'reset' else words[2]
            elif words[:3] == ['cmd', 'audio', 'set-device-volume']:
                self.speaker = int(words[4])
            elif words[:2] == ['cmd', 'audio'] and words[2] in ('adj-mute', 'adj-unmute'):
                self.muted = words[2] == 'adj-mute'
                self.heard += [] if self.muted else [name for name, state in self.media.items()
                                                    if state == 'PLAYING' and name.startswith(STABLE)]
            elif words[:2] != ['wm', 'density']:
                raise AssertionError(f'unexpected restore command {command!r}')


class FakeAdb:
    def __init__(self, phones):
        self.phones = phones
        self.calls = []

    def __call__(self, args):
        self.calls.append(args)
        if args == ['devices']:
            return 'List of devices attached\n' + ''.join(f'{serial}\tdevice\n' for serial in self.phones)
        serial, script = args[1], args[3]
        phone = self.phones[serial]
        if script == device_settings.read_script():
            return phone.output()
        if script == 'dumpsys media_session':
            return phone.sessions()
        if script == 'cmd media_session list-sessions':
            return phone.tags()
        if 'media_session monitor' in script:
            phone.monitor(script)
            return ''
        phone.apply(script)
        return ''


class DeviceSettingsTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        env = mock.patch.dict(os.environ, {'MUON_DEVICE_SETTINGS_DIR': self.dir.name})
        env.start()
        self.addCleanup(env.stop)
        os.environ.pop('ANDROID_SERIAL', None)
        self.pixel = FakePhone('39221FDJH00024')
        self.poco = FakePhone('3b34b8e6')
        self.adb = FakeAdb({PIXEL: self.pixel, PIXEL_MDNS: self.pixel, POCO: self.poco})
        patch = mock.patch.object(device_settings, 'run_adb', self.adb)
        patch.start()
        self.addCleanup(patch.stop)

    def hook(self, event, command=None, **extra):
        payload = {'hook_event_name': event, **extra}
        if command is not None:
            payload['tool_input'] = {'command': command}
        out = io.StringIO()
        return device_settings.run_hook(json.dumps(payload), 'claude', stdout=io.StringIO(), stderr=out), out.getvalue()

    def agy(self, event, command=None, **extra):
        payload = {'hookEventName': event, **extra}
        if command is not None:
            payload['toolCall'] = {'name': 'run_command', 'args': {'CommandLine': command}}
        out = io.StringIO()
        status = device_settings.run_hook(json.dumps(payload), 'agy', stdout=out, stderr=io.StringIO())
        return status, json.loads(out.getvalue())

    def touched(self, serial):
        return [call for call in self.adb.calls if call[:2] == ['-s', serial]]

    def test_stop_turns_auto_rotate_back_off_after_landscape_testing(self):
        self.hook('PreToolUse', f'adb -s {PIXEL} shell settings put system accelerometer_rotation 1')
        self.pixel.settings['system/accelerometer_rotation'] = '1'

        status, message = self.hook('Stop')

        self.assertEqual(status, 0)
        self.assertIn('back to how it was', message)
        self.assertEqual(self.pixel.settings['system/accelerometer_rotation'], '0')

    def test_stop_turns_the_accessibility_menu_back_on_after_uiautomator(self):
        self.hook('PreToolUse', f'adb -s {PIXEL} exec-out uiautomator dump /dev/tty')
        self.pixel.settings['secure/enabled_accessibility_services'] = 'null'
        self.pixel.settings['secure/accessibility_enabled'] = '0'

        self.assertEqual(self.hook('Stop')[0], 0)

        self.assertEqual(self.pixel.settings['secure/enabled_accessibility_services'], MENU)
        self.assertEqual(self.pixel.settings['secure/accessibility_enabled'], '1')

    def test_a_setting_that_does_not_take_blocks_stop(self):
        self.hook('PreToolUse', f'adb -s {PIXEL} shell getprop')
        self.pixel.settings['system/accelerometer_rotation'] = '1'
        with mock.patch.object(self.pixel, 'apply'):
            status, message = self.hook('Stop')
            self.assertEqual(self.hook('Stop', stop_hook_active=True)[0], 0)

        self.assertEqual(status, 2)
        self.assertIn("system/accelerometer_rotation: was '0', now '1'", message)
        self.assertEqual(self.hook('Stop')[0], 0)
        self.assertEqual(self.pixel.settings['system/accelerometer_rotation'], '0')

    def test_restore_puts_every_change_back_and_clears_the_baseline(self):
        self.hook('PreToolUse', f'adb -s {PIXEL} shell cmd audio set-volume 3 0')
        self.pixel.settings['system/accelerometer_rotation'] = '1'
        self.pixel.settings['secure/enabled_accessibility_services'] = 'null'
        self.pixel.settings['secure/accessibility_button_targets'] = MENU
        self.pixel.night, self.pixel.size, self.pixel.speaker = 'yes', '720x1600', 0

        self.assertEqual(device_settings.restore(PIXEL, out=io.StringIO()), 0)

        self.assertEqual(self.pixel.settings['system/accelerometer_rotation'], '0')
        self.assertEqual(self.pixel.settings['secure/enabled_accessibility_services'], MENU)
        self.assertEqual(self.pixel.settings['secure/accessibility_button_targets'], '')
        self.assertEqual((self.pixel.night, self.pixel.size, self.pixel.speaker), ('auto', None, 11))
        self.assertEqual(self.hook('Stop'), (0, ''))
        self.assertEqual(list(Path(self.dir.name).iterdir()), [])

    def test_unchanged_phone_lets_stop_through(self):
        self.hook('PreToolUse', f'adb -s {PIXEL} exec-out screencap -p')

        self.assertEqual(self.hook('Stop')[0], 0)

    def test_a_later_save_keeps_the_first_baseline(self):
        self.hook('PreToolUse', f'adb -s {PIXEL} shell getprop')
        self.pixel.settings['system/accelerometer_rotation'] = '1'
        self.hook('PreToolUse', f'adb -s {PIXEL_MDNS} shell getprop')
        self.hook('Stop')

        self.assertEqual(self.pixel.settings['system/accelerometer_rotation'], '0')

    def test_baseline_follows_the_phone_to_a_new_wireless_serial(self):
        self.hook('PreToolUse', f'adb -s {PIXEL} shell getprop')
        self.pixel.settings['system/accelerometer_rotation'] = '1'
        del self.adb.phones[PIXEL]
        self.hook('PreToolUse', f'adb -s {PIXEL_MDNS} shell getprop')

        self.assertIn(PIXEL_MDNS, self.hook('Stop')[1])
        self.assertEqual(self.pixel.settings['system/accelerometer_rotation'], '0')

    def test_hook_never_reads_a_phone_the_command_does_not_target(self):
        self.hook('PreToolUse', f'adb -s {PIXEL} shell getprop')
        self.hook('PreToolUse', 'adb devices -l')
        self.hook('PreToolUse', 'git log --grep adb')
        self.hook('Stop')

        self.assertEqual(self.touched(POCO), [])

    def test_disconnected_phone_keeps_its_baseline_for_a_later_stop(self):
        self.hook('PreToolUse', f'adb -s {PIXEL} shell getprop')
        self.adb.phones = {POCO: self.poco}

        status, message = self.hook('Stop')

        self.assertEqual(status, 0)
        self.assertIn('not connected', message)
        self.adb.phones = {PIXEL: self.pixel}
        self.assertEqual(self.hook('Stop')[0], 0)
        self.assertFalse(self.pixel.muted)

    def test_serial_from_environment_prefix(self):
        self.hook('PreToolUse', f'ANDROID_SERIAL={PIXEL} adb shell getprop')

        self.assertEqual(len(list(Path(self.dir.name).iterdir())), 1)

    def test_first_phone_command_mutes_and_stop_brings_the_volume_back(self):
        self.hook('PreToolUse', f'adb -s {PIXEL} shell getprop')
        self.assertTrue(self.pixel.muted)
        self.pixel.speaker = 0

        self.assertEqual(self.hook('Stop')[0], 0)
        self.assertEqual((self.pixel.speaker, self.pixel.muted), (11, False))

    def test_forget_keeps_the_settings_but_not_the_mute(self):
        self.hook('PreToolUse', f'adb -s {PIXEL} shell getprop')
        self.pixel.night = 'yes'
        self.pixel.play(CANARY)

        self.assertEqual(device_settings.forget(PIXEL, out=io.StringIO()), 0)

        self.assertEqual((self.pixel.night, self.pixel.muted, self.pixel.heard), ('yes', False, []))
        self.assertEqual(list(Path(self.dir.name).iterdir()), [])

    def test_a_phone_the_user_had_muted_stays_muted(self):
        self.pixel.muted = True
        self.hook('PreToolUse', f'adb -s {PIXEL} shell getprop')
        self.hook('Stop')

        self.assertTrue(self.pixel.muted)

    def test_playback_an_agent_left_running_is_paused_before_unmuting(self):
        self.hook('PreToolUse', f'adb -s {PIXEL} shell getprop')
        self.pixel.play(CANARY)

        self.assertEqual(self.hook('Stop')[0], 0)

        self.assertEqual((self.pixel.media[CANARY], self.pixel.muted, self.pixel.heard), ('PAUSED', False, []))
        self.assertEqual(self.pixel.media['org.kde.kdeconnect_tp'], 'PLAYING')

    def test_phone_stays_muted_while_playback_cannot_be_paused(self):
        self.hook('PreToolUse', f'adb -s {PIXEL} shell getprop')
        self.pixel.play(STABLE)

        status, message = self.hook('Stop')

        self.assertEqual((status, self.pixel.muted, self.pixel.heard), (2, True, []))
        self.assertIn('still playing', message)

    def test_music_the_user_was_playing_carries_on(self):
        self.pixel.play(CANARY)
        self.hook('PreToolUse', f'adb -s {PIXEL} shell getprop')
        self.hook('Stop')

        self.assertEqual((self.pixel.media[CANARY], self.pixel.muted), ('PLAYING', False))

    def test_another_session_stopping_leaves_a_test_in_progress_alone(self):
        self.hook('PreToolUse', f'adb -s {PIXEL} shell getprop', session_id='tester')
        self.hook('Stop', session_id='bystander')
        self.assertTrue(self.pixel.muted)

        self.hook('PreToolUse', f'adb -s {PIXEL} shell getprop', session_id='second')
        self.hook('Stop', session_id='second')
        self.assertTrue(self.pixel.muted)
        self.hook('Stop', session_id='tester')
        self.assertFalse(self.pixel.muted)

    def test_a_session_that_died_does_not_hold_the_phone(self):
        self.hook('PreToolUse', f'adb -s {PIXEL} shell getprop', session_id='crashed')
        with mock.patch.object(device_settings.time, 'time', return_value=device_settings.time.time() + 3600):
            self.hook('PreToolUse', f'adb -s {PIXEL} shell getprop', session_id='next')
            self.hook('Stop', session_id='next')

        self.assertFalse(self.pixel.muted)

    def test_session_end_restores_after_an_interrupted_turn(self):
        self.hook('PreToolUse', f'adb -s {PIXEL} shell getprop', session_id='s')
        self.hook('SessionEnd', session_id='s')

        self.assertFalse(self.pixel.muted)

    def test_text_that_only_mentions_adb_leaves_phones_alone(self):
        self.adb.phones = {PIXEL: self.pixel}
        for command in (f'git commit -m "docs: adb -s {PIXEL} shell input keyevent 85"',
                        f"cat > notes.md <<'EOF'\nRun adb -s {PIXEL} shell input keyevent 85\nadb shell monkey -p {STABLE} 1\nEOF",
                        f'grep -rn "monkey -p {STABLE}" tools', f'# adb -s {PIXEL} shell\nls', 'adb devices -l',
                        'python3 tools/phone.py devices', f'python3 tools/phone.py -s {PIXEL} doctor'):
            with self.subTest(command):
                self.assertEqual(self.hook('PreToolUse', command), (0, ''))
        self.assertEqual(self.adb.calls, [])

    def test_muon_stable_is_refused_unless_the_user_asked(self):
        for command in (f'adb -s {PIXEL} shell monkey -p {STABLE} -c android.intent.category.LAUNCHER 1',
                        f'timeout 60 /usr/bin/adb -s {PIXEL} shell am start -n {STABLE}/.MainActivity',
                        f'PKG={STABLE}; adb -s {PIXEL} shell am force-stop $PKG',
                        f'cd /tmp && x="$(adb -s {PIXEL} shell am kill {STABLE})"',
                        f"adb -s {PIXEL} shell <<'EOF'\nam start -n {STABLE}/.MainActivity\nEOF",
                        f"adb -s {PIXEL} shell 'pidof {STABLE}; am force-stop {STABLE}'",
                        f'adb -s {PIXEL} uninstall {STABLE}',
                        f'bash -lc "adb -s {PIXEL} shell am start {STABLE}"',
                        f'for i in 1 2; do adb -s {PIXEL} shell am start {STABLE}; done',
                        f'python3 tools/phone.py -s {PIXEL} --package {STABLE} launch'):
            with self.subTest(command):
                status, message = self.hook('PreToolUse', command)
                self.assertEqual(status, 2)
                self.assertIn('Muon Stable', message)
        self.assertEqual(self.adb.calls, [])
        self.assertEqual(self.hook('PreToolUse', f'MUON_STABLE_OK=1 adb -s {PIXEL} shell am start {STABLE}')[0], 0)
        for lookup in (f'dumpsys package {STABLE}', f"'dumpsys media_session | grep package={STABLE}$'", f'pm path {STABLE}'):
            self.assertEqual(self.hook('PreToolUse', f'adb -s {PIXEL} shell {lookup} | head -2')[0], 0)
        self.assertEqual(self.hook('PreToolUse', f'adb -s {PIXEL} shell am start -n {CANARY}/{STABLE}.MainActivity')[0], 0)

    def test_media_keys_are_refused_with_the_targeted_command(self):
        for keys in ('input keyevent KEYCODE_MEDIA_PLAY_PAUSE', 'input keyevent 85', 'input keyevent --longpress 126',
                     'input keyevent 4 127', 'cmd media_session dispatch pause', 'media dispatch play'):
            with self.subTest(keys):
                status, message = self.hook('PreToolUse', f"adb -s {PIXEL} shell '{keys}'")
                self.assertEqual(status, 2)
                self.assertIn('phone.py -s SERIAL play|pause', message)
        for keys in ('input keyevent KEYCODE_BACK', 'input keyevent 4'):
            with self.subTest(keys):
                self.assertEqual(self.hook('PreToolUse', f'adb -s {PIXEL} shell {keys}')[0], 0)

    def test_raw_touches_are_refused_with_the_guarded_command(self):
        for touch in ('input tap 85 126', '"input swipe 1 2 3 4 250; sleep 1"', 'input touchscreen swipe 1 2 3 4',
                      "'for x in 1 2; do input motionevent MOVE $x 9; done'", 'input text hello'):
            with self.subTest(touch):
                status, message = self.hook('PreToolUse', f'adb -s {PIXEL} shell {touch}')
                self.assertEqual(status, 2)
                self.assertIn('phone.py -s SERIAL script', message)
        for fine in (f"python3 tools/phone.py -s {PIXEL} script 'input tap 85 126'", f'adb -s {PIXEL} shell dumpsys input'):
            with self.subTest(fine):
                self.assertEqual(self.hook('PreToolUse', fine)[0], 0)

    def test_serial_from_a_shell_variable_in_the_same_command(self):
        self.hook('PreToolUse', f'S={PIXEL}; adb -s $S shell settings put system user_rotation 1')
        self.hook('PreToolUse', f'export S={PIXEL_MDNS} && adb -s "${{S}}" shell getprop')

        self.assertEqual(len(list(Path(self.dir.name).iterdir())), 1)
        self.assertEqual(json.loads(next(Path(self.dir.name).iterdir()).read_text())['serials'], [PIXEL, PIXEL_MDNS])

    def test_loop_variable_does_not_guess_a_phone(self):
        self.hook('PreToolUse', f'for s in {PIXEL} {POCO}; do adb -s $s shell getprop; done')

        self.assertEqual(self.touched(POCO), [])
        self.assertEqual(list(Path(self.dir.name).iterdir()), [])

    def test_codex_shares_the_claude_code_protocol(self):
        def codex(**payload):
            err = io.StringIO()
            return device_settings.run_hook(json.dumps(payload), 'codex', stdout=io.StringIO(), stderr=err), err.getvalue()

        command = {'command': f'adb -s {PIXEL} shell getprop'}
        codex(hook_event_name='PreToolUse', tool_name='Bash', session_id='c', tool_input=command)
        self.assertTrue(self.pixel.muted)
        self.assertEqual(codex(hook_event_name='Stop', session_id='c', stop_hook_active=False)[0], 0)
        self.assertFalse(self.pixel.muted)
        command = {'command': f'adb -s {PIXEL} shell input keyevent 85'}
        self.assertEqual(codex(hook_event_name='PreToolUse', session_id='c', tool_input=command)[0], 2)

    def test_antigravity_denies_restores_and_continues_in_its_own_protocol(self):
        tap = f'adb -s {PIXEL} shell getprop'
        self.assertEqual(self.agy('PreToolUse', tap, conversationId='g'), (0, {'decision': 'allow'}))
        self.assertTrue(self.pixel.muted)
        status, decision = self.agy('PreToolUse', f'adb -s {PIXEL} shell input keyevent 85', conversationId='g')
        self.assertEqual((status, decision['decision']), (0, 'deny'))
        self.assertIn('KDE Connect', decision['reason'])

        self.pixel.play(STABLE)
        status, decision = self.agy('Stop', fullyIdle=True, conversationId='g')
        self.assertEqual((status, decision['decision']), (0, 'continue'))
        self.assertEqual(self.agy('Stop', conversationId='g', continuationActive=True), (0, {}))
        self.pixel.media[STABLE] = 'PAUSED'
        self.assertEqual(self.agy('Stop', conversationId='g'), (0, {}))
        self.assertFalse(self.pixel.muted)

    def test_antigravity_ignores_tools_other_than_run_command(self):
        payload = {'hookEventName': 'PreToolUse', 'toolCall': {'name': 'view_file', 'args': {'CommandLine': f'adb -s {PIXEL} shell'}}}
        out = io.StringIO()

        device_settings.run_hook(json.dumps(payload), 'agy', stdout=out, stderr=io.StringIO())

        self.assertEqual(json.loads(out.getvalue()), {'decision': 'allow'})
        self.assertEqual(list(Path(self.dir.name).iterdir()), [])


if __name__ == '__main__':
    unittest.main()

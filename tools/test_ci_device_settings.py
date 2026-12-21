import io
import json
import os
import shlex
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import device_settings


PIXEL = '192.168.100.70:5555'
PIXEL_MDNS = 'adb-39221FDJH00024-Q2sKvE._adb-tls-connect._tcp'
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

    def test_auto_rotate_left_on_after_landscape_testing_blocks_stop(self):
        self.hook('PreToolUse', f'adb -s {PIXEL} shell settings put system accelerometer_rotation 1')
        self.pixel.settings['system/accelerometer_rotation'] = '1'

        status, message = self.hook('Stop')

        self.assertEqual(status, 2)
        self.assertIn("system/accelerometer_rotation: was '0', now '1'", message)
        self.assertIn(f'restore -s {PIXEL}', message)

    def test_accessibility_menu_switched_off_by_uiautomator_blocks_stop(self):
        self.hook('PreToolUse', f'adb -s {PIXEL} exec-out uiautomator dump /dev/tty')
        self.pixel.settings['secure/enabled_accessibility_services'] = 'null'
        self.pixel.settings['secure/accessibility_enabled'] = '0'

        status, message = self.hook('Stop')

        self.assertEqual(status, 2)
        self.assertIn('enabled_accessibility_services', message)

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
        self.hook('PreToolUse', f'adb -s {PIXEL} shell input tap 1 1')
        self.pixel.settings['system/accelerometer_rotation'] = '1'
        self.hook('PreToolUse', f'adb -s {PIXEL_MDNS} shell input tap 1 1')

        self.assertEqual(self.hook('Stop')[0], 2)

    def test_baseline_follows_the_phone_to_a_new_wireless_serial(self):
        self.hook('PreToolUse', f'adb -s {PIXEL} shell input tap 1 1')
        self.pixel.settings['system/accelerometer_rotation'] = '1'
        del self.adb.phones[PIXEL]
        self.hook('PreToolUse', f'adb -s {PIXEL_MDNS} shell input tap 1 1')

        status, message = self.hook('Stop')

        self.assertEqual(status, 2)
        self.assertIn(f'restore -s {PIXEL_MDNS}', message)

    def test_hook_never_reads_a_phone_the_command_does_not_target(self):
        self.hook('PreToolUse', f'adb -s {PIXEL} shell input tap 1 1')
        self.hook('PreToolUse', 'adb devices -l')
        self.hook('PreToolUse', 'git log --grep adb')
        self.hook('Stop')

        self.assertEqual(self.touched(POCO), [])

    def test_stop_loop_guard_and_disconnected_phone_do_not_block(self):
        self.hook('PreToolUse', f'adb -s {PIXEL} shell input tap 1 1')
        self.pixel.settings['system/accelerometer_rotation'] = '1'

        self.assertEqual(self.hook('Stop', stop_hook_active=True)[0], 0)
        self.adb.phones = {POCO: self.poco}
        status, message = self.hook('Stop')
        self.assertEqual(status, 0)
        self.assertIn('not connected', message)

    def test_serial_from_environment_prefix(self):
        self.hook('PreToolUse', f'ANDROID_SERIAL={PIXEL} adb shell input tap 1 1')

        self.assertEqual(len(list(Path(self.dir.name).iterdir())), 1)

    def test_muting_then_restoring_the_volume_also_unmutes(self):
        self.hook('PreToolUse', f'adb -s {PIXEL} shell cmd audio set-volume 3 0')
        self.pixel.speaker, self.pixel.muted = 0, True

        self.assertIn("audio/music_muted: was 'false', now 'true'", self.hook('Stop')[1])
        self.assertEqual(device_settings.restore(PIXEL, out=io.StringIO()), 0)
        self.assertEqual((self.pixel.speaker, self.pixel.muted), (11, False))

    def test_serial_from_a_shell_variable_in_the_same_command(self):
        self.hook('PreToolUse', f'S={PIXEL}; adb -s $S shell settings put system user_rotation 1')
        self.hook('PreToolUse', f'export S={PIXEL_MDNS} && adb -s "${{S}}" shell input tap 1 1')

        self.assertEqual(len(list(Path(self.dir.name).iterdir())), 1)
        self.assertEqual(json.loads(next(Path(self.dir.name).iterdir()).read_text())['serials'], [PIXEL, PIXEL_MDNS])

    def test_loop_variable_does_not_guess_a_phone(self):
        self.hook('PreToolUse', f'for s in {PIXEL} {POCO}; do adb -s $s shell getprop; done')

        self.assertEqual(self.touched(POCO), [])
        self.assertEqual(list(Path(self.dir.name).iterdir()), [])

    def test_codex_shares_the_claude_code_protocol(self):
        payload = {'hook_event_name': 'PreToolUse', 'tool_name': 'Bash', 'turn_id': 't',
                   'tool_input': {'command': f'adb -s {PIXEL} shell input tap 1 1'}}
        device_settings.run_hook(json.dumps(payload), 'codex', stdout=io.StringIO(), stderr=io.StringIO())
        self.pixel.settings['system/accelerometer_rotation'] = '1'
        err = io.StringIO()

        status = device_settings.run_hook(json.dumps({'hook_event_name': 'Stop', 'stop_hook_active': False}),
                                          'codex', stdout=io.StringIO(), stderr=err)

        self.assertEqual(status, 2)
        self.assertIn('accelerometer_rotation', err.getvalue())

    def test_antigravity_keeps_the_agent_going_until_restored(self):
        self.assertEqual(self.agy('PreToolUse', f'adb -s {PIXEL} shell input tap 1 1'), (0, {'decision': 'allow'}))
        self.pixel.settings['secure/enabled_accessibility_services'] = 'null'

        status, decision = self.agy('Stop', fullyIdle=True)

        self.assertEqual((status, decision['decision']), (0, 'continue'))
        self.assertIn('enabled_accessibility_services', decision['reason'])
        self.assertEqual(self.agy('Stop', fullyIdle=True, continuationActive=True), (0, {}))
        device_settings.restore(PIXEL, out=io.StringIO())
        self.assertEqual(self.agy('Stop', fullyIdle=True), (0, {}))

    def test_antigravity_ignores_tools_other_than_run_command(self):
        payload = {'hookEventName': 'PreToolUse', 'toolCall': {'name': 'view_file', 'args': {'CommandLine': f'adb -s {PIXEL} shell'}}}
        out = io.StringIO()

        device_settings.run_hook(json.dumps(payload), 'agy', stdout=out, stderr=io.StringIO())

        self.assertEqual(json.loads(out.getvalue()), {'decision': 'allow'})
        self.assertEqual(list(Path(self.dir.name).iterdir()), [])


if __name__ == '__main__':
    unittest.main()

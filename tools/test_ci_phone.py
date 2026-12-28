import os
import shlex
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from subprocess import run as subprocess_run
from unittest import mock

import phone


def node(children='', **attrs):
    defaults = {'text': '', 'content-desc': '', 'clickable': 'false', 'checkable': 'false', 'checked': 'false',
                'scrollable': 'false', 'bounds': '[0,0][10,10]'}
    defaults.update({key.replace('_', '-'): value for key, value in attrs.items()})
    attributes = ' '.join(f'{key}="{value}"' for key, value in defaults.items())
    return f'<node {attributes}>{children}</node>'


# Shapes copied from a Pixel 8 dump of Settings and the song sheet.
SETTINGS = '<?xml version="1.0"?><hierarchy rotation="0">' + node(
    node(node(text='Blur', bounds='[179,312][259,375]'), clickable='true', checkable='true', checked='true',
         bounds='[42,300][1038,480]')
    + node(node(text='Frosted', bounds='[166,734][303,787]'), clickable='true', checkable='true', checked='true')
    + node(node(text='Tinted', bounds='[483,734][597,787]'), clickable='true', checkable='true')
    + node(text='Play next', bounds='[460,1632][620,1685]')
    + node(text='Play', bounds='[169,1632][243,1685]')
    + node(content_desc='Next track', clickable='true', bounds='[861,1948][987,2074]'),
    scrollable='true', bounds='[0,143][1080,2400]') + '</hierarchy>'


class ParseNodesTest(unittest.TestCase):
    def setUp(self):
        self.nodes = phone.parse_nodes(SETTINGS)

    def test_label_takes_the_toggle_state_of_its_row(self):
        blur = phone.find(self.nodes, 'Blur')
        self.assertTrue(blur['checked'])
        self.assertTrue(blur['clickable'])
        self.assertIn('checked', phone.describe(0, blur))

    def test_unchecked_choice_says_so(self):
        self.assertIn('unchecked', phone.describe(0, phone.find(self.nodes, 'Tinted')))

    def test_exact_label_beats_a_longer_one_listed_first(self):
        self.assertEqual(phone.find(self.nodes, 'Play')['bounds'], (169, 1632, 243, 1685))

    def test_substring_matches_description(self):
        self.assertEqual(phone.find(self.nodes, 'next track')['desc'], 'Next track')

    def test_exact_refuses_substrings(self):
        self.assertIsNone(phone.find(self.nodes, 'Frost', exact=True))

    def test_a_switch_no_label_belongs_to_is_still_listed_with_its_state(self):
        nodes = phone.parse_nodes('<hierarchy>' + node(text='Beat reactive') + node(checkable='true', checked='true')
                                  + '</hierarchy>')
        self.assertIn('(switch with no label)  checked', phone.describe(1, nodes[1]))
        self.assertEqual(sum('no label' in phone.describe(0, each) for each in self.nodes), 0)

    def test_scroll_area_is_listed_without_a_label(self):
        self.assertIn('(scroll area)', phone.describe(0, self.nodes[0]))


class DeviceModelsTest(unittest.TestCase):
    def test_models_come_from_the_listing(self):
        listing = ('List of devices attached\n'
                   'adb-3922-x._adb-tls-connect._tcp device product:shiba model:Pixel_8 device:shiba transport_id:1\n'
                   '192.168.1.5:5555 offline\n'
                   '192.168.1.7:41263 device product:surya model:M2007J20CG transport_id:9\n')
        self.assertEqual(phone.device_models(listing),
                         [('adb-3922-x._adb-tls-connect._tcp', 'Pixel 8'), ('192.168.1.7:41263', 'M2007J20CG')])

    def test_devices_never_opens_a_shell(self):
        listing = 'List of devices attached\npixel device model:Pixel_8\npoco device model:M2007J20CG\n'
        with mock.patch('sys.argv', ['phone.py', 'devices']), \
                mock.patch.object(phone.device_settings, 'connected', return_value=['pixel', 'poco']), \
                mock.patch.object(phone.subprocess, 'run', return_value=mock.Mock(stdout=listing)) as run, \
                mock.patch.object(phone, 'adb') as adb, mock.patch('builtins.print'):
            self.assertEqual(phone.main(), 0)
        adb.assert_not_called()
        self.assertEqual(run.call_args[0][0], ['adb', 'devices', '-l'])


@mock.patch.dict(os.environ, {'ANDROID_SERIAL': ''})
class PickSerialTest(unittest.TestCase):
    def test_never_guesses_between_two_phones(self):
        with self.assertRaises(phone.PhoneError):
            phone.pick_serial(None, ['pixel', 'poco'])

    def test_only_phone_is_used(self):
        self.assertEqual(phone.pick_serial(None, ['pixel']), 'pixel')

    def test_named_phone_must_be_connected(self):
        with self.assertRaises(phone.PhoneError):
            phone.pick_serial('pixel', ['poco'])


class BaselineTest(unittest.TestCase):
    """UiAutomator switches the Accessibility Menu off, so a baseline must exist before any command reads the screen."""

    def run_phone(self, *argv, known=False):
        with mock.patch('sys.argv', ['phone.py', '-s', 'pixel', *argv]), \
                mock.patch.object(phone.device_settings, 'connected', return_value=['pixel']), \
                mock.patch.object(phone.device_settings, 'known_serial', return_value=known), \
                mock.patch.object(phone.device_settings, 'save') as save, \
                mock.patch.object(phone.device_settings, 'restore', return_value=0) as restore, \
                mock.patch.object(phone, 'dump', return_value=SETTINGS), \
                mock.patch.object(phone, 'doctor', return_value=0), \
                mock.patch.object(phone, 'claim'), \
                mock.patch('builtins.print'):
            status = phone.main()
        return status, save, restore

    def test_reading_the_screen_saves_a_baseline_first(self):
        status, save, _ = self.run_phone('ui')
        self.assertEqual(status, 0)
        save.assert_called_once_with('pixel')

    def test_doctor_stays_read_only(self):
        _, save, _ = self.run_phone('doctor')
        save.assert_not_called()

    def test_restore_without_a_baseline_fails_loudly(self):
        status, save, restore = self.run_phone('restore')
        self.assertEqual(status, 1)
        restore.assert_not_called()
        save.assert_not_called()

    def test_restore_with_a_baseline_restores(self):
        status, _, restore = self.run_phone('restore', known=True)
        self.assertEqual(status, 0)
        restore.assert_called_once_with('pixel')


class LeaseTest(unittest.TestCase):
    """Two scripts on one phone spoil each other's run, and the first is easy to miss once its tool call has timed out."""

    CLAIM = "import sys; sys.path.insert(0, sys.argv[1]); import phone; phone.claim('pixel', wait=0)"

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.env = {**os.environ, 'MUON_DEVICE_SETTINGS_DIR': folder.name}

    def command(self):
        return [sys.executable, '-c', self.CLAIM, str(Path(phone.__file__).parent)]

    def try_from_another_command(self):
        return subprocess_run(self.command(), capture_output=True, text=True, env=self.env, start_new_session=True)

    def test_a_second_script_is_refused_until_the_first_ends(self):
        step = ' '.join(shlex.quote(part) for part in self.command())
        script = subprocess.Popen(['sh', '-c', f'{step} && {step} && echo twice; sleep 60'], stdout=subprocess.PIPE,
                                  text=True, env=self.env, start_new_session=True)
        try:
            self.assertEqual(script.stdout.readline(), 'twice\n')
            refused = self.try_from_another_command()
            self.assertNotEqual(refused.returncode, 0)
            self.assertIn('still driving this phone', refused.stderr)
        finally:
            os.killpg(script.pid, 9)
            script.wait()
            script.stdout.close()
        self.assertEqual(self.try_from_another_command().returncode, 0)

    def test_an_idle_terminal_does_not_hold_the_phone(self):
        with mock.patch.dict(os.environ, self.env):
            phone.claim('pixel')
            with mock.patch.object(phone.time, 'time', return_value=phone.time.time() + phone.LEASE_IDLE + 1), \
                    mock.patch.object(phone.os, 'getsid', return_value=1):
                phone.claim('pixel', wait=0)


class UntuckTest(unittest.TestCase):
    def untuck(self, *labels, tucked=None):
        tree = ('<hierarchy rotation="0">' + ''.join(node(text=label) for label in labels)
                + (node(content_desc=tucked, clickable='true', bounds='[94,2142][251,2299]') if tucked else '')
                + node(content_desc='Mini-player, Myself', bounds='[272,2134][997,2307]') + '</hierarchy>')
        with mock.patch.object(phone, 'dump', return_value=tree), mock.patch.object(phone, 'shell') as shell, \
                mock.patch('builtins.print'):
            phone.untuck('pixel', phone.CANARY)
        return shell.call_args.args[1] if shell.called else None

    def test_the_tucked_tab_is_tapped_and_not_the_page_title(self):
        self.assertIn('input tap 172 2220', self.untuck('Library', 'Songs', tucked='Library'))
        self.assertIn('input tap 172 2220', self.untuck('Settings', 'Connection', tucked='Settings'))

    def test_visible_tabs_are_left_alone(self):
        self.assertIsNone(self.untuck('Library', 'Library', 'Search', 'Settings'))

    def test_a_screen_without_tabs_is_reported(self):
        with self.assertRaises(phone.PhoneError):
            self.untuck('Now Playing')


class InputGuardTest(unittest.TestCase):
    """Touches run in a real shell with a stand-in phone, so the guard itself is what is tested."""

    def act(self, focus, script='input tap 1 2', package=phone.CANARY, behind='com.example.home/x.Home'):
        with tempfile.TemporaryDirectory() as directory:
            for name, body in {'dumpsys': f"echo '  mCurrentFocus=Window{{9b5a290 u0 {focus}}}'; echo '  mFocusedApp=ActivityRecord{{2315 u0 {behind} t5203}}'", 'input': f'echo "$@" >> {directory}/sent'}.items():
                tool = Path(directory, name)
                tool.write_text(f'#!/bin/sh\n{body}\n')
                tool.chmod(0o755)

            def run(args, **_):
                return subprocess_run(['sh', '-c', args[-1]], capture_output=True, text=True, env={'PATH': f'{directory}:{os.environ["PATH"]}'})

            with mock.patch.object(phone.subprocess, 'run', run):
                try:
                    phone.act('pixel', package, script)
                    problem = None
                except phone.PhoneError as error:
                    problem = str(error)
            sent = Path(directory, 'sent')
            return problem, sent.read_text().split('\n')[:-1] if sent.exists() else []

    def test_touches_reach_muon_and_its_permission_dialog(self):
        for focus in (f'{phone.CANARY}/dev.avery.muon.MainActivity', 'com.google.android.permissioncontroller/x.GrantPermissionsActivity'):
            self.assertEqual(self.act(focus), (None, ['tap 1 2']))

    def test_nothing_is_sent_to_the_users_own_screens(self):
        for focus in ('com.google.android.apps.nexuslauncher/x.NexusLauncherActivity', 'NotificationShade',
                      'dev.avery.muon/dev.avery.muon.MainActivity', 'com.example.dev.avery.muon.canary/x.Main'):
            with self.subTest(focus):
                problem, sent = self.act(focus, 'input swipe 1 2 3 4; sleep 0; input tap 5 6')
                self.assertIn('not in front', problem)
                self.assertEqual(sent, [])

    def test_a_menu_counts_as_the_app_behind_it(self):
        for behind, reaches in ((phone.CANARY + '/dev.avery.muon.MainActivity', True), ('com.example.game/x.Main', False),
                                ('dev.avery.muon/dev.avery.muon.MainActivity', False)):
            with self.subTest(behind):
                problem, sent = self.act('Pop-Up Window', behind=behind)
                self.assertEqual((problem is None, bool(sent)), (reaches, reaches))

    def test_launch_asks_before_covering_another_app(self):
        with mock.patch.object(phone, 'focused_package', return_value='com.example.game'), \
                mock.patch.object(phone, 'home_package', return_value='com.example.home'), \
                mock.patch.object(phone, 'shell') as shell:
            with self.assertRaisesRegex(phone.PhoneError, 'ask before'):
                phone.launch('pixel', phone.CANARY)
        shell.assert_not_called()


class MediaTest(unittest.TestCase):
    """Playback goes to Muon's own session, never as a media key KDE Connect could pass to the desktop."""

    def media(self, action, muted='true', problem=None, playing=()):
        with mock.patch.object(phone, 'shell', return_value=muted), mock.patch('builtins.print'), \
                mock.patch.object(phone.device_settings, 'media_command', return_value=problem) as send, \
                mock.patch.object(phone.device_settings, 'playing_packages', return_value=set(playing)):
            try:
                return phone.media('pixel', phone.CANARY, action), send
            except phone.PhoneError as error:
                return str(error), send

    def test_play_needs_media_muted(self):
        result, send = self.media('play', muted='false')
        self.assertIn('not muted', result)
        send.assert_not_called()

    def test_play_and_pause_check_that_they_took(self):
        self.assertEqual(self.media('play', playing=[phone.CANARY])[0], 0)
        self.assertEqual(self.media('pause', muted='false')[0], 0)
        self.assertIn('did not play', self.media('play')[0])

    def test_a_shared_session_tag_is_reported_not_guessed(self):
        listing = ('Sessions:\n  tag=androidx.media3.session.id., package=dev.avery.muon\n'
                   '  tag=androidx.media3.session.id., package=dev.avery.muon.canary\n')
        with mock.patch.object(phone.device_settings, 'run_adb', return_value=listing) as adb:
            self.assertIn('share one session tag', phone.device_settings.media_command('pixel', phone.CANARY, 'play'))
        adb.assert_called_once()


if __name__ == '__main__':
    unittest.main()

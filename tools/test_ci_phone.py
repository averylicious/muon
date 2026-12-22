import os
import unittest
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


if __name__ == '__main__':
    unittest.main()

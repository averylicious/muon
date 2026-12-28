import tempfile
import unittest
from pathlib import Path

import check_overbuilding


class OverbuildingTest(unittest.TestCase):
    def found(self, **files):
        with tempfile.TemporaryDirectory() as folder:
            main = Path(folder) / 'app' / 'src' / 'main'
            main.mkdir(parents=True)
            (main / 'AndroidManifest.xml').write_text('<service android:name=".MuonDownloadService" />')
            for name, text in files.items():
                (main / f'{name}.kt').write_text(text)
            return [message for _, _, message in check_overbuilding.problems(Path(folder))]

    def test_code_only_tests_use_fails(self):
        code = '''/** [removeRetriedNow] drops a retried copy. */
internal fun removeRetriedNow(context: Context) = 1
internal fun List<Song>.total() = size
internal class Queue(songs: List<Song>) { val length = songs.total() }
fun start() = Queue(emptyList()).length
class MuonDownloadService { override fun onCreate() = start() }
'''
        messages = self.found(OfflineStore=code)
        self.assertEqual(len(messages), 1, messages)
        self.assertIn('uses removeRetriedNow', messages[0])

    def test_a_second_place_that_opens_storage_fails(self):
        for call in ('SQLiteDatabase.openOrCreateDatabase(file, null)', 'SQLiteDatabase.openDatabase(path, null, 0)',
                     'SimpleCache(folder, NoOpCacheEvictor(), database)', 'StandaloneDatabaseProvider(context)'):
            with self.subTest(call):
                code = f'class MuonDownloadService {{ init {{ {call} }} }}'
                self.assertIn('ask the user first', ' '.join(self.found(PartitionSaveJournal=code)))
                self.assertEqual(self.found(OfflineShelves=code), [])

    def test_overflow_arithmetic_fails(self):
        for line in ('if (duration > Long.MAX_VALUE - total) return', 'if (seconds > Long.MAX_VALUE / RATE) return',
                     'Math.addExact(written, count)'):
            with self.subTest(line):
                self.assertIn('plain + and *', ' '.join(self.found(QueueModel=f'class MuonDownloadService {{ init {{ {line} }} }}')))

    def test_the_largest_number_as_a_plain_argument_passes(self):
        self.assertEqual(self.found(SavedAudio='class MuonDownloadService { init { cached(key, 0, Long.MAX_VALUE) } }'), [])

    def test_a_sentence_for_each_option_fails(self):
        app = '''class MuonDownloadService { init { label(Backdrop.Hills); note(Backdrop.Hills) } }
enum class Backdrop { Topo, Hills }
fun label(it: Backdrop) = backdropLabel(it)
internal fun backdropLabel(style: Backdrop): String = when (style) {
    Backdrop.Topo -> "Topo"
    Backdrop.Hills -> "Hills"
}
internal fun note(style: Backdrop): %s = when (style) {
    Backdrop.Topo -> %s
    Backdrop.Hills -> %s
}
'''
        captions = app % ('String', '"Contour lines that drift"', '"Ripples out with the beat"')
        self.assertIn('Backdrop has labels', ' '.join(self.found(Appearance=captions)))
        self.assertEqual(self.found(Appearance=app % ('String?', 'null', '"Uses more battery"')), [])


if __name__ == '__main__':
    unittest.main()

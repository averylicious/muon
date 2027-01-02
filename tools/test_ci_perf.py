"""What tools/perf.py makes of a phone's frame list, and when it calls two builds different. No phone needed."""
import unittest

import perf

HEADS = 'Flags,IntendedVsync,InputEventId,HandleInputStart,FrameDeadline,SyncQueued,SwapBuffers,FrameCompleted,GpuCompleted,'


def line(start, work, drawn, deadline=16, flags=0):
    ms = 1_000_000
    swap = start + work + 1
    return ','.join(str(v) for v in (flags, start * ms, 0, start * ms, (start + deadline) * ms, (start + work) * ms, swap * ms,
                                     (start + work + drawn) * ms, (swap + drawn) * ms)) + ','


class Perf(unittest.TestCase):
    def test_reads_whole_frames_only_and_in_order(self):
        text = '\n'.join(['---PROFILEDATA---', HEADS, line(20, 4, 3), line(0, 2, 3), line(40, 2, 3, flags=1), '---PROFILEDATA---'])
        self.assertEqual([f['IntendedVsync'] for f in perf.frames(text)], [0, 20_000_000])

    def test_sums_up_a_gesture(self):
        sums = perf.summed_up(perf.frames('\n'.join([HEADS, line(0, 2, 3), line(20, 4, 3), line(40, 15, 9)])))
        self.assertEqual((sums['frames'], sums['late'], sums['ui_ms'], sums['ui_worst_ms'], sums['ui_total_ms']), (3, 1, 4, 15, 21))

    def test_a_frame_waiting_for_the_one_before_is_not_charged_for_it(self):
        # The second is swapped at 13 ms, but the first is on the graphics chip until 33 ms.
        sums = perf.summed_up(perf.frames('\n'.join([HEADS, line(0, 2, 30), line(10, 2, 24)])))
        self.assertEqual(sums['gpu_ms'], 4)

    def test_only_sides_that_do_not_overlap_differ(self):
        six = [10, 11, 12, 10, 11, 12]
        self.assertEqual(perf.verdict(six, [n - 3 for n in six]), 'better')
        self.assertEqual(perf.verdict(six, [n + 3 for n in six]), 'worse')
        self.assertEqual(perf.verdict(six, [n - 2 for n in six]), 'same')

    def test_a_few_samples_count_only_when_they_are_far_apart(self):
        self.assertEqual(perf.verdict([421, 399, 398], [372, 362, 354]), 'same')
        self.assertEqual(perf.verdict([14.99, 14.96, 14.99], [13.53, 13.46, 13.49]), 'better')

    def test_too_few_samples_or_too_small_a_step_say_nothing(self):
        self.assertEqual(perf.verdict([10, 11], [1, 2]), 'same')
        self.assertEqual(perf.verdict([100, 101, 102], [97.9, 98.5, 99]), 'same')

    def test_a_swipe_that_missed_is_not_a_fast_scroll(self):
        samples = [{'frames': 120}, {'frames': 118}, {'frames': 11}, {'frames': 120}]
        self.assertEqual([s['frames'] for s in perf.moved(samples)], [120, 118, 120])
        self.assertEqual(perf.moved([{'start_ms': 300}]), [{'start_ms': 300}])


if __name__ == '__main__':
    unittest.main()

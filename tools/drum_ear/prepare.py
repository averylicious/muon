"""prepare.py <songs> <work> [--clips 160]: cuts clips, separates their drums, and writes what train.py learns from."""
import argparse
import random
import subprocess
import zlib
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path

import numpy as np
import scipy.signal
import soundfile
import torch

from ear import HOP, KINDS, RATE, features

STEP = 220
LISTEN_FOR = {'kick': (35, 115), 'snare': (180, 5000), 'hat': (7000, 16000)}
AUDIO = {'.flac', '.mp3', '.m4a', '.ogg', '.opus', '.wav'}
MIXES = ('as it is', 'remixed', 'remixed with notes', 'remixed with silences', 'without drums', 'notes instead of drums')


def cut(songs, work, count):
    """30 s from somewhere in each song, at most two songs an artist, the same ones every time."""
    files = sorted(path for path in songs.rglob('*') if path.suffix.lower() in AUDIO)
    random.Random(5).shuffle(files)
    taken, chosen = {}, []
    for path in files:
        artist = path.name.split(' - ')[0].split(',')[0].lower()
        taken[artist] = taken.get(artist, 0) + 1
        if taken[artist] <= 2:
            chosen.append(path)
    for i, path in enumerate(chosen[:count]):
        clip = work / 'clips' / f'{i:03}.wav'
        if clip.exists():
            continue
        length = float(subprocess.run(['ffprobe', '-v', 'error', '-show_entries', 'format=duration', '-of', 'csv=p=0', path],
                                      capture_output=True, text=True, check=True).stdout)
        if length >= 60:
            start = random.Random(i).uniform(.1, .75) * (length - 30)
            subprocess.run(['ffmpeg', '-v', 'error', '-y', '-ss', str(start), '-t', '30', '-i', path, '-map', '0:a', '-ac', '2',
                            '-ar', str(RATE), clip], check=True)


def separate(work):
    from demucs.apply import apply_model
    from demucs.pretrained import get_model
    device = 'cuda' if torch.cuda.is_available() else 'cpu'
    model = get_model('htdemucs').models[0].to(device).eval()
    for clip in sorted((work / 'clips').glob('*.wav')):
        out = work / 'drums' / clip.name
        if out.exists():
            continue
        sound = torch.tensor(soundfile.read(clip, dtype='float32')[0].T)
        middle, spread = sound.mean(), sound.mean(0).std() + 1e-6
        with torch.no_grad(), torch.autocast(device, enabled=device == 'cuda'):
            parts = apply_model(model, ((sound - middle) / spread)[None], device=device, overlap=.1, shifts=0)[0]
        drums = parts[model.sources.index('drums')] * spread
        soundfile.write(out, drums.T.float().cpu().numpy(), RATE, subtype='FLOAT')
        print(out, flush=True)


def loudness(sound, low, high):
    band = scipy.signal.sosfiltfilt(scipy.signal.butter(3, [low, high], 'bandpass', fs=RATE, output='sos'), sound) ** 2
    steps = band[:len(band) // STEP * STEP].reshape(-1, STEP).mean(1)
    width = 5 if high < 200 else 3
    return 10 * np.log10(np.convolve(steps, np.ones(width) / width, 'same') + 1e-9)


def hits(drums, mix):
    """(seconds, dB against the kind's loud hits, dB against the full mix) of every sharp rise in the separated drums."""
    found = {}
    for kind, (low, high) in LISTEN_FOR.items():
        alone, among = loudness(drums, low, high), loudness(mix, low, high)
        rise = np.zeros_like(alone)
        for back in range(1, 13):
            rise[12:] = np.maximum(rise[12:], alone[12:] - alone[12 - back:-back])
        loud = np.percentile(alone, 98)
        found[kind] = []
        for i in scipy.signal.find_peaks(rise, height=9, distance=int(.07 * RATE / STEP))[0]:
            height = alone[i:i + 10].max()
            audible = height - among[i:i + 10].max()
            if height > loud - 20 and audible > -14:
                first = max(1, i - 8)
                steepest = first + np.argmax(np.diff(alone[first - 1:i + 3]))
                found[kind].append((steepest * STEP / RATE, height - loud, audible))
    return found


def lesson(found, rows):
    """What to answer in each row, and how much each answer counts: hits too faint to be sure of count for nothing."""
    answers = np.zeros((rows, len(KINDS)), np.float32)
    counts = np.ones((rows, len(KINDS)), np.float32)
    near = lambda at, others: any(abs(at - other[0]) < .045 for other in others)
    kicks = found['kick']
    snares = [hit for hit in found['snare'] if hit[1] > -11 and hit[2] > -7]
    sure = {
        'kick': lambda hit: hit[1] > -11 and hit[2] > -7,
        'snare': lambda hit: hit in snares and not near(hit[0], kicks),
        'hat': lambda hit: hit[1] > -15 and hit[2] > -6 and not near(hit[0], kicks) and not near(hit[0], snares),
    }
    for column, kind in enumerate(KINDS):
        for hit in found[kind]:
            row = int(hit[0] * RATE / HOP)
            if not sure[kind](hit):
                counts[max(0, row - 2):row + 3, column] = 0
                continue
            for beside, answer in ((-1, .35), (0, 1), (1, .35)):
                if 0 <= row + beside < rows:
                    answers[row + beside, column] = max(answers[row + beside, column], answer)
    return answers, counts


def notes(length, chance):
    """A made-up bass line or row of plucks: sharp starts that are no drum."""
    sound = np.zeros(length, np.float32)
    step = chance.choice([.125, .167, .25, .375, .5]) * chance.uniform(.8, 1.25)
    base = chance.choice([41, 49, 55, 65, 82, 110, 165, 220, 330, 440, 880]) * chance.uniform(.95, 1.05)
    dullness, attack, decay = chance.uniform(.8, 2.5), chance.uniform(.002, .02), chance.uniform(.06, .6)
    at = 0.
    while at * RATE < length - RATE:
        if chance.rand() < .8:
            size = int(min(step * chance.uniform(.6, 1.8), 1) * RATE)
            t = np.arange(size) / RATE
            pitch = base * 2 ** (chance.choice([0, 0, 3, 5, 7, 10, 12]) / 12)
            note = sum(np.sin(2 * np.pi * pitch * h * t + chance.uniform(0, 6)) / h ** dullness
                       for h in range(1, 1 + int(min(12, 12_000 / pitch))))
            note *= np.minimum(1, t / attack) * np.exp(-t / decay) * np.minimum(1, (size / RATE - t) / .012)
            sound[int(at * RATE):int(at * RATE) + size] += note.astype(np.float32)
        at += step
    return sound / (np.abs(sound).max() + 1e-6) * 10 ** (chance.uniform(-20, -4) / 20)


def teach(clip):
    out = clip.parent.parent / 'lessons' / f'{clip.stem}.npz'
    if out.exists():
        return
    torch.set_num_threads(1)
    chance = np.random.RandomState(zlib.crc32(clip.stem.encode()) % 2 ** 31)
    mix, drums = (soundfile.read(clip.parent.parent / part / clip.name, dtype='float32')[0].mean(1) for part in ('clips', 'drums'))
    length = min(len(mix), len(drums))
    mix, drums = mix[:length], drums[:length]
    rest = mix - drums
    lessons = {}
    for i, kind in enumerate(MIXES):
        gain = 1. if i == 0 else 0. if i >= 4 else 10 ** (chance.uniform(-5, 4) / 20)
        hit, sound = drums * gain, rest + drums * gain
        if kind == 'remixed with notes' or kind == 'without drums' and chance.rand() < .5:
            sound = sound + notes(length, chance)
        if kind == 'notes instead of drums':
            sound = notes(length, chance)
        if i:
            sound = np.tanh(sound * chance.uniform(.8, 2))
        if kind == 'remixed with silences':
            start, gap = chance.randint(0, 2 * RATE), chance.randint(10 * RATE, 25 * RATE)
            for part in (sound, hit):
                part[:start] = 0
                part[gap:gap + RATE] = 0
        decibels = lambda part: 10 * np.log10((part ** 2).mean() + 1e-9)
        found = hits(hit, sound) if decibels(hit) - decibels(sound) > -22 else {name: [] for name in KINDS}
        rows = features(torch.tensor(sound, dtype=torch.float32)).numpy()
        answers, counts = lesson(found, len(rows))
        lessons |= {f'{i}_L': rows.astype(np.float16), f'{i}_y': answers, f'{i}_w': counts}
    unfinished = out.with_suffix('.part')
    with open(unfinished, 'wb') as file:
        np.savez(file, **lessons)
    unfinished.rename(out)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('songs', type=Path)
    parser.add_argument('work', type=Path)
    parser.add_argument('--clips', type=int, default=160)
    args = parser.parse_args()
    for folder in ('clips', 'drums', 'lessons'):
        (args.work / folder).mkdir(parents=True, exist_ok=True)
    cut(args.songs, args.work, args.clips)
    separate(args.work)
    with ProcessPoolExecutor(6) as pool:
        list(pool.map(teach, sorted((args.work / 'clips').glob('*.wav'))))

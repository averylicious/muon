"""train.py <work> <ear.pt> [--steps 3000]: teaches the ear from prepare.py's lessons, a tenth of the clips held out."""
import argparse
from pathlib import Path

import numpy as np
import torch
import torch.nn.functional as F

from ear import KINDS, Ear

STRETCH = 512
BATCH = 64
# The start of a stretch has too little before it to be judged.
WARM_UP = 60
# prepare.py's mixes, those with bass notes and without drums twice: a kick is easy to find and hard to tell.
MIXES = (0, 1, 2, 2, 3, 4, 4, 5, 5)

parser = argparse.ArgumentParser()
parser.add_argument('work', type=Path)
parser.add_argument('out')
parser.add_argument('--steps', type=int, default=3000)
parser.add_argument('--seed', type=int, default=1)
parser.add_argument('--width', type=int, default=32)
args = parser.parse_args()
torch.manual_seed(args.seed)
device = 'cuda' if torch.cuda.is_available() else 'cpu'


def lessons(path, mixes):
    with np.load(path) as saved:
        return [[torch.tensor(saved[f'{mix}_{part}'].astype(np.float32), device=device) for part in 'Lyw'] for mix in mixes]


clips = sorted((args.work / 'lessons').glob('*.npz'))
held_out = [lessons(path, [0])[0] for path in clips[::10]]
taught = [lessons(path, range(max(MIXES) + 1)) for i, path in enumerate(clips) if i % 10]
ear = Ear(args.width).to(device)
# The average of the last thousand steps or so, which varies far less between runs than the last step does.
steady = torch.optim.swa_utils.AveragedModel(ear, multi_avg_fn=torch.optim.swa_utils.get_ema_multi_avg_fn(.998), use_buffers=True)
optimizer = torch.optim.AdamW(ear.parameters(), weight_decay=1e-3)
pace = torch.optim.lr_scheduler.OneCycleLR(optimizer, 4e-3, total_steps=args.steps + 1)
# Hits are rare, so missing one costs more than a false one.
missing = torch.tensor([6., 5., 3.], device=device)


def report(step):
    steady.eval()
    right, there, said = np.zeros(3), np.zeros(3), np.zeros(3)
    for rows, answers, counts in held_out:
        with torch.no_grad():
            sure = torch.sigmoid(steady(rows[None]))[0].cpu().numpy()
        for kind in range(3):
            level = sure[:, kind]
            peaks = [i for i in range(2, len(level) - 2) if level[i] > .5 and level[i] >= level[i - 2:i + 3].max() and counts[i, kind] > 0]
            hits = np.flatnonzero(answers[:, kind].cpu().numpy() == 1)
            there[kind] += len(hits)
            said[kind] += len(peaks)
            right[kind] += sum(1 for hit in hits if peaks and min(abs(hit - peak) for peak in peaks) <= 3)
    print(step, *(f'{kind}: finds {right[i] / max(1, there[i]):.0%}, right {min(1, right[i] / max(1, said[i])):.0%}'
                  for i, kind in enumerate(KINDS)), sep='  ', flush=True)


for step in range(args.steps):
    chance = np.random.RandomState(args.seed * 100_000 + step)
    batch = []
    for i in chance.randint(0, len(taught), BATCH):
        lesson = taught[i][chance.choice(MIXES)]
        at = chance.randint(0, len(lesson[0]) - STRETCH)
        batch.append([part[at:at + STRETCH] for part in lesson])
    rows, answers, counts = (torch.stack(part) for part in zip(*batch))
    # Other loudnesses and other mixing desks.
    rows = rows + torch.randn(BATCH, 1, 1, device=device) * .15 + torch.randn(BATCH, 1, rows.shape[2], device=device) * .08
    counts[:, :WARM_UP] = 0
    loss = (F.binary_cross_entropy_with_logits(ear(rows), answers, pos_weight=missing, reduction='none') * counts).mean()
    optimizer.zero_grad()
    loss.backward()
    optimizer.step()
    pace.step()
    steady.update_parameters(ear)
    if step % 500 == 499:
        report(step + 1)
torch.save({'width': ear.width, 'layers': ear.layers, 'state': steady.module.cpu().state_dict()}, args.out)

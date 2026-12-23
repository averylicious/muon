"""What the ear hears and how it is built. DrumEar.kt computes the same, one sample at a time."""
import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F

RATE = 44_100
HOP = 441
WINDOW = 2048
BANDS = 36
KINDS = ('kick', 'snare', 'hat')
# (kernel, dilation, frames of the future it may use) of each layer.
LAYERS = ((3, 1, 1), (5, 1, 2), (5, 2, 2), (5, 4, 0), (5, 8, 0), (5, 16, 0))


def band_shares():
    """Triangles evenly spaced on a scale that is linear under 300 Hz and logarithmic above."""
    place = lambda hz: hz / 300 if hz < 300 else 1 + np.log(hz / 300) * 1.25
    at = np.linspace(place(30.), place(15_000.), BANDS + 2)
    edges = np.where(at < 1, at * 300, 300 * np.exp((at - 1) / 1.25))
    bins = np.arange(WINDOW // 2 + 1) * RATE / WINDOW
    shares = np.zeros((BANDS, len(bins)))
    for i in range(BANDS):
        low, middle, high = edges[i:i + 3]
        shares[i] = np.clip(np.minimum((bins - low) / (middle - low), (high - bins) / (high - middle)), 0, None)
        shares[i] /= shares[i].sum()
    return torch.tensor(shares.astype(np.float32))


def features(mono):
    """One row of bands every 10 ms, centred on the middle of its hop, against a 3 s average of the rows before it."""
    padded = F.pad(mono, (WINDOW // 2 - HOP // 2, WINDOW // 2))
    spectrum = torch.fft.rfft(padded.unfold(-1, WINDOW, HOP) * torch.hann_window(WINDOW)).abs() ** 2
    rows = torch.log(spectrum * 16 / WINDOW ** 2 @ band_shares().T + 1e-7)
    means = rows.mean(-1).numpy()
    step = 1 - np.exp(-HOP / RATE / 3)
    levels = np.empty_like(means)
    level = means[0]
    for i, mean in enumerate(means):
        level += (mean - level) * max(step, 1 / (i + 1))
        levels[i] = level
    return (rows - torch.tensor(levels)[:, None]) / 3


class Ear(nn.Module):
    def __init__(self, width=32, layers=LAYERS):
        super().__init__()
        self.width, self.layers = width, layers
        self.first = nn.Conv1d(BANDS, width, 3)
        self.first_norm = nn.BatchNorm1d(width)
        self.taps = nn.ModuleList(nn.Conv1d(width, width, k, dilation=d, groups=width, bias=False) for k, d, _ in layers)
        self.mixes = nn.ModuleList(nn.Conv1d(width, width, 1) for _ in layers)
        self.norms = nn.ModuleList(nn.BatchNorm1d(width) for _ in layers)
        self.last = nn.Conv1d(width, len(KINDS), 1)
        nn.init.constant_(self.last.bias, -3.)

    def forward(self, rows):
        x = F.relu(self.first_norm(self.first(F.pad(rows.transpose(1, 2), (1, 1)))))
        for (kernel, dilation, ahead), taps, mix, norm in zip(self.layers, self.taps, self.mixes, self.norms):
            x = x + F.relu(norm(mix(taps(F.pad(x, ((kernel - 1) * dilation - ahead, ahead))))))
        return self.last(x).transpose(1, 2)


def load(path):
    saved = torch.load(path, map_location='cpu', weights_only=True)
    ear = Ear(saved['width'], [tuple(layer) for layer in saved['layers']])
    ear.load_state_dict(saved['state'])
    return ear.eval()

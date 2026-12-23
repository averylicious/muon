"""export.py <ear.pt> <drum_ear.bin>: what DrumEarWeights reads. 16-bit numbers, each block after its scale."""
import struct
import sys

import numpy as np
import torch

from ear import BANDS, load


def folded(conv, norm):
    """The layer with the normalisation that follows it worked into its numbers."""
    gain = norm.weight / torch.sqrt(norm.running_var + norm.eps)
    return conv.weight * gain[:, None, None], (conv.bias - norm.running_mean) * gain + norm.bias


ear = load(sys.argv[1])
out = bytearray(struct.pack('>iii', BANDS, ear.width, len(ear.layers)))
for layer in ear.layers:
    out += struct.pack('>iii', *layer)


def put(numbers):
    flat = numbers.detach().numpy().ravel()
    scale = float(np.abs(flat).max()) / 32767 or 1.
    out.extend(struct.pack('>f', scale) + np.round(flat / scale).astype('>i2').tobytes())


weight, bias = folded(ear.first, ear.first_norm)
put(weight.transpose(1, 2))
put(bias)
for taps, mix, norm in zip(ear.taps, ear.mixes, ear.norms):
    weight, bias = folded(mix, norm)
    put(taps.weight)
    put(weight)
    put(bias)
put(ear.last.weight)
put(ear.last.bias)
with open(sys.argv[2], 'wb') as file:
    file.write(out)
print(len(out), 'bytes')

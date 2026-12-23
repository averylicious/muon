# The drum ear

`app/src/main/resources/drum_ear.bin` holds about 11,000 numbers that let `DrumEar.kt` tell kicks, snares and hats from the bass, voices and synths around them. These scripts make it. Nothing here ships or runs in CI.

1. **Cut** 30 seconds from each of a folder of songs.
2. **Separate** the drums of each clip with Demucs (`htdemucs`; its code and its weights are MIT).
3. **Label** the hits in the separated drums by kind, and mix the clips again with louder, quieter and no drums, and with made-up bass notes.
4. **Train** a small network to find those hits in the full mix, then **export** it.

The songs, their separated drums and the clips stay on your computer. Only the network's numbers go into the app.

## Run it

It needs Python 3.11, `ffmpeg` and a few gigabytes of disk. A graphics card with 3 GB is enough, and much faster than a processor.

```sh
pip install torch==2.5.1 torchaudio==2.5.1 demucs soundfile "numpy<2" scipy
python prepare.py <folder of songs> <work folder> --clips 160
python train.py <work folder> ear.pt --seed 2
python export.py ear.pt ../../app/src/main/resources/drum_ear.bin
```

`prepare.py` keeps what it has finished, so it can be stopped and started. `train.py` holds out a tenth of the clips and prints how it does on them.

`DrumEarTest` and `PlaybackBeatTest` check the result inside the app's own code. Change `ear.py` and `DrumEar.kt` together: both work out the same spectrum.

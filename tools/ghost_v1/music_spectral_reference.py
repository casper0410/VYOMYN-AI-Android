"""Regenerate the independent synthetic spectral fixture using librosa==0.11.0.
No original song, inferred V5 parameter, or device-dependent values are used.
"""
import numpy as np
import librosa

assert librosa.__version__ == "0.11.0"
sr = 22050
t = np.arange(sr * 2) / sr
y = (.3*np.sin(2*np.pi*440*t)+.11*np.sin(2*np.pi*659.255*t))*(.25+.75*(t>=.5))
D = np.abs(librosa.stft(y,n_fft=2048,hop_length=512))**2
M = librosa.feature.melspectrogram(S=D,sr=sr,n_fft=2048,n_mels=128)
L = librosa.power_to_db(M)
C = librosa.feature.chroma_stft(S=D,sr=sr,n_fft=2048,tuning=0.0)
F = librosa.feature.mfcc(S=L,n_mfcc=12)
R = librosa.feature.rms(y=y,frame_length=2048,hop_length=512)[0]
O = librosa.onset.onset_strength(S=L,sr=sr,hop_length=512,n_fft=2048)
print(",".join(["frame","rms","onset"]+[f"c{i}" for i in range(12)]+[f"m{i}" for i in range(12)]))
for i in (0,10,21,24,40,86):
    print(str(i)+","+",".join(f"{v:.9f}" for v in [R[i],O[i],*C[:,i],*F[:,i]]))

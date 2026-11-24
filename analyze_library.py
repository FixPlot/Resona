import argparse, json, os, subprocess, sys, time
from concurrent.futures import ProcessPoolExecutor, as_completed
from pathlib import Path
import numpy as np

SR = 22050
MAJ_PROF = np.array([6.35,2.23,3.48,2.33,4.38,4.09,2.52,5.19,2.39,3.66,2.29,2.88])
MIN_PROF = np.array([6.33,2.68,3.52,5.38,2.60,3.53,2.54,4.75,3.98,2.69,3.34,3.17])
MAJ_CAM = ["8B","3B","10B","5B","12B","7B","2B","9B","4B","11B","6B","1B"]
MIN_CAM = ["5A","12A","7A","2A","9A","4A","11A","6A","1A","8A","3A","10A"]
EXTS = {".flac", ".mp3", ".m4a", ".ogg", ".opus", ".wav"}

def decode_mono(path: str) -> np.ndarray:
    cmd = ["ffmpeg", "-v", "error", "-i", path, "-vn", "-ac", "1", "-ar", str(SR), "-f", "f32le", "-"]
    p = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=45)
    if p.returncode != 0 or len(p.stdout) < SR * 4 * 10:
        return np.array([], dtype=np.float32)
    return np.frombuffer(p.stdout, dtype=np.float32)

def calc_lufs_and_cues(y: np.ndarray):
    hop = SR // 4
    n = len(y) // hop
    if n < 20:
        return -14.0, 0.0, len(y) / SR
    frames = y[:n * hop].reshape(n, hop)
    rms = np.sqrt(np.mean(frames * frames, axis=1) + 1e-12)
    db = 20.0 * np.log10(rms + 1e-9)
    peak = float(np.percentile(db, 95))
    active = rms[db > peak - 20.0]
    lufs = float(20.0 * np.log10(np.sqrt(np.mean(active * active)) + 1e-9) - 0.691) if len(active) else -14.0
    lufs = round(max(-24.0, min(-4.0, lufs)), 2)

    above_in = np.where(db > peak - 22.0)[0]
    cue_in = float(above_in[0] * 0.25) if len(above_in) else 0.0
    cue_in = round(min(cue_in, 25.0), 2)

    dur = len(y) / SR
    above_out = np.where(db > peak - 18.0)[0]
    cue_out = float(above_out[-1] * 0.25 + 0.5) if len(above_out) else dur
    cue_out = round(max(cue_in + 20.0, min(dur, max(dur - 35.0, cue_out))), 2)
    return lufs, cue_in, cue_out

def analyze_spectrum(y: np.ndarray, lufs: float):
    dur = len(y) / SR
    mid_s = int(max(0, (dur / 2.0 - 30.0)) * SR)
    seg = y[mid_s:mid_s + SR * 60]
    if len(seg) < SR * 12:
        seg = y
    n_fft, hop = 1024, 512
    frames = np.lib.stride_tricks.sliding_window_view(seg, n_fft)[::hop]
    win = np.hanning(n_fft).astype(np.float32)
    S = np.abs(np.fft.rfft(frames * win, axis=1))

    # 1. BPM через спектральный флюкс + автокорреляцию
    log_s = np.log1p(10.0 * S)
    flux = np.maximum(0.0, np.diff(log_s, axis=0)).sum(axis=1)
    flux -= np.mean(flux)
    n_ac = 1 << (len(flux) * 2 - 1).bit_length()
    F = np.fft.rfft(flux, n=n_ac)
    ac = np.fft.irfft(F * np.conj(F), n=n_ac)[:len(flux)]
    fps = SR / hop
    lo, hi = max(1, int(fps * 60.0 / 186.0)), min(len(ac) - 1, int(fps * 60.0 / 74.0))
    best_lag, best_val = lo, -1e9
    for lag in range(lo, hi + 1):
        val = ac[lag] + (0.45 * ac[lag * 2] if lag * 2 < len(ac) else 0.0)
        if val > best_val:
            best_val, best_lag = val, lag
    bpm = round(float(fps * 60.0 / best_lag), 1)
    if bpm < 80.0:
        bpm = round(bpm * 2.0, 1)

    # 2. Тональность (Camelot Wheel)
    freqs = np.fft.rfftfreq(n_fft, 1.0 / SR)
    mask = (freqs >= 65.0) & (freqs <= 2100.0)
    spec_avg = np.mean(S[:, mask] ** 2, axis=0)
    pcs = np.round(69.0 + 12.0 * np.log2(freqs[mask] / 440.0)).astype(int) % 12
    chroma = np.bincount(pcs, weights=spec_avg, minlength=12)
    chroma = (chroma - chroma.mean()) / (chroma.std() + 1e-9)
    best_corr, best_key = -1e9, "8A"
    for r in range(12):
        c_maj = float(np.corrcoef(chroma, np.roll(MAJ_PROF, r))[0, 1])
        c_min = float(np.corrcoef(chroma, np.roll(MIN_PROF, r))[0, 1])
        if c_maj > best_corr:
            best_corr, best_key = c_maj, MAJ_CAM[r]
        if c_min > best_corr:
            best_corr, best_key = c_min, MIN_CAM[r]

    # 3. Энергичность (громкость + яркость высоких частот)
    hi_ratio = float(np.mean(S[:, freqs > 2000.0]) / (np.mean(S) + 1e-9))
    energy = round(max(0.05, min(0.99, 0.65 * ((lufs + 20.0) / 14.0) + 0.35 * min(1.0, hi_ratio * 1.4))), 2)
    return bpm, best_key, energy

def process_one(path_str: str):
    name = os.path.basename(path_str)
    try:
        y = decode_mono(path_str)
        if len(y) == 0:
            return name, None
        lufs, cue_in, cue_out = calc_lufs_and_cues(y)
        bpm, key, energy = analyze_spectrum(y, lufs)
        return name, {"bpm": bpm, "key": key, "energy": energy, "lufs": lufs, "cue_in": cue_in, "cue_out": cue_out}
    except Exception:
        return name, None

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dir", default=os.path.expanduser("~/storage/shared/Music/SpotifyFLAC"))
    ap.add_argument("--workers", type=int, default=4)
    ap.add_argument("--limit", type=int, default=0)
    args = ap.parse_args()

    folder = Path(args.dir)
    out_file = folder / "dj_index.json"
    db = json.loads(out_file.read_text("utf-8")) if out_file.exists() else {}
    files = sorted(str(p) for p in folder.iterdir() if p.is_file() and p.suffix.lower() in EXTS and p.name not in db)
    if args.limit > 0:
        files = files[:args.limit]
    if not files:
        print(f"✅ Все треки уже в индексе ({len(db)} шт.)!")
        return

    print(f"🎧 В работе: {len(files)} треков (в базе уже {len(db)}), потоков: {args.workers}")
    t0, done, ok = time.time(), 0, 0
    with ProcessPoolExecutor(max_workers=args.workers) as ex:
        futs = [ex.submit(process_one, f) for f in files]
        for fut in as_completed(futs):
            name, res = fut.result()
            done += 1
            if res:
                db[name] = res
                ok += 1
            if done % 10 == 0 or done == len(files):
                out_file.write_text(json.dumps(db, ensure_ascii=False), "utf-8")
                spd = done / max(0.1, time.time() - t0)
                eta = int((len(files) - done) / max(0.01, spd))
                print(f"[{done}/{len(files)}] ok={ok} · {spd:.1f} тр/сек · ETA {eta//60}м {eta%60}с | {name[:32]} -> {res['bpm'] if res else 'ERR'} BPM {res['key'] if res else ''}")

if __name__ == "__main__":
    main()

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dir", default=os.path.expanduser("~/storage/shared/Music/SpotifyFLAC"))
    ap.add_argument("--workers", type=int, default=4)
    ap.add_argument("--limit", type=int, default=0)
    args = ap.parse_args()

    folder = Path(args.dir)
    out_file = folder / "dj_index.json"
    db = json.loads(out_file.read_text("utf-8")) if out_file.exists() else {}
    files = sorted(str(p) for p in folder.iterdir() if p.is_file() and p.suffix.lower() in EXTS and p.name not in db)
    if args.limit > 0:
        files = files[:args.limit]
    if not files:
        print(f"✅ Все треки уже в индексе ({len(db)} шт.)!")
        return

    print(f"🎧 В работе: {len(files)} треков (в базе уже {len(db)}), потоков: {args.workers}")
    t0, done, ok = time.time(), 0, 0
    with ProcessPoolExecutor(max_workers=args.workers) as ex:
        futs = [ex.submit(process_one, f) for f in files]
        for fut in as_completed(futs):
            name, res = fut.result()
            done += 1
            if res:
                db[name] = res
                ok += 1
            if done % 10 == 0 or done == len(files):
                out_file.write_text(json.dumps(db, ensure_ascii=False), "utf-8")
                spd = done / max(0.1, time.time() - t0)
                eta = int((len(files) - done) / max(0.01, spd))
                print(f"[{done}/{len(files)}] ok={ok} · {spd:.1f} тр/сек · ETA {eta//60}м {eta%60}с | {name[:32]} -> {res['bpm'] if res else 'ERR'} BPM {res['key'] if res else ''}")

if __name__ == "__main__":
    main()

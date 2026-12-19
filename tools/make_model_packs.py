#!/usr/bin/env python3
"""Build the downloadable model-pack zips for GitHub Releases from public sources.

Sources (all public, CC BY-NC 4.0 weights — see docs/MODEL-CARDS.md):
  * Mini Phonon:  https://huggingface.co/spaces/mehdi-hf/cilla-mini-demo  (model/)
  * Mini ONNX:    https://huggingface.co/nativelda/cilla-mini-quantized (onnx-int8/)
  * Lite ONNX:    https://huggingface.co/nativelda/cilla-lite-quantized (onnx-int8/)
  * Extra voices: nativelda mini precomputed-voices/*.emb.bin

Usage:
  python3 tools/make_model_packs.py --src-miniphonon DIR --src-minionnx DIR \
      --src-liteonnx DIR --src-voices DIR --out dist/
Each SRC dir may be either a flat download (files at its root, as produced by
the fetch commands in docs/AI-REPRODUCE-GUIDE.md) or an already-structured pack.
Outputs tight zips + SHA256SUMS.txt and prints the Kotlin constants to paste
into PackCatalog.kt.
"""
import argparse, hashlib, os, sys, zipfile
from pathlib import Path

def sha256(p: Path) -> str:
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()

def add_tree(z: zipfile.ZipFile, src: Path, arc_prefix: str):
    for p in sorted(src.rglob("*")):
        if p.is_file():
            z.write(p, f"{arc_prefix}/{p.relative_to(src)}")

def collect_onnx(src: Path, voice_files):
    """Return list of (path, arcname_suffix) for an ONNX pack laid out flat or structured."""
    items = []
    def find(name):
        cands = [src / name, src / "onnx-int8" / name]
        for c in cands:
            if c.is_file(): return c
        # search one level
        for p in src.rglob(name):
            return p
        return None
    for name in ["flow_lm.onnx", "flow_lm_kv.onnx", "flow_net.onnx", "mimi_decoder.onnx",
                 "mimi_encoder.onnx", "text_conditioner.onnx"]:
        p = find(name)
        if p: items.append((p, f"onnx-int8/{name}"))
    for name in ["tts_constants.bin", "tts_constants.json", "tokenizer.json", "tokenizer.model",
                 "config.yaml", "manifest.json", "normalize_fa.py", "speak_fa.py"]:
        p = find(name)
        if p: items.append((p, name))
    for p in voice_files:
        items.append((p, f"voices/{p.name}"))
    return items

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--src-miniphonon", default=os.environ.get("SILA_SRC_MINIPHONON", ""))
    ap.add_argument("--src-minionnx", default=os.environ.get("SILA_SRC_MINIONNX", ""))
    ap.add_argument("--src-liteonnx", default=os.environ.get("SILA_SRC_LITEONNX", ""))
    ap.add_argument("--src-voices", default=os.environ.get("SILA_SRC_VOICES", ""))
    ap.add_argument("--out", default="dist")
    args = ap.parse_args()
    out = Path(args.out); out.mkdir(parents=True, exist_ok=True)
    results = {}

    def make_zip(name, arc_root, writer):
        zp = out / name
        with zipfile.ZipFile(zp, "w", zipfile.ZIP_DEFLATED, compresslevel=1) as z:
            writer(z, arc_root)
        results[name] = (zp, sha256(zp))
        print(f"{name}: {zp.stat().st_size/1e6:.1f} MB sha256={results[name][1]}")
        return zp

    if args.src_miniphonon:
        src = Path(args.src_miniphonon)
        model = src / "model" if (src / "model" / "config.json").is_file() else src
        def w(z, root):
            for fname in ["config.json", "tokenizer.json", "model.safetensors", "model.q8.gguf"]:
                p = model / fname
                if p.is_file(): z.write(p, f"{root}/{fname}")
            vd = model / "voices"
            if vd.is_dir():
                for p in sorted(vd.glob("*.safetensors")): z.write(p, f"{root}/voices/{p.name}")
        make_zip("sila-mini-phonon.zip", "sila-mini-phonon", w)

    def onnx_pack(srcdir, zipname, root, default_voices):
        src = Path(srcdir)
        vdir = src / "voices"
        vfiles = sorted(vdir.glob("*.emb.bin")) if vdir.is_dir() else []
        if not vfiles: vfiles = default_voices
        def w(z, r):
            for p, arc in collect_onnx(src, vfiles):
                z.write(p, f"{r}/{arc}")
        make_zip(zipname, root, w)

    if args.src_minionnx:
        onnx_pack(args.src_minionnx, "sila-mini-onnx-int8.zip", "sila-mini-onnx", [])
    if args.src_liteonnx:
        onnx_pack(args.src_liteonnx, "sila-lite-onnx-int8.zip", "sila-lite-onnx", [])
    if args.src_voices:
        src = Path(args.src_voices)
        files = sorted(src.glob("*.emb.bin")) or sorted(src.rglob("*.emb.bin"))
        def w(z, r):
            for p in files: z.write(p, f"{r}/voices/{p.name}")
        make_zip("sila-voices-extra.zip", "sila-voices-extra", w)

    sums = out / "SHA256SUMS.txt"
    with open(sums, "w") as f:
        for name, (zp, h) in sorted(results.items()):
            f.write(f"{h}  {name}\n")
    print("\nPackCatalog sha256 constants:")
    keymap = {"sila-mini-phonon.zip": "__SHA256_MINI_PHONON__",
              "sila-mini-onnx-int8.zip": "__SHA256_MINI_ONNX_INT8__",
              "sila-lite-onnx-int8.zip": "__SHA256_LITE_ONNX_INT8__",
              "sila-voices-extra.zip": "__SHA256_VOICES_EXTRA__"}
    for name, (_, h) in sorted(results.items()):
        if name in keymap:
            print(f'  {keymap[name]} -> "{h}"  ({name})')
    print(f"\nWrote {sums}")

if __name__ == "__main__":
    main()

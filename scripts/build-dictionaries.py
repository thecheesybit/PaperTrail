#!/usr/bin/env python3
"""Builds app/src/main/assets/dict from the SymSpell (MIT) frequency lists. Stdlib only.

Usage: python scripts/build-dictionaries.py [--top 40000] [--max-bytes 1500000]
Downloads into scripts/.cache (git-ignored) when files are missing.
"""
import argparse, os, urllib.request

BASE = "https://raw.githubusercontent.com/wolfgarbe/SymSpell/master/SymSpell/"
UNI = "frequency_dictionary_en_82_765.txt"
BI = "frequency_bigramdictionary_en_243_342.txt"
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CACHE = os.path.join(ROOT, "scripts", ".cache")
OUT = os.path.join(ROOT, "app", "src", "main", "assets", "dict")


def fetch(name):
    os.makedirs(CACHE, exist_ok=True)
    path = os.path.join(CACHE, name)
    if not os.path.exists(path):
        urllib.request.urlretrieve(BASE + name, path)
    return path


def lines(path):
    with open(path, encoding="utf-8-sig") as f:
        for line in f:
            line = line.strip()
            if line:
                yield line


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--top", type=int, default=40000)
    ap.add_argument("--max-bytes", type=int, default=1_500_000)
    args = ap.parse_args()
    os.makedirs(OUT, exist_ok=True)

    uni = list(lines(fetch(UNI)))
    with open(os.path.join(OUT, "frequency_dictionary_en_82_765.txt"), "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(uni) + "\n")
    top = {l.split(" ")[0] for l in uni[: args.top]}

    kept, size = [], 0
    for l in lines(fetch(BI)):  # source is sorted by frequency, descending
        parts = l.split(" ")
        if len(parts) != 3 or parts[0] not in top or parts[1] not in top:
            continue
        cost = len(l) + 1
        if size + cost > args.max_bytes:
            break
        kept.append(l)
        size += cost
    with open(os.path.join(OUT, "bigrams_trimmed.txt"), "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(kept) + "\n")
    print(f"unigrams={len(uni)} bigrams={len(kept)} bytes={size}")


if __name__ == "__main__":
    main()

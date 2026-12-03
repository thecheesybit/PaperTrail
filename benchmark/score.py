"""Score PaperTrail's on-device extraction against hand-made ground truth.

Usage:  python benchmark/score.py <bench_blocks.json> [--label name] [--save results.json]

bench_blocks.json is written by PaperTrailDiagnosticSmokeTest on the device
(files/diag_out/bench_blocks.json). Standard library only.
"""
from __future__ import annotations

import argparse
import json
import re
import sys
import unicodedata
from collections import Counter
from pathlib import Path

HERE = Path(__file__).resolve().parent
TOKEN_RE = re.compile(r"[a-z0-9]+(?:\.[0-9]+)?")


def fold(text: str) -> str:
    text = unicodedata.normalize("NFKD", text)
    return "".join(c for c in text if not unicodedata.combining(c)).lower()


def tokens(text: str) -> list[str]:
    return TOKEN_RE.findall(fold(text))


def block_text(block: dict) -> str:
    return " ".join([block.get("question", "")] + list(block.get("options", [])))


def gt_text(q: dict) -> str:
    return " ".join([q["stem"]] + q.get("options", []))


def overlap_f1(a: Counter, b: Counter) -> float:
    common = sum((a & b).values())
    if common == 0:
        return 0.0
    p, r = common / max(1, sum(b.values())), common / max(1, sum(a.values()))
    return 2 * p * r / (p + r)


def score(blocks_path: Path) -> dict:
    gt = json.loads((HERE / "groundtruth.json").read_text(encoding="utf-8"))
    chrome = set(tokens(gt["chrome"]))
    runs = {f["fixture"]: f for f in json.loads(blocks_path.read_text(encoding="utf-8"))}

    tot = Counter()
    per_fixture = {}
    errors: list[str] = []
    for fixture, questions in gt["fixtures"].items():
        run = runs.get(fixture)
        if run is None:
            errors.append(f"{fixture}: not in run")
            continue
        blocks = run["blocks"]
        used: set[int] = set()
        fx = Counter()
        for q in questions:
            gt_tokens = Counter(tokens(gt_text(q)))
            allowed = set(gt_tokens) | set(tokens(q.get("allow", ""))) | set(tokens(q.get("accept", "")))
            best_i, best_f = -1, 0.0
            for i, b in enumerate(blocks):
                if i in used:
                    continue
                f = overlap_f1(gt_tokens, Counter(tokens(block_text(b))))
                if f > best_f:
                    best_i, best_f = i, f
            optional = q.get("optional", False)
            if not optional:
                fx["expected"] += 1
                fx["gt_words"] += sum(gt_tokens.values())
            if best_i < 0 or best_f < 0.35:
                if not optional:
                    errors.append(f"{fixture}: MISSED question '{q['stem'][:60]}'")
                continue
            used.add(best_i)
            b = blocks[best_i]
            out = Counter(tokens(block_text(b)))
            accept = Counter(tokens(q.get("accept", "")))
            hit = sum((gt_tokens & (out + accept)).values())
            if not optional:
                fx["found"] += 1
                fx["hit_words"] += hit
            fx["out_words"] += sum(out.values())
            for tok, n in out.items():
                if tok in allowed:
                    continue
                kind = "chrome" if tok in chrome else "wrong"
                fx[kind] += n
                errors.append(f"{fixture}: {kind} token '{tok}'")
            want_opts = len(q.get("options", []))
            if not optional and want_opts:
                fx["opt_expected"] += 1
                if len(b.get("options", [])) == want_opts:
                    fx["opt_exact"] += 1
        fx["extra_blocks"] = len(blocks) - len(used)
        fx["ms"] = run.get("elapsedMs", 0)
        per_fixture[fixture] = dict(fx)
        tot.update(fx)

    n = len(per_fixture)
    summary = {
        "questions_found": f"{tot['found']}/{tot['expected']}",
        "question_recall": round(tot["found"] / max(1, tot["expected"]), 4),
        "word_recall": round(tot["hit_words"] / max(1, tot["gt_words"]), 4),
        "word_precision": round(1 - (tot["wrong"] + tot["chrome"]) / max(1, tot["out_words"]), 4),
        "misread_or_extra_words": tot["wrong"],
        "chrome_words_leaked": tot["chrome"],
        "option_count_exact": f"{tot['opt_exact']}/{tot['opt_expected']}",
        "extra_blocks": tot["extra_blocks"],
        "avg_ms_per_image": round(tot["ms"] / max(1, n)),
    }
    return {"summary": summary, "per_fixture": per_fixture, "errors": errors}


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("blocks")
    ap.add_argument("--label", default="run")
    ap.add_argument("--save")
    ap.add_argument("--quiet", action="store_true")
    a = ap.parse_args()
    result = score(Path(a.blocks))
    result["label"] = a.label
    if not a.quiet:
        for e in result["errors"]:
            print("  " + e)
    print(f"== {a.label} ==")
    for k, v in result["summary"].items():
        print(f"  {k:24} {v}")
    if a.save:
        Path(a.save).write_text(json.dumps(result, indent=1), encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())

"""
学習なしの単純な補正方法（ベースライン）の誤差を条件別に出す。
モデルはこれらに勝てるかで評価する。

  python ml/baselines.py                                # data/<機種>/dataset.jsonl を全部
  python ml/baselines.py data/OPPO_CPH2199/dataset.jsonl
"""
import json
import math
import statistics as st
import sys
from pathlib import Path
from collections import defaultdict


def mm(px, density):
    # density(=dpi/160) から px -> mm
    return px / (density * 160) * 25.4


METHODS = {
    "DOWN位置": lambda tr: tr[0][1:3],
    "UP位置": lambda tr: tr[-1][1:3],
    "軌跡平均": lambda tr: [st.mean(p[1] for p in tr), st.mean(p[2] for p in tr)],
    "軌跡中央値": lambda tr: [st.median(p[1] for p in tr), st.median(p[2] for p in tr)],
    "後半平均": lambda tr: [st.mean(p[1] for p in tr[len(tr) // 2:]), st.mean(p[2] for p in tr[len(tr) // 2:])],
}


def run(path):
    print(f"\n===== {Path(path).parent.name} =====")
    rows = [json.loads(l) for l in open(path, encoding="utf-8")]
    by_cond = defaultdict(list)
    for r in rows:
        by_cond[r["condition"]].append(r)

    print(f"{'条件':<6}{'n':>4}  " + "  ".join(f"{m:>12}" for m in METHODS))
    print(" " * 12 + "  ".join(f"{'中央値/p90 mm':>12}" for _ in METHODS))
    for cond, rs in by_cond.items():
        cells = []
        for name, fn in METHODS.items():
            errs = []
            for r in rs:
                x, y = fn(r["traj"])
                errs.append(mm(math.hypot(x - r["target"][0], y - r["target"][1]), r["density"]))
            errs.sort()
            cells.append(f"{st.median(errs):5.2f}/{errs[int(0.9 * (len(errs) - 1))]:5.2f}")
        print(f"{cond:<6}{len(rs):>4}  " + "  ".join(f"{c:>12}" for c in cells))


def device_paths(filename):
    """引数があればそれ、なければ data/<機種>/<filename> を全部"""
    if len(sys.argv) > 1:
        return [Path(a) for a in sys.argv[1:]]
    root = Path(__file__).resolve().parent.parent / "data"
    return sorted(p / filename for p in root.iterdir() if (p / filename).exists())


def main():
    for path in device_paths("dataset.jsonl"):
        run(path)


if __name__ == "__main__":
    main()

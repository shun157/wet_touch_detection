"""
軌跡からターゲット位置を推定するモデルを学習・評価する。

- 予測対象: ターゲット - DOWN位置（補正量, px）
- 入力特徴: DOWN 基準の相対的な軌跡の特徴 + 誤検出の情報（ターゲットは使わない）
- 評価: leave-one-session-out（同じセッションが学習とテストに混ざらないように）

  .venv/Scripts/python ml/train.py                                # data/<機種>/dataset.jsonl を全部
  .venv/Scripts/python ml/train.py data/OPPO_CPH2199/dataset.jsonl
"""
import json
import math
import sys
from pathlib import Path
from collections import defaultdict

import numpy as np
from sklearn.ensemble import HistGradientBoostingRegressor, RandomForestRegressor
from sklearn.linear_model import Ridge
from sklearn.multioutput import MultiOutputRegressor
from sklearn.pipeline import make_pipeline
from sklearn.preprocessing import StandardScaler

RESAMPLE_MS = [0, 8, 16, 24, 32, 48, 64, 96, 128, 192]


def interp(traj, t):
    """時刻 t の位置（範囲外は端の値）"""
    if t <= traj[0][0]:
        return traj[0][1], traj[0][2]
    for (t0, x0, y0, *_), (t1, x1, y1, *_) in zip(traj, traj[1:]):
        if t0 <= t <= t1:
            a = 0.0 if t1 == t0 else (t - t0) / (t1 - t0)
            return x0 + a * (x1 - x0), y0 + a * (y1 - y0)
    return traj[-1][1], traj[-1][2]


def major_body(r):
    """UP 行を除いたサンプル（UP 行の touch_major は初期値に戻る機種があるため）"""
    tr = r["traj"]
    return tr[:-1] if r["ended"] == "up" and len(tr) > 1 else tr


def min_major_pos(r):
    """接触面が最小だったサンプルの平均位置（水滴とつながる前の指だけの位置の候補）"""
    body = major_body(r)
    m = min(p[3] for p in body)
    pts = [p for p in body if p[3] == m]
    return [sum(p[1] for p in pts) / len(pts), sum(p[2] for p in pts) / len(pts)]


def features(r):
    tr = r["traj"]
    x0, y0 = tr[0][1], tr[0][2]
    rel = np.array([[p[0], p[1] - x0, p[2] - y0] for p in tr], dtype=float)
    dur = rel[-1, 0]
    steps = np.diff(rel[:, 1:], axis=0)
    path = float(np.sum(np.hypot(steps[:, 0], steps[:, 1]))) if len(steps) else 0.0
    half = rel[len(rel) // 2:]

    f = [
        dur, len(tr), path,
        rel[-1, 1], rel[-1, 2],                      # UP - DOWN
        rel[:, 1].mean(), rel[:, 2].mean(),          # 軌跡平均 - DOWN
        np.median(rel[:, 1]), np.median(rel[:, 2]),
        half[:, 1].mean(), half[:, 2].mean(),
        rel[:, 1].min(), rel[:, 1].max(), rel[:, 2].min(), rel[:, 2].max(),
        x0 / r["area"][0], y0 / r["area"][1],        # 画面上の位置（端の影響）
    ]
    for t in RESAMPLE_MS:
        x, y = interp(tr, t)
        f += [x - x0, y - y0]

    # 接触面の大きさ（取れない機種では定数になるだけ）
    body = major_body(r)
    mj = np.array([p[3] for p in body])
    mn = min_major_pos(r)
    imax = int(np.argmax(mj))
    f += [
        mj[0], mj.max(), mj.mean(), mj.max() - mj.min(),
        mn[0] - x0, mn[1] - y0,                                    # 接触が最小のときの位置
        body[imax][1] - x0, body[imax][2] - y0,                    # 接触が最大のときの位置
    ]

    # 誤検出（他の接触）: 本命 DOWN の前後 500ms
    near = [o for o in r["others"] if -500 <= o[0] <= 500]
    f.append(len(near))
    if near:
        o = min(near, key=lambda o: math.hypot(o[1] - x0, o[2] - y0))
        f += [o[1] - x0, o[2] - y0, math.hypot(o[1] - x0, o[2] - y0), o[0]]
    else:
        f += [0.0, 0.0, 0.0, 0.0]
    return f


def mm(px, density):
    return px / (density * 160) * 25.4


def summarize(errs):
    e = np.sort(np.asarray(errs))
    return f"{np.median(e):5.2f}/{e[int(0.9 * (len(e) - 1))]:5.2f}"


def run(path):
    print(f"\n===== {Path(path).parent.name} =====")
    rows = [json.loads(l) for l in open(path, encoding="utf-8")]
    X = np.array([features(r) for r in rows])
    down = np.array([r["traj"][0][1:3] for r in rows])
    tgt = np.array([r["target"] for r in rows])
    Y = tgt - down
    groups = np.array([r["session"] for r in rows])
    conds = [r["condition"] for r in rows]
    dens = np.array([r["density"] for r in rows])

    models = {
        "Ridge": lambda: make_pipeline(StandardScaler(), Ridge(alpha=10.0)),
        "RandomForest": lambda: RandomForestRegressor(n_estimators=300, min_samples_leaf=3, random_state=0),
        "GBoost": lambda: MultiOutputRegressor(HistGradientBoostingRegressor(
            max_iter=200, learning_rate=0.05, max_depth=3, min_samples_leaf=8, random_state=0)),
    }

    preds = {name: np.zeros_like(Y) for name in models}
    for s in np.unique(groups):
        te = groups == s
        tr = ~te
        for name, mk in models.items():
            m = mk()
            m.fit(X[tr], Y[tr])
            preds[name][te] = m.predict(X[te])

    # ベースライン（同じサンプルで比較）
    mean_off = np.array([[np.mean([p[1] for p in r["traj"]]) - r["traj"][0][1],
                          np.mean([p[2] for p in r["traj"]]) - r["traj"][0][2]] for r in rows])
    minmaj_off = np.array([min_major_pos(r) for r in rows]) - down
    methods = {"DOWN位置": np.zeros_like(Y), "軌跡平均": mean_off, "最小接触位置": minmaj_off, **preds}

    by_cond = defaultdict(list)
    for i, c in enumerate(conds):
        by_cond[c].append(i)
    by_cond["全体"] = list(range(len(rows)))

    print("誤差 mm（中央値/p90）, leave-one-session-out")
    print(f"{'条件':<6}{'n':>4}  " + "  ".join(f"{m:>12}" for m in methods))
    for c, idx in by_cond.items():
        cells = []
        for name, off in methods.items():
            d = np.hypot(*(off[idx] - Y[idx]).T)
            cells.append(summarize(mm(d, dens[idx])))
        print(f"{c:<6}{len(idx):>4}  " + "  ".join(f"{x:>12}" for x in cells))

    # セッション別（水滴多の汎化を見る）
    print("\nセッション別 p90 mm: 軌跡平均 -> GBoost")
    for s in np.unique(groups):
        idx = np.where(groups == s)[0]
        b = mm(np.hypot(*(mean_off[idx] - Y[idx]).T), dens[idx])
        g = mm(np.hypot(*(preds["GBoost"][idx] - Y[idx]).T), dens[idx])
        print(f"  {s} {conds[idx[0]]:<5} n={len(idx):>3}  {summarize(b)} -> {summarize(g)}")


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

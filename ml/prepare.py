"""
events.csv / trials.csv から学習用データセットを作る。

1試行 = 1サンプル。
  入力: 「本命の接触」（点の近くで最初に DOWN したポインタ）の DOWN〜UP の軌跡
        + 同じ試行中の他の接触（誤検出）
  正解: ターゲット座標

使い方:
  python ml/prepare.py                              # data/<機種>/sessions を全部
  python ml/prepare.py data/OPPO_CPH2199/sessions   # 1機種だけ
  -> data/<機種>/dataset.jsonl

本命の接触は収集アプリと同じ基準（ターゲットから 95dp 以内の最初の DOWN）で
events.csv から再計算するので、古い形式の trials.csv でも使える。
"""
import csv
import json
import math
import sys
from pathlib import Path

ACCEPT_RADIUS_DP = 95.0
MIN_REACTION_MS = 300  # これより早い DOWN は人のタップではない（誤検出で区切られた試行）
DOWN_ACTIONS = {"DOWN", "POINTER_DOWN"}
UP_ACTIONS = {"UP", "POINTER_UP"}


def load_session(sdir: Path):
    meta = json.loads((sdir / "meta.json").read_text(encoding="utf-8"))
    tpath = sdir / "trials.csv"
    if not tpath.exists():
        return meta, [], {}
    with open(tpath, encoding="utf-8") as f:
        trials = list(csv.DictReader(f))
    events_by_trial = {}
    with open(sdir / "events.csv", encoding="utf-8") as f:
        for r in csv.DictReader(f):
            events_by_trial.setdefault(r["trial"], []).append(r)
    return meta, trials, events_by_trial


def extract_sample(meta, trial, events):
    density = float(meta["device"]["density"])
    radius = ACCEPT_RADIUS_DP * density
    tx, ty = float(trial["target_x"]), float(trial["target_y"])
    shown = int(trial["shown_at"])

    # 本命の DOWN を探す
    hit = None
    for i, e in enumerate(events):
        if e["action"] in DOWN_ACTIONS and e["pointer_id"] == e["action_pointer_id"]:
            if math.hypot(float(e["x"]) - tx, float(e["y"]) - ty) <= radius:
                hit = (i, e)
                break
    if hit is None:
        return None, "no_hit"
    start, down = hit
    pid = down["pointer_id"]
    t0 = int(down["t_ms"])
    if t0 - shown < MIN_REACTION_MS:
        return None, "too_fast"

    # DOWN から UP までの同じポインタのサンプル（履歴サンプル込み）
    traj = []
    ended = "open"
    for e in events[start:]:
        if e["pointer_id"] != pid:
            continue
        traj.append([int(e["t_ms"]) - t0, float(e["x"]), float(e["y"]), float(e["touch_major"])])
        act = e["action"]
        if act == "CANCEL" or (act in UP_ACTIONS and e["action_pointer_id"] == pid):
            ended = "cancel" if act == "CANCEL" else "up"
            break
        if act in DOWN_ACTIONS and e["action_pointer_id"] == pid and len(traj) > 1:
            break  # 同じ id が再利用された
    # 同時刻の重複行（ACTION 行と同時刻 MOVE）を除く
    dedup = []
    for p in traj:
        if not dedup or p != dedup[-1]:
            dedup.append(p)
    traj = dedup

    # 他の接触（本命以外の DOWN）
    others = []
    for e in events:
        if e["action"] in DOWN_ACTIONS and e["pointer_id"] == e["action_pointer_id"] and e is not down:
            others.append([int(e["t_ms"]) - t0, float(e["x"]), float(e["y"])])

    return {
        "session": meta["session_id"],
        "condition": meta["condition"],
        "device": meta["device"]["model"],
        "trial": int(trial["trial"]),
        "density": density,
        "area": [int(trial["area_w"]), int(trial["area_h"])],
        "target": [tx, ty],
        "reaction_ms": t0 - shown,
        "traj": traj,          # [[t_ms(DOWN=0), x, y, touch_major], ...]（UP 行の major は機種により初期値に戻る）
        "ended": ended,
        "others": others,      # [[t_ms(本命DOWN基準), x, y], ...]
    }, "ok"


def build(root: Path):
    out = root.parent / "dataset.jsonl"
    stats = {}
    n = 0
    with open(out, "w", encoding="utf-8") as f:
        for sdir in sorted(p for p in root.iterdir() if p.is_dir()):
            meta, trials, ev = load_session(sdir)
            for t in trials:
                if t["valid"] != "1":
                    continue
                s, why = extract_sample(meta, t, ev.get(t["trial"], []))
                key = (meta["condition"], why)
                stats[key] = stats.get(key, 0) + 1
                if s:
                    f.write(json.dumps(s, ensure_ascii=False) + "\n")
                    n += 1
    print(f"[{root.parent.name}] wrote {n} samples -> {out}")
    for (cond, why), c in sorted(stats.items()):
        print(f"  {cond:<5} {why:<9} {c}")


def device_paths(filename):
    """引数があればそれ、なければ data/<機種>/<filename> を全部"""
    if len(sys.argv) > 1:
        return [Path(a) for a in sys.argv[1:]]
    root = Path(__file__).resolve().parent.parent / "data"
    return sorted(p / filename for p in root.iterdir() if (p / filename).exists())


def main():
    for root in device_paths("sessions"):
        build(root)


if __name__ == "__main__":
    main()

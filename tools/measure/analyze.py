#!/usr/bin/env python3
# Copyright (C) 2026 Masayuki Hatta <mhatta@mhatta.org>
# SPDX-License-Identifier: GPL-3.0-or-later
"""Summarizes the runs of run-blocks.sh: analyze.py OUTDIR [--tex FILE] [--boot 10000]

The unit is the run, not the datagram: datagrams of one run share tunnels and are
not independent. Each statistic is computed within a run; the table gives the
median over the runs and a 95 % interval from resampling runs (percentile bootstrap).

Needs Python 3.9 only.
"""
import argparse, csv, json, math, pathlib, random, statistics, sys
from collections import defaultdict


def pct(v, p):
    """Nearest rank, as Report.percentile in the tool; None if empty."""
    if not v:
        return None
    s = sorted(v)
    return s[max(0, min(len(s) - 1, math.ceil(p / 100 * len(s)) - 1))]


def interval(v, boot, rng):
    v = [x for x in v if x is not None]
    if not v:
        return None
    m = statistics.median(v)
    if len(v) < 3 or any(math.isinf(x) for x in v):
        return m, None, None, len(v)
    b = sorted(statistics.median(rng.choices(v, k=len(v))) for _ in range(boot))
    return m, b[int(0.025 * boot)], b[int(0.975 * boot) - 1], len(v)


def load(d):
    meta = json.loads((d / "meta.json").read_text())
    raw = d / "raw.csv"
    rows = list(csv.DictReader(raw.open())) if raw.exists() else []
    return meta, rows


def ms(r):
    return None if r["ms"] == "" else int(r["ms"])


def datagram(rows):
    """Statistic name -> value for one run."""
    o = {}
    for r in rows:
        if r["step"] == "warmup":
            o["warm-up [s]"] = ms(r) / 1000
    size = defaultdict(list)
    for r in rows:
        if r["step"] == "datagram":
            size[int(r["size"])].append(ms(r) if r["ok"] == "1" else None)
    rate = {}
    for s, v in sorted(size.items()):
        got = [x for x in v if x is not None]
        rate[s] = len(got) / len(v)
        o[f"{s}: arrived [%]"] = 100 * rate[s]
        for p in (50, 95):
            if got:
                o[f"{s}: p{p} of arrived [s]"] = pct(got, p) / 1000
        # a lost datagram as infinitely late: not flattered by losses
        o[f"{s}: p95 of sent [s]"] = pct([math.inf if x is None else x for x in v], 95) / 1000
    base = min(rate, default=None)
    if base is not None and rate[base] > 0:
        for s in sorted(rate):
            if s != base:
                o[f"{s}: arrived relative to {base} [%]"] = 100 * rate[s] / rate[base]
    return o


def dht(rows):
    o = {}
    by = defaultdict(list)
    for r in rows:
        by[r["step"]].append(r)
    for step, name in (("join", "join"), ("store", "store, 3 acks"), ("store_all", "store, all answered"),
                       ("retrieve", "retrieve")):
        v = [ms(r) for r in by[step]]
        if v:
            o[f"{name}: median [s]"] = pct(v, 50) / 1000
            o[f"{name}: p95 [s]"] = pct(v, 95) / 1000
    if by["replication"]:
        o["replication pass [s]"] = ms(by["replication"][0]) / 1000
    if by["store"]:
        o["stores that succeeded [%]"] = 100 * statistics.mean(int(r["ok"]) for r in by["store"])
    if by["retrieve"]:
        o["items lost"] = sum(r["ok"] == "0" for r in by["retrieve"])
    for step in ("join", "store", "replication", "retrieve"):
        for r in by["requests_" + step]:
            d = dict(x.split("=") for x in r["detail"].split(";"))
            if int(d["sent"]):
                o[f"timeouts, {step} [%]"] = 100 * int(d["timeouts"]) / int(d["sent"])
    return o


def fmt(x):
    if x is None:
        return "?"
    if math.isinf(x):
        return "lost"
    return f"{x:.0f}" if abs(x) >= 100 or x == int(x) else f"{x:.1f}" if abs(x) >= 10 else f"{x:.2f}"


def main():
    a = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    a.add_argument("out", type=pathlib.Path)
    a.add_argument("--tex", type=pathlib.Path, help="write the tables for LaTeX (booktabs)")
    a.add_argument("--boot", type=int, default=10000)
    a.add_argument("--seed", type=int, default=1)
    args = a.parse_args()
    rng = random.Random(args.seed)
    stats = defaultdict(lambda: defaultdict(dict))  # (kind, column) -> statistic -> block -> value
    runs, failed, lost, commits, images = defaultdict(int), defaultdict(int), defaultdict(int), set(), set()
    items = defaultdict(int)
    for m in sorted(args.out.glob("*/meta.json")):
        meta, rows = load(m.parent)
        col = meta["condition"] + ("" if meta["kind"] == "datagram" else f", {meta['find_timeout_s']} s")
        key = (meta["kind"], col)
        runs[key] += 1
        commits.add(meta["commit"])
        images.add(meta["images"])
        if meta["exit"] != "0":
            failed[key] += 1
            continue
        one = datagram(rows) if meta["kind"] == "datagram" else dht(rows)
        for k, v in one.items():
            stats[key][k][int(meta["block"])] = v
        lost[key] += int(one.get("items lost", 0))
        items[key] += sum(r["step"] == "retrieve" for r in rows)
    if not runs:
        sys.exit(f"no finished runs in {args.out}")
    if len(commits) > 1 or len(images) > 1:
        print("WARNING: these runs come from different versions:", *sorted(commits), *sorted(images), sep="\n  ")
    tex = []
    for kind in ("datagram", "dht"):
        cols = sorted(c for k, c in runs if k == kind)
        if not cols:
            continue
        names = list(dict.fromkeys(n for c in cols for n in stats[kind, c]))
        table = [["runs (failed)"] + [f"{runs[kind, c]} ({failed[kind, c]})" for c in cols]]
        if kind == "dht":
            table.append(["items lost, all runs"] + [f"{lost[kind, c]} of {items[kind, c]}" for c in cols])
        for n in names:
            row = [n]
            for c in cols:
                r = interval(list(stats[kind, c][n].values()), args.boot, rng)
                row.append("-" if r is None else fmt(r[0]) if r[1] is None else f"{fmt(r[0])} [{fmt(r[1])}, {fmt(r[2])}]")
            table.append(row)
        head = [kind] + cols
        w = [max(len(r[i]) for r in [head] + table) for i in range(len(head))]
        print()
        for r in [head] + table:
            print("  ".join(x.ljust(w[i]) for i, x in enumerate(r)))
        esc = lambda s: s.replace("%", r"\%").replace("_", r"\_")
        tex += [r"\begin{tabular}{@{}l" + "l" * len(cols) + "@{}}", r"\toprule",
                " & ".join(map(esc, head)) + r" \\", r"\midrule",
                *(" & ".join(map(esc, r)) + r" \\" for r in table), r"\bottomrule", r"\end{tabular}", ""]
        # differences between conditions, within blocks
        print(f"\npaired differences within blocks, {kind} (median [95 % interval], blocks):")
        for i, c in enumerate(cols):
            for d in cols[i + 1:]:
                for n in names:
                    x, y = stats[kind, c][n], stats[kind, d][n]
                    both = [y[b] - x[b] for b in x.keys() & y.keys() if math.isfinite(x[b]) and math.isfinite(y[b])]
                    r = interval(both, args.boot, rng)
                    if r and r[1] is not None and not r[1] <= 0 <= r[2]:
                        print(f"  {d} minus {c}: {n}: {fmt(r[0])} [{fmt(r[1])}, {fmt(r[2])}], {r[3]}")
        print("  (only those whose interval leaves out 0; not corrected for how many were compared)")
    if args.tex:
        args.tex.write_text("\n".join(tex))


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
# Copyright (C) 2026 Masayuki Hatta <mhatta@mhatta.org>
# SPDX-License-Identifier: GPL-3.0-or-later
"""Runs RelaySimulation (tegami-core, test sources) over many seeds and sums it up.

    ./gradlew :tegami-core:relaySimulationClasspath
    tools/measure/relay_sim.py run OUTDIR --cp "$(cat tegami-core/build/relaysim.classpath)"
    tools/measure/relay_sim.py report OUTDIR

A run is one simulated network with its own seed; the same seed gives the same
result. Runs that are there already are not repeated. Intervals are 95 %, from resampling
runs, not single operations.
"""
import argparse, collections, concurrent.futures, csv, math, os, pathlib, random, statistics, subprocess, sys

# name: least and greatest one-way delay in ms, uniform in between
DELAYS = {"slow": (500, 3000), "fast": (300, 700)}  # SimNetwork's I2P_LIKE; about what M5 saw between Java routers
OPS = [(d, l) for d, l in (("slow", 0.0), ("slow", 0.05), ("slow", 0.10), ("slow", 0.15), ("fast", 0.01), ("fast", 0.05))]
MAIL = [("slow", 0.05), ("slow", 0.10), ("slow", 0.15), ("fast", 0.01)]
SIZES = [1, 100, 1000]  # KB


def plan(a):
    for s in range(1, a.ops_seeds + 1):
        for d, l in OPS:
            for resend in ("true", "false"):
                yield f"ops-{d}-{l}-{resend}-{a.items}-s{s}", ["ops", s, a.nodes, *DELAYS[d], l, resend, a.items]
    for s in range(1, a.mail_seeds + 1):
        for d, l in MAIL:
            for relayed in ("true", "false"):
                for kb in SIZES:
                    yield f"mail-{d}-{l}-{relayed}-{kb}-s{s}", ["mail", s, a.nodes, *DELAYS[d], l, relayed, kb]


def run(a):
    a.out.mkdir(parents=True, exist_ok=True)

    def one(job):
        name, args = job
        f = a.out / (name + ".csv")
        if f.exists():
            return None
        r = subprocess.run(["java", "-Xmx1500m", "-cp", a.cp, "i2p.tegami.core.RelaySimulation", *map(str, args)],
                           stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        if r.returncode:
            (a.out / (name + ".failed")).write_text(r.stderr)
            return name
        tmp = f.with_suffix(".tmp")
        tmp.write_text(r.stdout)
        tmp.rename(f)
        return None

    with concurrent.futures.ThreadPoolExecutor(a.jobs) as pool:
        bad = [n for n in pool.map(one, plan(a)) if n]
    print(f"{len(list(a.out.glob('*.csv')))} runs done, {len(bad)} failed", *bad, sep="\n  ")
    return 1 if bad else 0


def quantile(v, p):
    s = sorted(v)
    return s[max(0, math.ceil(p * len(s)) - 1)] if s else math.nan


def boot(runs, f, rng, n=2000):
    """f of all runs together, with an interval from resampling whole runs."""
    x = sorted(f([y for r in rng.choices(runs, k=len(runs)) for y in r]) for _ in range(n))
    return f([y for r in runs for y in r]), x[int(0.025 * n)], x[int(0.975 * n) - 1]


def report(a):
    rng = random.Random(1)
    data = collections.defaultdict(list)  # (kind, delay, loss, flag, size, step) -> list of runs, each a list of (ms, ok)
    for f in sorted(a.out.glob("*.csv")):
        kind, d, l, flag, size, _ = f.stem.split("-")
        by = collections.defaultdict(list)
        for r in csv.DictReader(f.open()):
            by[r["step"]].append((int(r["ms"]), r["ok"] == "1"))
        for step, v in by.items():
            data[kind, d, float(l), flag, int(size), step].append(v)
    ok = lambda v: 100 * sum(o for _, o in v) / len(v)
    med = lambda v: quantile([m if o else math.inf for m, o in v], 0.5) / 1000
    p95 = lambda v: quantile([m if o else math.inf for m, o in v], 0.95) / 1000
    print("Single operations. 'path': one try through one set of relays; 'relayed': as the program does it, checked and")
    print("tried again; a failure counts as infinitely late.\n")
    print(f"{'delay':5} {'loss':>5} {'resend':6} {'step':14} {'runs':>4} {'n':>5} {'succeeded %':>22} {'median s':>8} {'p95 s':>7}")
    for k in sorted(k for k in data if k[0] == "ops" and k[5] != "relays"):
        v = data[k]
        s, lo, hi = boot(v, ok, rng)
        flat = [y for r in v for y in r]
        print(f"{k[1]:5} {k[2]:5.2f} {k[3]:6} {k[5]:14} {len(v):4} {len(flat):5} {s:7.2f} [{lo:5.2f}, {hi:6.2f}]"
              f" {med(flat):8.1f} {p95(flat):7.1f}")
    print("\nOne mail, minutes from sending until it is all sent and until the recipient has it.\n")
    print(f"{'delay':5} {'loss':>5} {'relayed':7} {'KB':>5} {'step':8} {'runs':>4} {'ok':>4} {'median':>7} {'95 % interval':>16} {'range':>14}")
    for k in sorted(k for k in data if k[0] == "mail" and k[5] != "fragments"):
        v = data[k]
        m, lo, hi = boot(v, med, rng)
        good = [x / 60000 for r in v for x, o in r if o]
        print(f"{k[1]:5} {k[2]:5.2f} {k[3]:7} {k[4]:5} {k[5]:8} {len(v):4} {len(good):4} {m / 60:7.1f} [{lo / 60:6.1f}, {hi / 60:6.1f}]"
              + (f" {min(good):6.1f}-{max(good):.1f}" if good else ""))


p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
p.add_argument("what", choices=["run", "report"])
p.add_argument("out", type=pathlib.Path)
p.add_argument("--cp", help="class path")
p.add_argument("--jobs", type=int, default=os.cpu_count())
p.add_argument("--nodes", type=int, default=20)
p.add_argument("--items", type=int, default=30)
p.add_argument("--ops-seeds", type=int, default=30)
p.add_argument("--mail-seeds", type=int, default=20)
args = p.parse_args()
if args.what == "run" and not args.cp:
    p.error("run needs --cp")
sys.exit(run(args) if args.what == "run" else report(args))

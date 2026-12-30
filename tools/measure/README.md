# Measuring on the real I2P network, many times

`tegami-measure` makes one run. This directory repeats it, keeps every single
result, and says how sure the numbers are. It is for the datagram and DHT tables of
[m5.md](../../docs/milestones/m5.md), which come from one run each.

## Running

On a Linux host with Docker, JDK 21 and Python 3.9, with TCP and UDP 23451 to 23454
open to the Internet:

```
./gradlew :tegami-daemon:installDist
export I2P_IMAGE_TAG=... I2PD_IMAGE_TAG=...      # fixed versions, not "latest"
docker compose -f dev/docker-compose.yml -f tools/measure/compose.measure.yml \
    --profile two-routers --profile i2pd up -d
dev/wait-i2cp.sh 127.0.0.1:7654                  # and 17654, 27654, 37654
# wait: at least 2 hours, better a day
tools/measure/run-blocks.sh results 1 20
tools/measure/analyze.py results --tex tables.tex
```

A block has every condition once, in random order: 3 datagram and 6 DHT runs, about
3 to 4 hours. `run-blocks.sh` goes on where it stopped when it is started again.

| Condition | Sends | Receives |
| --- | --- | --- |
| `java` | Java I2P | Java I2P |
| `mixed-L` | i2pd at its default of 32 KB/s | Java I2P |
| `mixed-P` | i2pd with `bandwidth = P` | Java I2P |

Each DHT condition runs with `findTimeout` 10 s (as released) and 30 s.
In each run a store is timed twice, until 3 nodes have confirmed (`store, 3 acks`) and until all
have answered or timed out (`store, all answered`).

## Compared with the runs in m5.md

- The `mixed` run had i2pd at its default bandwidth. `dev/i2pd/i2pd.conf` was changed to
  P after it (77a24cb), so today's `Measure` workflow does not repeat it. `mixed-L` does.
- The `java` run was made before 679c968 and the `mixed` run after it, so the two differ in
  the router *and* the program. To repeat them as they were, build 03377a2 and
  9085e2b; those have no `--raw` and `--find-timeout-s`, only the report.
- `--find-timeout-s 30` is not the old program: other changes to
  waiting came later and stay in force.
- From 1af984c on, stored packets carry 12 bits of proof of work.
- The routers had 15 minutes to integrate.

## What is measured, and what is not

- Delays are one-way. Both ends are in one process and use one monotonic clock, so
  no clocks have to agree.
- Datagrams of one run share tunnels, so the run is the unit, not the datagram.
  1000 datagrams in one run are one observation of the network.
- `p95 of sent` counts a lost datagram as infinitely late. `p95 of arrived` looks better the
  more is lost.
- Failed runs are counted in the tables. Look at them before leaving any out.
- All routers of this setup share one host and one address. For other places see below.
- Relays are not measured here. `tegami-measure network` measures them on the network in use, see
  [measuring.md](../../docs/measuring.md); for a simulated one see below.

## Routers in different places

Forward the I2CP port of a remote router and name it in a file of conditions:

```
ssh -N -L 47654:127.0.0.1:7654 other-host
printf 'java-remote\t127.0.0.1:47654\t127.0.0.1:7654\n' > remote.tsv
CONDITIONS=remote.tsv tools/measure/run-blocks.sh results-remote 1 20
```

The program and its clock stay in one place. Half the round trip of the SSH
connection is added to each delay; note it (`ping`). Never open I2CP to the Internet:
it has no authentication.

## Being a good guest

The nodes form a DHT of their own and never contact production nodes. A datagram run
sends about 29 MB at about 32 KB/s, multiplied by the hops of the tunnels, which others carry. Let the
routers take part in the network for others, and do not run many copies.

## Relays, on a simulated network

`relay_sim.py` runs `RelaySimulation` (test sources of `tegami-core`) over many seeds in virtual time:
single stores and fetches, with and without sending lost relay packets again, and whole mails of 1 KB to 1 MB.

```
./gradlew :tegami-core:relaySimulationClasspath
tools/measure/relay_sim.py run sim --cp "$(cat tegami-core/build/relaysim.classpath)"
tools/measure/relay_sim.py report sim
```

840 runs, about an hour on two cores. The same seed gives the same result. The simulated network has no limits of
bandwidth, and computing takes no time there, so on I2P everything takes longer: 1 MB took
56 minutes with 0.5.1, against 15 to 30 simulated.

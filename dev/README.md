# Development routers

Docker Compose definitions for the I2P routers used in development and in
the transport tests (implementation plan, M2). Requires Docker with Compose v2.

| Service | Router | I2CP | Console |
| --- | --- | --- | --- |
| `i2p-a` | Java I2P (`geti2p/i2p`) | 127.0.0.1:7654 | http://127.0.0.1:7657 |
| `i2p-b` (profile `two-routers`) | Java I2P | 127.0.0.1:17654 | http://127.0.0.1:17657 |
| `i2pd` (profile `i2pd`) | i2pd with I2CP enabled | 127.0.0.1:27654 | http://127.0.0.1:27070 |

    docker compose -f dev/docker-compose.yml up -d i2p-a
    TEGAMI_I2CP=127.0.0.1:7654 ./gradlew :tegami-transport:test

With one Java I2P router, the contract tests use zero-hop tunnels: the router
delivers between its own destinations, so no connection to the I2P network is
needed and the tests run within a minute of the router starting. i2pd always
looks lease sets up from floodfills, even for its own destinations, so with
i2pd the tests need the router to be on the I2P network; the warm-up before
the tests waits up to 10 minutes for that (see docs/milestones/m2.md). With two routers
(`TEGAMI_I2CP_B`), datagrams cross the real I2P network; give the routers
5–10 minutes to integrate first.

- Pin image tags with `I2P_IMAGE_TAG` and `I2PD_IMAGE_TAG` and record them with
  any measurement.
- Java I2P state stays in `dev/data/` (ignored by git); delete a router's
  directory to start afresh. i2pd runs as an unprivileged user, so its state
  is in the named volume `tegami-dev_i2pd-data` instead; reset it with
  `docker compose -f dev/docker-compose.yml --profile i2pd down -v`.
- `dev/wait-i2cp.sh HOST:PORT` waits until a router actually answers I2CP.
  An open host port is not enough: docker-proxy accepts connections even when
  the container has crashed.
- Never use the production built-in nodes for tests.

## Measuring on the real I2P network

The `Measure` workflow (Actions > Measure > Run workflow) starts these
routers on a GitHub runner, lets them join the I2P network, and runs
`tegami-measure` (docs/milestones/m5.md). Locally, the same works against
`i2p-a` and `i2p-b`:

```
./gradlew :tegami-daemon:installDist
M=tegami-daemon/build/install/tegami-node/bin/tegami-measure
$M datagram --from 127.0.0.1:17654 --to 127.0.0.1:7654 --count 100
$M dht --i2cp 127.0.0.1:17654,127.0.0.1:7654
```

# I2P-Tegami

[![CI](https://github.com/mhatta/i2p-tegami/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/mhatta/i2p-tegami/actions/workflows/ci.yml)
[![Fuzz](https://github.com/mhatta/i2p-tegami/actions/workflows/fuzz.yml/badge.svg?branch=main)](https://github.com/mhatta/i2p-tegami/actions/workflows/fuzz.yml)
[![Release](https://img.shields.io/github/v/release/mhatta/i2p-tegami?include_prereleases)](https://github.com/mhatta/i2p-tegami/releases)
[![License](https://img.shields.io/github/license/mhatta/i2p-tegami)](LICENSE)

I2P-Tegami ("tegami" is Japanese for *letter*) is a serverless, anonymous,
end-to-end encrypted mail system that runs on top of [I2P](https://i2p.net/).
It is the successor to [I2P-Bote](https://github.com/mhatta/i2p.i2p-bote) and
keeps Bote's design: mail is stored encrypted in a Kademlia DHT run by the
users themselves, so there is no mail server to seize or shut down. Unlike
Bote, Tegami requires post-quantum cryptography and is not wire-compatible
with Bote.

**Status: early.** Releases are numbered 0.x: the protocol may still change,
and then all have to update together. 0.4.0 did so: it and later versions
cannot exchange mail with 0.3.0, and
[everybody got a new address](docs/releases/0.4.0.md). 0.5.0 to 0.6.1
work together with 0.4.0.
Tegami has had no outside review, so do not rely on it where a mistake would
hurt someone. Mail travels through four built-in nodes, all run by the
author, and whoever else runs Tegami. While there are so few nodes, their
operators can see when packets of which size arrive for which mailbox
identifier, though not the mail or who writes to whom.

## Installing

New here? [Getting started](docs/getting-started.md) goes from installing to
the first mail, and shows how to run a node. It also has
[an address that answers](docs/getting-started.md#nobody-to-write-to), to try it out.

You need a running I2P router. The files are on the
[releases page](https://github.com/mhatta/i2p-tegami/releases); each release
says what changed and what has to be updated together.

**The plugin**, for the Java I2P router 2.9.0 or later on Java 17 or later:

1. Copy `tegami_at_mail.i2p.crt` to `certificates/plugin/` in the router's
   configuration directory, making the directory if needed:
   `%LOCALAPPDATA%\I2P` on Windows, `~/.i2p` on Linux, or
   `/var/lib/i2p/i2p-config` for the Debian package. Keep the file's name.
2. In the router console, open <http://127.0.0.1:7657/configplugins> and
   install `tegami-VERSION.su3` from file.
3. Open <http://127.0.0.1:7657/tegami/>, choose a password and make an
   address. Forgetting the password loses keys and mail: nobody can reset it.

The router looks for a later version whenever it has itself been updated, and
when you ask it to on the page where you installed the plugin. In between,
watch the releases here.

**tegami-mail** (from 0.3.0), to read and write mail without the Java I2P
router, for example with i2pd: install `tegami-mail_VERSION-1_all.deb` on Debian
or Ubuntu, or unpack `tegami-mail-VERSION-windows-x64.zip` on Windows. Turn on
I2CP in the router, start `tegami-mail`, and its page opens in the browser. See
[its notes](docs/milestones/tegami-mail.md).

**A node**, to support the network without a mailbox: install
`tegami-node_VERSION-1_all.deb` on Debian or Ubuntu, or unpack
`tegami-node-VERSION-windows-x64.zip` on Windows and follow
`windows/README.txt`. It needs a router with I2CP enabled, Java I2P or i2pd.
Every node run by someone else makes the network better.

**The Android app** (from 0.3.0), for Android 8.0 or later: install
`tegami-android-VERSION.apk`. It needs I2P or i2pd on the same device, with I2CP
enabled; the app says how. On Android 11 and before, take 0.6.1 or later: 0.5.0 to
0.6.0 do not work there.

**Before you update** from 0.4.0, copy the data directory if you may want to go
back: 0.4.0 cannot read what 0.5.0 has opened
([its notes](docs/releases/0.5.0.md#updating)).

Found a weakness? See [SECURITY.md](SECURITY.md).

## Design in brief

- **Cipher suite PQ1, hybrid only.** X-Wing (ML-KEM-768 + X25519) for
  encryption, a composite Ed25519 + ML-DSA-65 signature, ChaCha20-Poly1305,
  HKDF-SHA-256, Argon2id. There is no negotiation and no non-PQ suite.
- **Short, fixed-length addresses.** `tg1…` (63 characters) is a hash of
  the long-term signing key and of an SLH-DSA (SPHINCS+) reserve key, written
  `tg1…@tegami` for ordinary mail clients. Encryption keys travel in a signed
  key bundle and are rotated, which gives forward secrecy.
- **I2CP only.** Tegami connects to an existing I2P router (Java I2P or
  i2pd) and uses repliable datagrams (Datagram2). It never embeds a router.

The protocol is specified, provisionally, in [docs/spec](docs/spec/README.md);
this code is its reference implementation.

## What it hides

Mail is end-to-end encrypted, and I2P hides your IP address. Since M7 a
node also sends its stores, reads and deletions through relays, other
Tegami nodes, so that the storage nodes do not see which destination reads
which mailbox (docs/milestones/m7.md). This needs enough relays: while too
few are known for a minute and a half, as on a young network, the plugin by default goes directly,
and then the storage nodes can see which mailboxes this router's Tegami
destination reads, and when. Settings → Privacy shows which is the case,
and can require relays. The setup screen says so too.

## Modules

| Module | Contents | Milestone |
| --- | --- | --- |
| `tegami-crypto` | Suite PQ1, addresses, encrypted local storage | M0 |
| `tegami-protocol` | Data and communication packets, their validation, relay layers and return paths | M1 |
| `tegami-transport` | I2CP/Datagram2 transport, simulated network, requests and responses with rate limits | M2 |
| `tegami-dht` | S/Kademlia DHT: routing table, lookups, storage-node rules, replication, deletion | M3 |
| `tegami-core` | Mail layer: identities and key rotation, sending, receiving, private mailboxes, encrypted local storage | M4 |
| `tegami-client` | What the applications share: node and store, settings, received and sent mail, without a screen | M9 |
| `tegami-daemon` | Headless node (`tegami-node`) and the measurement tool (`tegami-measure`) | M5 |
| `tegami-mailserver` | Local SMTP and IMAP servers for mail programs, with STARTTLS | M8 |
| `tegami-engine` | What the programs with the web interface share: JSON API, SMTP and IMAP, the pages | M6, M8 |
| `tegami-plugin` | I2P router plugin: `tegami-engine` in the router console | M6 |
| `tegami-mail` | `tegami-engine` as a program of its own, with a web server on 127.0.0.1 | 0.3.0 |
| `tegami-echo` | An address that answers mail by itself, for new users to try; [in no package](tegami-echo/README.md) | 0.5.3 |
| `android` | The Android app, a Gradle build of its own; calls `tegami-client` directly | M9 |
| `tegami-testvectors` | Generator for the specification's test vectors | M0, M1 |

On the Android app (M9), see [android/README.md](android/README.md) and
docs/milestones/m9.md. To run a node, see
docs/milestones/m5.md; to make a release,
[docs/releases](docs/releases/README.md); to build, sign and install the plugin,
docs/milestones/m6.md; on relays, docs/milestones/m7.md; to read and send
Tegami mail with a mail program, docs/milestones/m8.md.

To add a language, see [docs/translating.md](docs/translating.md).

The protocol is described in [docs/spec](docs/spec/README.md), provisionally:
packet layouts, what each node has to check, and what is known to be weak.

## Building

Requires JDK 21 (the code targets Java 17 bytecode, as I2P does).

    ./gradlew build

Builds are reproducible: CI builds every jar twice and compares the bytes.

`gradle/verification-metadata.xml` holds the hash of every library, and the
build refuses one that differs. After changing a version in
`gradle/libs.versions.toml`, renew it and review the diff:

    ./gradlew --write-verification-metadata sha256 build

The Android build has a file of its own, `android/gradle/verification-metadata.xml`.

The Android app also needs the Android SDK, and is built apart:

    ./gradlew -p android :app:assembleDebug

### Tests against an I2P router

The transport tests also run against a real router when one is given:

    docker compose -f dev/docker-compose.yml up -d i2p-a
    TEGAMI_I2CP=127.0.0.1:7654 ./gradlew :tegami-transport:test

See [dev/README.md](dev/README.md) for i2pd and for two-router runs.

### Test vectors

`docs/test-vectors/` holds the test vectors for Appendix B of the
specification: `crypto-v1` (addresses, signatures, X-Wing, seals, storage)
and `protocol-v1` (key bundle, certificate, Email packets, mailbox keys, proof of work,
return path, node record). They are regenerated and compared on every build. After an
intended change, regenerate them with

    ./gradlew :tegami-testvectors:run --args=docs/test-vectors

and review the diff. `tools/crosscheck/` recomputes all of them with independent
Python implementations (kyber-py, dilithium-py, OpenSSL via `cryptography`,
the Argon2 reference implementation), parsing every packet from the layouts
in the specification:

    pip install -r tools/crosscheck/requirements.txt
    python3 tools/crosscheck/crosscheck.py
    python3 tools/crosscheck/crosscheck_protocol.py

### Fuzzing

Every decoder has a fuzz target in `tegami-protocol/src/test/java/.../fuzz/`.
The normal build runs them on a few thousand mutated inputs. For
coverage-guided fuzzing, get a [Jazzer](https://github.com/CodeIntelligenceTesting/jazzer)
release and run

    tools/fuzz/run-jazzer.sh /path/to/jazzer 3600

The `Fuzz` workflow does this nightly, one hour per target.

## Relation to I2P-Bote

Tegami inherits Bote's architecture and, where it still fits, Bote's code;
ported files keep their original copyright notices. So far the password cache
of the encrypted local store comes from Bote. Bote's cryptography (ElGamal,
ECDH/ECDSA, NTRU/GMSS via a patched FlexiProvider, scrypt + AES-CBC) has been
replaced entirely.

## License

GNU General Public License, version 3 or (at your option) any later version.
See [LICENSE](LICENSE), and [THIRD-PARTY.md](THIRD-PARTY.md) for the software
of others in the packages.

The X-Wing test vectors in `tegami-crypto/src/test/resources/xwing/` are
taken unmodified from draft-connolly-cfrg-xwing-kem-10.

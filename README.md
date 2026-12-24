# I2P-Tegami

I2P-Tegami ("tegami" is Japanese for *letter*) is a serverless, anonymous,
end-to-end encrypted mail system that runs on top of [I2P](https://i2p.net/).
It is the successor to [I2P-Bote](https://github.com/mhatta/i2p.i2p-bote) and
keeps Bote's design: mail is stored encrypted in a Kademlia DHT run by the
users themselves, so there is no mail server to seize or shut down. Unlike
Bote, Tegami requires post-quantum cryptography and is not wire-compatible
with Bote.

**Status: early development (milestones M0 to M8; no release yet).** The I2P
router plugin sends and receives mail through three built-in nodes, all run
by the author. While
there are so few nodes, their operators can see when packets of which size
arrive for which mailbox identifier, though not the mail or who writes to
whom. The protocol has not been reviewed; do not rely on it.

## Design in brief

- **Cipher suite PQ1, hybrid only.** X-Wing (ML-KEM-768 + X25519) for
  encryption, a composite Ed25519 + ML-DSA-65 signature, ChaCha20-Poly1305,
  HKDF-SHA-256, Argon2id. There is no negotiation and no non-PQ suite.
- **Short, fixed-length addresses.** `tg1…` (63 characters) is a hash of
  the long-term signing key, written `tg1…@tegami` for ordinary mail clients.
  Encryption keys travel in a signed key bundle and are rotated, which gives
  forward secrecy.
- **I2CP only.** Tegami connects to an existing I2P router (Java I2P or
  i2pd) and uses repliable datagrams (Datagram2). It never embeds a router.

The protocol specification (draft, in Japanese) is maintained alongside this
repository; this code is its reference implementation.

## What it hides

Mail is end-to-end encrypted, and I2P hides your IP address. Since M7 a
node also sends its stores, reads and deletions through relays, other
Tegami nodes, so that the storage nodes do not see which destination reads
which mailbox (docs/milestones/m7.md). This needs enough relays: while too
few are known, as on a young network, the plugin by default goes directly,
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
| `tegami-plugin` | I2P router plugin: JSON API and web interface in the router console | M6, M8 |
| `android` | The Android app, a Gradle build of its own; calls `tegami-client` directly | M9 |
| `tegami-testvectors` | Generator for the specification's test vectors | M0, M1 |

The Android app (M9) is being written: so far it sets up the router, the
store and an address, and receives and shows mail; see
[android/README.md](android/README.md). To run a node, see
docs/milestones/m5.md; to build, sign and install the plugin,
docs/milestones/m6.md; on relays, docs/milestones/m7.md; to read and send
Tegami mail with a mail program, docs/milestones/m8.md.

## Building

Requires JDK 21 (the code targets Java 17 bytecode, as I2P does).

    ./gradlew build

Builds are reproducible: CI builds every jar twice and compares the bytes.

The Android app also needs the Android SDK, and is built apart:

    ./gradlew -p android :app:assembleDebug

### Tests against an I2P router

The transport tests also run against a real router when one is given:

    docker compose -f dev/docker-compose.yml up -d i2p-a
    TEGAMI_I2CP=127.0.0.1:7654 ./gradlew :tegami-transport:test

See [dev/README.md](dev/README.md) for i2pd and for two-router runs.

### Test vectors

`docs/test-vectors/` holds the test vectors for Appendix C of the
specification: `crypto-v1` (addresses, signatures, X-Wing, seals, storage)
and `protocol-v1` (key bundle, Email packets, mailbox keys, proof of work,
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
See [LICENSE](LICENSE).

The X-Wing test vectors in `tegami-crypto/src/test/resources/xwing/` are
taken unmodified from draft-connolly-cfrg-xwing-kem-10.

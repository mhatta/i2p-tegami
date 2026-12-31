# I2P-Tegami protocol specification

Version 1, provisional. This describes the protocol as I2P-Tegami 0.4.0
to 0.6.0 speak it; it does not interoperate with 0.3.0 and before. It may still change
before 1.0, in ways that do not interoperate; nobody outside the project has
reviewed it. Where this text and the code disagree, one of them has a bug:
please report it.

The style follows Tor's specifications: what goes over the wire, what each
side does with it, and what an implementation has to get right.

1. [Preliminaries](01-preliminaries.md): notation, what the system does, threat model
2. [Cryptography](02-crypto.md): the suite, signatures, sealing, hash labels
3. [Addresses and key bundles](03-identities.md)
4. [Nodes and messages](04-nodes.md): I2P, node IDs, node records, requests and responses
5. [Data packets](05-data-packets.md): mail, fragments, mailboxes, proof of work
6. [The DHT](06-dht.md): routing, what a storage node does, replication, deletion
7. [Relays](07-relays.md): storing and fetching through other nodes
8. [Mail](08-mail.md): sending, receiving, private mailboxes, headers
9. [Parameters](09-parameters.md): every constant in one place
10. [Security considerations](10-security.md): what is known to be weak

Appendices, which do not concern interoperation:

- [A. Local storage](a-local-storage.md): how the reference implementation keeps keys and mail
- B. Test vectors: [crypto-v1](../test-vectors/crypto-v1.md) and
  [protocol-v1](../test-vectors/protocol-v1.md), with JSON files beside them

## Changes

| Date | Release | Change |
|---|---|---|
| 2026-12-31 | 0.6.1 | Nothing on the wire changed. The size of the network is taken from the lower end of several estimates (6.8). The ML-DSA key of a node is compared with the one it is known by, `NKH` (4.2); before, its record rested on Ed25519 alone, other than section 10 said. |
| 2026-12-31 | 0.6.0 | Nothing on the wire changed. Signing keys are replaced now, and addresses recovered from the copy of the reserve key (3.4); what becomes of private mailboxes then (8.4), and how long the certificate goes along (8.2). Lookups along separate paths (6.1), and storing in the region of a crowded key (6.8). Signed mail need not offer a private mailbox (8.4). There was no 0.5.4. |
| 2026-12-30 | 0.5.3 | Signing keys that were replaced can be read: certificates (3.4, 5.7), key bundles of VER 0x03 (3.2), REPLACED and CERTIFICATE in mail (5.2, 8.2, 8.3), storing and fetching them (6.4, 6.5). No program makes them yet; those up to 0.5.2 refuse them. The copy of a reserve key (3.5). How often to read a mailbox while a long mail arrives (8.3). |
| 2026-12-29 | 0.5.2 | Nothing on the wire changed. A sender who stops sending a mail must not delete the fragments that are stored (8.2). |
| 2026-12-29 | 0.5.1 | Nothing on the wire changed. Looking for a stored entry past a full page, and sending a message to a relay again (7.1); waiting for relays at the start (7, 10); how much of a mailbox to read at a time (8.3). |
| 2026-12-29 | 0.5.0 | Nothing on the wire changed. How to change `POW`, and what to take meanwhile (3.3, 8.3); dropping unwanted mail (8.3); the form of a backup (A.4). |
| 2026-12-27 | 0.4.0 | **Not compatible with what was before.** Addresses of version 2, which commit to a reserve key (3.1). Key bundles carry its hash, and so does signed mail (`SRH`), under the signature; both have VER 0x02 (3.2, 5.2). Key bundles need proof of work (`WORK`, `BUNDLE_POW`, 5.5), and are dropped at `UNTIL` (6.4). The recipient limits what it remembers of senders (8.4). |
| 2026-12-26 | 0.3.0 | Nothing on the wire changed. When to stop waiting for nodes that do not answer, and when to ask those left alone (6.1); an Index entry may follow its Email packet at once through relays (8.2); how often to read which day, and each address on its own (8.3); several addresses in one program (10). |
| 2026-12-25 | 0.2.0 | First version of this text. Email packets carry random bytes (`RAND`) where they named the recipient's key (`KEMID`) up to 0.1.90. An Index entry can be improved by a second store; deletion records count only for items whose `DV` they match. Unsigned mail always goes to the public mailbox. Email packets carry proof of work of their own (`POW`), and storage nodes ask for 12 bits (`POW_FLOOR`). |

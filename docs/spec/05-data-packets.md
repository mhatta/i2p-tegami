# 5. Data packets

Data packets are what the DHT stores, and parts of them. Each begins with TYPE
(u8) and VER (u8, 0x01; 0x02 or 0x03 for key bundles, 0x02 for fragments). An unknown TYPE or VER makes a packet invalid.

| TYPE | Name | DHT key | Section |
|---|---|---|---|
| `E` | Email packet | KEY | 5.1 |
| `U` | fragment, inside an `E` | | 5.2 |
| `I` | Index of a mailbox | MBX | 5.4 |
| `B` | key bundle | BKEY | [3.2](03-identities.md#32-key-bundles) |
| `C` | part of a certificate | BKEY | 5.7 |
| `T` | deletion records, in responses | | 5.6 |
| `L` | peers, in responses | | [4.4](04-nodes.md#44-peer-lists-l) |
| `Z` | node record, in responses | | [4.2](04-nodes.md#42-node-ids-and-records) |

## 5.1. Email packets (E)

One Email packet carries one fragment of a mail. It is always 8192 bytes long.

| Field | Size | Content |
|---|---|---|
| TYPE, VER | u8, u8 | `'E'` (0x45), 0x01 |
| KEY | [32] | `H("tegami/email-key/v1", DV \| RAND \| SEALED)` |
| TIME | u64 | when it was stored; 0 from the sender (see [6.3](06-dht.md#63-time)) |
| DV | [32] | `H("tegami/dv/v1", DA)`, for deletion |
| RAND | [8] | random |
| POW | [10] | proof of work for KEY ([5.5](#55-proof-of-work)) |
| SLEN | u32 | length of SEALED, 8096 |
| SEALED | [SLEN] | `Seal(KEMPK, "tegami/mail/v1", "E" \| 0x01 \| DV \| RAND, U)` |

`RAND` MUST be random, and nobody may draw anything from it. It MUST NOT depend
on the recipient. (Up to 0.1.90 it was `KEMID`, by which every storage node could
look up the recipient among the public key bundles.)

A storage node MUST check the length, `POW` and `KEY`. As `KEY` covers `DV`,
`RAND` and `SEALED`, only `TIME` and `POW` can be changed on the way.

## 5.2. Fragments (U)

The sender compresses the message if that makes it shorter; the result is
`MSG_ALL`. It is cut into `NFR` pieces, and each goes into one fragment of 6960
bytes.

| Field | Size | Content |
|---|---|---|
| TYPE, VER | u8, u8 | `'U'` (0x55), 0x02 |
| MSID | [32] | message ID, random, the same in all fragments |
| DA | [32] | deletion key, random, different in each fragment |
| FRID | u16 | number of the fragment, from 0 |
| NFR | u16 | number of fragments, 1 to 3000 |
| HLEN, HDR | u16, [HLEN] | sender information, in fragment 0 only; else HLEN = 0 |
| CALG | u8 | 0 none, 1 raw Deflate (RFC 1951); the same in all fragments |
| MLEN, MSG | u32, [MLEN] | this fragment's piece of MSG_ALL |
| PAD | the rest | zeros; the recipient does not check them |

HDR:

| Field | Size | Present |
|---|---|---|
| FLAGS | u8 | always. bit 0 SIGNED, bit 1 PAIR, bit 2 REPLACED, bit 3 CERTIFICATE; other bits MUST be 0 |
| RCPT | [32] | always. `AH` of the recipient |
| MSIZE | u32 | always. length of MSG_ALL |
| MHASH | [32] | always. `H("tegami/msg/v1", CALG \| MSG_ALL)` |
| PAIRSEC, PAIRFROM | [32], u32 | with PAIR. A private mailbox for replies ([8.4](08-mail.md#84-private-mailboxes)) |
| SSIGPK | [1984] | with SIGNED. The sender's public signing keys |
| SRH | [32] | with SIGNED. The sender's `RH` ([3.1](03-identities.md#31-addresses)) |
| SKH, SHC | [32], [32] | with REPLACED. The sender's `KH` and `HC` ([3.4](03-identities.md#34-replaced-signing-keys)) |
| SIG | [3373] | with SIGNED. Composite signature, `CTX` = `"mail"`, over `MSID \| u16(NFR) \| FLAGS \| RCPT \| MSIZE \| MHASH`, then `PAIRSEC \| PAIRFROM` with PAIR, then `SRH`, then `SKH \| SHC` with REPLACED |

HLEN MUST be the length that FLAGS implies: 69 bytes, 36 more with PAIR, 5389 more
with SIGNED, and 64 more with REPLACED. REPLACED without SIGNED, or CERTIFICATE without REPLACED, is malformed.

With CERTIFICATE, MSG_ALL begins with the certificate, as it is, and the message follows, compressed or not. `MSIZE` and
`MHASH` cover both. The recipient cuts it off before decompressing.

The recipient MUST check that

- `DV` in the Email packet is `H("tegami/dv/v1", DA)`;
- all fragments agree on `NFR` and `CALG`, and each number occurs once;
- `RCPT` is its own `AH`, so that a signed mail cannot be passed on as if it had
  been written to someone else;
- `MSIZE` and `MHASH` match the assembled MSG_ALL;
- `SIG` is valid, if SIGNED is set.

If one of these fails, the mail is dropped. The sender's address is computed from
`SSIGPK` and `SRH`; with REPLACED, from `SKH` and `SRH`, and then it counts only if the certificate with the hash `SHC`
proves that `SSIGPK` is the key of that address ([8.3](08-mail.md#83-receiving)). PAIR without SIGNED is not an error,
but MUST be ignored.

The recipient MUST limit what decompression can give. The reference
implementation stops at 64 MiB, and above 4 MiB at 50 times the compressed size;
its sender leaves uncompressed what would exceed that.

A mail for a public mailbox MUST NOT have more than 16 fragments, and the
recipient SHOULD ignore longer ones there.

## 5.3. Mailboxes

A mailbox is a DHT key, different for every epoch `d`:

    MBX_pub(AH, d) = H("tegami/mbx/pub/v1",  AH | u32(d))
    MBX_pair(P, d) = H("tegami/mbx/pair/v1", P  | u32(d))

Everybody who knows the address can compute the first. Only the recipient and
the correspondent who was given the secret `P` can compute the second.

## 5.4. Index packets (I)

An Index lists the Email packets that arrived in a mailbox.

| Field | Size | Content |
|---|---|---|
| TYPE, VER | u8, u8 | `'I'` (0x49), 0x01 |
| MBX | [32] | the mailbox |
| NP | u16 | number of entries |
| NP times: KEY, DV, TIME, POW | [32], [32], u64, [10] | an Email packet's KEY and DV, when the entry was stored, and proof of work |

In a store request NP is 1 and TIME is 0.

## 5.5. Proof of work

    POW = ALG u8 | DIFF u8 | NONCE u64

| ALG | Meaning |
|---|---|
| 0 | none; all ten bytes MUST be 0 |
| 1 | the first DIFF bits of the hash below are 0 |
| 2 | reserved; invalid in version 1 |

    for an Index entry:    H("tegami/pow/v1", MBX | KEY | u8(DIFF) | NONCE)
    for an Email packet:   H("tegami/email-pow/v1", KEY | u8(DIFF) | NONCE)
    for a key bundle:      H("tegami/bundle-pow/v1", BKEY | u64(FROM) | u8(DIFF) | NONCE)

Other values are invalid. The difficulty of a proof is DIFF for ALG 1, and 0
for ALG 0.

Entries in the public mailbox MUST have at least the difficulty that the
recipient's bundle asks for (`POW`). Storage nodes cannot tell public from
private mailboxes. They MUST ask for `POW_FLOOR`, 12 bits, for every Index entry
and every Email packet, and `BUNDLE_POW`, 18 bits, for every key bundle; a sender
MUST do at least that much.

> The floor is set by what an honest sender can bear, not by what stops an
> attacker, since a graphics card does the work a thousand times faster than a
> phone. The largest mail has 3000 fragments, with two proofs each. At 12 bits
> that is 25 million hashes: about 15 seconds on a PC, and 41 on a fast phone of
> 2023 (Sony XQ-DQ44, 598,000 hashes a second).
> A key bundle is made once a day, so it can cost more: half a second on that phone.
> Without it, a node could be filled with bundles of made-up identities, at the price
> of a signature each, until it takes none from new users.

## 5.6. Deletion records (T)

| Field | Size | Content |
|---|---|---|
| TYPE, VER | u8, u8 | `'T'` (0x54), 0x01 |
| NP | u16 | number of records |
| NP times: KEY, DA, TIME | [32], [32], u64 | what was deleted, the proof, and when |

## 5.7. Certificates (C)

A certificate ([3.4](03-identities.md#34-replaced-signing-keys)) does not fit a relay request, and travels as three of these:

| Field | Size | Content |
|---|---|---|
| TYPE, VER | u8, u8 | `'C'` (0x43), 0x01 |
| BKEY | [32] | where the key bundles of the address are |
| SINCE | u64 | that of the certificate |
| PART | u8 | number of the piece, 0 to 2 |
| H_0, H_1, H_2 | 3 times [32] | hashes of all pieces |
| WORK | [10] | proof of work for storage nodes, like that of a key bundle with `SINCE` for `FROM`; the same in all three |
| DATA | the rest | the piece |

Whoever gets one MUST check that `DATA` fits its hash, and, if they asked for it, that `HC` computed from the three
hashes is the one they wanted. Only the whole certificate proves anything.

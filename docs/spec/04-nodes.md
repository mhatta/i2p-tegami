# 4. Nodes and messages

## 4.1. Use of I2P

A node opens one I2CP session. Its destination MUST have an Ed25519 signing key
(signature type 7) and be 391 bytes long: 256 bytes of public key field, 128
bytes of signing key field, and a certificate of type 5 (KEY) and length 4. Others
are malformed. The encryption type in the certificate is not checked.

All messages are Datagram2 (I2CP protocol 19, I2P proposal 163), from port 0
to port 0. The source is the datagram's signed source destination. The payload
MUST NOT exceed 30720 bytes. `i2cp.leaseSetEncType` SHOULD be `6,4`.

Nothing here depends on the encryption of I2P for the secrecy of mail.

## 4.2. Node IDs and records

    NODEID = H("tegami/node/v1", DEST)

A node cannot choose its ID, other than by making many destinations.

A node that works as a relay has a second set of keys, in its *node record*,
which it returns to anyone who asks (`O`):

| Field | Size | Content |
|---|---|---|
| TYPE, VER | u8, u8 | `'Z'` (0x5A), 0x01 |
| DLEN, DEST | u16, [DLEN] | the node's destination |
| NKEMPK | [1216] | X-Wing public key for relaying |
| NSIGPK | [1952] | ML-DSA-65 public key |
| PVER | u8 | highest protocol version the node speaks |
| FROM, UNTIL | u64, u64 | validity |
| SIG | [3373] | composite signature, `CTX` = `"node"`, over all fields above; the Ed25519 half is made with the destination's signing key |

Whoever uses it MUST check that `DEST` is the node asked, both halves of `SIG`,
and that the current time is in [`FROM`, `UNTIL`).

That is not enough to know that `NSIGPK` is the node's. The record names it itself, and
the destination vouches for it with Ed25519 only: whoever can forge that can make a record with an `NSIGPK` and
`NKEMPK` of their own, and both halves of `SIG` are valid. A node's key is therefore known by

    NKH = H("tegami/node-key/v1", NSIGPK)

and whoever uses records

- MUST refuse a record whose `NKH` is not the one that the program's list of built-in nodes gives for `DEST`, if it gives one;
- MUST otherwise remember the `NKH` that a node was first seen with, SHOULD keep it when the record has expired and
  over restarts, and MUST refuse records of that node with another. The number of nodes
  remembered MAY be limited; those not seen for longest go first.

A refused record does not replace one that is still valid. A node keeps `NSIGPK` as long as its destination: one that lost it is no
longer used as a relay by those who knew it, and has to make a new destination, too.

Relay keys SHOULD be replaced every 30 days, and old ones erased 7 days after
`UNTIL`.

## 4.3. Requests and responses

A message is one datagram:

| Field | Size | Content |
|---|---|---|
| PFX | [4] | `"TGM1"` |
| TYPE | u8 | see below |
| VER | u8 | 0x01 |
| CID | [32] | random for each request; the response repeats it |
| | | the fields of the type |

| TYPE | Name | Fields | DATA of the response |
|---|---|---|---|
| `S` | store | DLEN u32, DATA: an `E`, a `B`, a `C`, or an `I` with one entry | |
| `Q` | retrieve | DTYP u8 (`E`, `I`, `B`, `C`), KEY [32]; for `I` and `C` also MINPOW u8, BTIME u64, BKEY [32] | the data packet |
| `Y` | deletion query | KEY [32] | `T` |
| `D` | delete Email packet | KEY [32], DA [32] | |
| `X` | delete Index entries | MBX [32], N u8, N times (KEY [32], DA [32]) | |
| `F` | find close nodes | KEY [32] | `L` |
| `A` | peer list | | `L` |
| `O` | node record | | `Z` |
| `R` | relay request | [7.1](07-relays.md#71-relay-requests-r) | |
| `K` | relay return | [7.3](07-relays.md#73-the-way-back-k) | |
| `G` | fetch for another | [7.2](07-relays.md#72-fetching-g); never sent by itself | |
| `N` | response | STATUS u8, DLEN u32, DATA | |

    STATUS  0 success                  5 not enough proof of work
            1 general error            6 no space
            2 no data                  7 duplicate
            3 invalid packet           8 unsupported version
            4 invalid proof of work    9 rate limited

A node

- MUST drop a datagram with another `PFX` or an unknown `TYPE`;
- SHOULD answer a request with an unknown `VER` with status 8;
- SHOULD answer a request whose header is good but whose fields are malformed
  with status 3;
- MUST drop a response unless its `CID` belongs to a request that is waiting,
  and that went to the same destination.

A request without a response after 30 seconds has failed.

A node MUST limit how many requests it takes from each destination, and from all
new destinations together, and answers those above the limit with status 9.
The reference implementation allows 60 at once and 2 a second.

## 4.4. Peer lists (L)

| Field | Size | Content |
|---|---|---|
| TYPE, VER | u8, u8 | `'L'` (0x4C), 0x01 |
| NP | u16 | at most 20 |
| NP times: DLEN, DEST, PVER | u16, [DLEN], u8 | a destination and the highest protocol version it speaks |

The answer to `F` holds the nodes closest to `KEY` that the node knows, without
itself; the answer to `A` those it heard from last, without recent failures.

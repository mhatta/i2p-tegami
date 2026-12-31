# 7. Relays

A node can store and fetch through others, so that storage nodes do not see who
stores or reads, and no single relay sees both who asks and what for.

The path is chosen by the one who asks, from nodes whose record it has checked,
and whose key is the one they are known by ([4.2](04-nodes.md#42-node-ids-and-records)).
No relay may occur twice in a path. The reference implementation uses two relays
each way, and needs to know three. It keeps the records it has, so that it knows
relays again as soon as it is started, and what it has to do before then waits for up to
90 seconds.

## 7.1. Relay requests (R)

| Field | Size | Content |
|---|---|---|
| SLEN | u32 | length of SEALED |
| SEALED | [SLEN] | `Seal(NKEMPK, "tegami/relay/v1", "R" \| 0x01, LAYER)` |
| TPAD | the rest | random |

The whole message, from `PFX` on, MUST be 16384 bytes. LAYER is

| Field | Size | Content |
|---|---|---|
| ACTION | u8 | 1 forward, 2 execute |
| DLY | u32 | seconds to wait first |
| NLEN, NEXT | u16, [NLEN] | with ACTION 1 the next relay's destination; else NLEN = 0 |
| ILEN, INNER | u32, [ILEN] | a message: with ACTION 1 an `R`; with ACTION 2 an `S`, `Y`, `D`, `X` or `G` |

A relay that gets an `R`

1. opens it with one of its relay keys, or refuses with status 3;
2. refuses with status 9 if it already carries as much as it wants to;
3. refuses with status 7 one whose SEALED it has taken before;
4. answers with status 0;
5. waits `DLY` seconds, at most 600;
6. with ACTION 1 gives INNER a new random `CID`, pads it with new random bytes to
   16384 and sends it to NEXT; with ACTION 2 does what INNER asks, in its own
   name, as if it had thought of it itself.

The inner `R` in a layer is not padded, and its length is not checked.

Status 0 means only that the first relay took the request. Someone who stores
through relays SHOULD look, through others, whether the item arrived, and
repeat the store if not. An Index page that is full says nothing about the entries
after it: the search goes on with the next page.

A message to a relay, `R` or `K`, that gets no answer SHOULD be sent again once, the
same one, for instance after 8 seconds: many datagrams make up one relayed request, and
each lost one would cost all of it. Status 7 then means that the first arrived.

A relay MUST remember what it opened for at least 24 hours. It SHOULD do so for
as long as it keeps the key; the reference implementation does not
([section 10](10-security.md)).

## 7.2. Fetching (G)

`G` is the INNER of the last layer:

| Field | Size | Content |
|---|---|---|
| DTYP, KEY | u8, [32] | what to fetch: `E`, `I`, `B`, `C`, or `T` for a deletion record; for `I` and `C` with MINPOW, BTIME and BKEY as in `Q` |
| FLEN, FIRST | u16, [FLEN] | the first relay of the way back |
| RET | [6336] | the way back, 7.3 |

The relay looks the item up in the DHT and sends a `K` with it to FIRST. The
DATA of that `K` is

    STATUS u8 (0 found, 2 not) | LEN u32 | PAYLOAD [LEN] | random

and MUST be 9216 bytes. PAYLOAD is the data packet; for an Index it is
`MORE u8 | [BTIME u64 | BKEY [32]] | I packet`, where the cursor is there if
MORE is 1.

The relay that fetches MUST NOT be on the way back: it knows what is asked for,
and the last relay of the way back knows who asks.

## 7.3. The way back (K)

RET is four blocks of 1584 bytes. Those not used are random. Block `i` is

    BLOCK_i = Seal(NKEMPK_i, "tegami/ret/v1", "K" | 0x01, HOP_i)
    HOP_i   = FINAL u8 | NLEN u16 | NEXT [NLEN] | K_i [32] | DLY u32 | zeros    [448]

FINAL is 1 if NEXT is the one who asked. `K` has the fields

| Field | Size | Content |
|---|---|---|
| RET | [6336] | the blocks |
| DLEN, DATA | u32, [DLEN] | the answer, one layer more after each relay |

A node that gets a `K` first tries whether it answers a request of its own. If
not, it is the relay, and

1. opens the first block, or refuses with status 3;
2. refuses with status 9 or 7 as for an `R`, by the first block: a layer key MUST
   NOT be used twice, with the same nonce;
3. computes `DATA' = SymSeal(K_i, "tegami/ret-layer/v1", empty, DATA)`;
4. drops the first block and appends a random one;
5. waits `DLY` seconds, at most 600, and sends RET and DATA' in a new `K` with a
   new `CID` to NEXT.

The one who asked knows all `K_i` and takes the layers off, the last one first.
Each way back MUST be used once only, and the answer MUST be checked like any
answer from a storage node.

## 7.4. Limits

A relay MUST limit how many packets it carries. The reference implementation
takes 1000 at a time, and 100 from or to the same node.

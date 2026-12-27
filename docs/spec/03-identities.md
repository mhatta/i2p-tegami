# 3. Addresses and key bundles

## 3.1. Addresses

An identity has a long-term composite signing key, and a reserve key. Its address
is a hash of the public halves of both:

    KH   = H("tegami/skey/v2", SUITE | SIGPK_ED | SIGPK_MLDSA)   [32]
    RH   = H("tegami/rkey/v2", RALG | RPK)                       [32]
    AH   = H("tegami/addr/v2", KH | RH)                          [32]
    CHK  = H("tegami/chk/v1", 0x02 | AH)[0:4]
    ADDR = "tg1" | Base32(0x02 | AH | CHK)                       63 characters

`SUITE` (u8) is that of the signing key, 0x01 for PQ1. `RALG` (u8) is the kind of
reserve key, 0x01 for SLH-DSA-SHA2-192s, and `RPK` its public key. `0x02` is the
version of the address format.

Everywhere else only `RH` is seen, never `RPK`. An implementation MUST NOT refuse a
bundle or a mail because of an `RH` it knows nothing about: that is so for all of them.

The reserve key signs nothing in this version. It is there so that a later version
can let an identity replace its signing keys and keep its address, should they be
stolen or their algorithms be broken; it rests on a hash function alone. Added
later, it would have changed every address. Each identity MUST have a reserve key
of its own, and MUST NOT share its seed with another.

Version 0x01, which I2P-Tegami used up to 0.3.0, had
`AH = H("tegami/addr/v1", SIGPK_ED | SIGPK_MLDSA)` and no reserve key. It MUST NOT
be written to. A program SHOULD say so when it is given such an address, and not
that it is mistyped.

A reader strips white space at both ends, turns upper case into lower case, and
MUST then check the prefix, the length, the Base32, the version and `CHK`.

Mail programs see `ADDR@tegami`. `tegami` is not a real domain, and exists
only in the local SMTP and IMAP interfaces and in mail headers.

A QR code holds `ADDR@tegami` and nothing else.

## 3.2. Key bundles

Mail is encrypted to a medium-term X-Wing key, which its owner replaces
regularly. The key bundle binds it to the address. It is stored in the DHT at

    BKEY = H("tegami/bundle/v1", AH)

| Field | Size | Content |
|---|---|---|
| TYPE | u8 | `'B'` (0x42) |
| VER | u8 | 0x02 |
| SIGPK_ED | [32] | Ed25519 public key |
| SIGPK_MLDSA | [1952] | ML-DSA-65 public key |
| RH | [32] | hash of the reserve key (3.1) |
| KEMPK | [1216] | X-Wing public key |
| KEMID | [8] | `H("tegami/kemid/v1", KEMPK)[0:8]` |
| FROM | u64 | KEMPK is valid from this time |
| UNTIL | u64 | and up to, not including, this one |
| POW | u8 | proof of work asked for in the public mailbox, in bits |
| SIG | [3373] | composite signature, `CTX` = `"bundle"`, over all fields above |
| WORK | [10] | proof of work for storage nodes ([5.5](05-data-packets.md#55-proof-of-work)) |

A bundle is 6642 bytes.

Whoever uses or stores a bundle MUST check that

1. `AH` computed from it is the one expected: that of the address, or the one
   behind the DHT key;
2. `KEMID` matches `KEMPK`;
3. `SIG` is valid;
4. `FROM` < `UNTIL`, and `UNTIL` - `FROM` is at most 90 days.

A storage node MUST also check `WORK`, and SHOULD do so first; others need not. A
sender MUST also check that the current time is in [`FROM`, `UNTIL`), and
SHOULD refuse a bundle that asks for more work than it can do in reasonable
time. The reference implementation refuses more than 20 bits.

## 3.3. Rotation

An encryption key SHOULD be valid for 30 days, and its successor be made and
published at least 7 days before it ends. The secret key MUST be erased
`RETENTION` (100 days) after `UNTIL`: no mail for it can still be in the DHT.
From then on nobody can open that mail, whatever keys leak later.

The owner stores the bundle again every 24 hours and after each rotation.

To ask for more or less work (`POW`), the owner makes a new encryption key, too:
storage nodes and senders keep the bundle with the larger `FROM`, so one that differs
only in `POW` would not replace the one before. What to take from senders who do not know
of the change yet is in [8.3](08-mail.md#83-receiving).

There is no way yet to revoke or replace a signing key. The reserve key (3.1) is meant
for that.

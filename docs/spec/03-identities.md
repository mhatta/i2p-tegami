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

The reserve key signs one thing only: that an identity has replaced its signing keys
(3.4), because they were stolen, or lost, or their algorithms broken. `KH` then stays that of
the first ones, and so does the address. The reserve key rests on a hash function alone. Each identity MUST have a reserve key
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

The bundle of an identity that has replaced its signing key (3.4) has VER 0x03 and is
6706 bytes. `SIGPK` is the new key, and two more fields follow `RH`, which `SIG` covers, too:

| Field | Size | Content |
|---|---|---|
| KH | [32] | that of the first signing key (3.1) |
| HC | [32] | hash of the certificate (3.4) |

Whoever uses or stores a bundle MUST check that

1. `AH` computed from it is the one expected: that of the address, or the one
   behind the DHT key;
2. `KEMID` matches `KEMPK`;
3. `SIG` is valid;
4. `FROM` < `UNTIL`, and `UNTIL` - `FROM` is at most 90 days;
5. with VER 0x03, the certificate with the hash `HC` is valid, and names `SIGPK` as well as the `KH` and `RH`
   of the bundle. With `KH` in it, anybody can make a bundle of VER 0x03 for any address: without the
   certificate it proves nothing.

A storage node MUST also check `WORK`, and SHOULD do so first; others need not. A
sender MUST also check that the current time is in [`FROM`, `UNTIL`), and
SHOULD refuse a bundle that asks for more work than it can do in reasonable
time. The reference implementation refuses more than 20 bits.

## 3.3. Rotation

An encryption key SHOULD be valid for 30 days, and its successor be made and
published at least 7 days before it ends. Everybody can read `FROM` and `UNTIL`, and a program that
makes new keys for all its addresses at the same moment would show whose they are. So the time for the next key MUST be chosen at random for
each address, and `FROM` MUST be that time, not the one at which the program came to it. The reference implementation takes 7 to
10.5 days before `UNTIL`. The first key of an address is valid since a random time in the day before it was made. The secret key MUST be erased
`RETENTION` (100 days) after `UNTIL`: no mail for it can still be in the DHT.
From then on nobody can open that mail, whatever keys leak later.

The owner stores the bundle again every 24 hours and after each rotation. When a store comes back from a backup, the network may
have a bundle for a key that was made later and is lost. Its `FROM` can be larger, and storage nodes answer status 7 to both. So
the owner SHOULD look at what is there, and make another key with a larger `FROM` if it is for one that is not at hand.
More on that is in [A](a-local-storage.md).

To ask for more or less work (`POW`), the owner makes a new encryption key, too:
storage nodes and senders keep the bundle with the larger `FROM`, so one that differs
only in `POW` would not replace the one before. What to take from senders who do not know
of the change yet is in [8.3](08-mail.md#83-receiving).

## 3.4. Replaced signing keys

A certificate says that an identity has a new signing key:

| Field | Size | Content |
|---|---|---|
| VER | u8 | 0x01 |
| KH | [32] | that of the first signing key (3.1) |
| RALG | u8 | 0x01, SLH-DSA-SHA2-192s |
| RPK | [48] | the public reserve key |
| SINCE | u64 | when the key was replaced |
| SUITE | u8 | that of the new key, 0x01 |
| SIGPK | [1984] | the new public signing keys |
| RSIG | [16224] | signature of the reserve key over `"tegami/succession/v1"` and all fields above |

It is 18299 bytes. `RSIG` is SLH-DSA as in FIPS 205, the pure variant with an empty context. Whoever
checks a certificate computes the address from `KH`, `RALG` and `RPK`, MUST compare it with the one expected,
and MUST check `RSIG`.

A certificate stands for itself: it does not name the one before, however often the key was replaced. Of
several for one address, the one with the largest `SINCE` counts, and all other keys count no more, the first one
included. One whose `SINCE` is more than a day in the future MUST be refused.

It is cut into three pieces, and has a hash made of theirs, so that each can be checked by itself:

    DATA_i = bytes 6100 i to 6100 (i + 1) of the certificate, i = 0, 1, 2; the last one is shorter
    H_i    = H("tegami/cert-part/v1", u8(i) | DATA_i)
    HC     = H("tegami/cert/v1", H_0 | H_1 | H_2)

It is stored where the key bundles of the address are ([5.7](05-data-packets.md#57-certificates-c)). The owner stores it
again whenever it stores its bundle, and first the certificate. With a new signing key it MUST also make a new
encryption key.

A program that has seen a valid certificate of an address SHOULD remember its `HC`, `SINCE` and signing key, and MUST then
refuse what is signed with an older key.

Whoever has a stolen store has the secrets of the private mailboxes, too. So with a new signing key, the owner gives
them up on both sides ([8.4](08-mail.md#84-private-mailboxes)).

If all that is left of an identity is the copy of its reserve key (3.5), it goes on in the same way: with a new signing
key and its certificate, and a new encryption key. What was sealed to the keys before cannot be opened. An owner who finds a certificate
for the own address with a larger `SINCE` than that of the key at hand SHOULD be told: the key was replaced
elsewhere, or the store comes from a backup made before.

> Programs up to 0.5.2 do not know certificates, and cannot write to an address whose key was replaced, nor read its signed
> mail. From 0.5.3 on they can. Keys can be replaced from 0.6.0 on.

## 3.5. The copy of a reserve key

The reserve key helps only if it is somewhere else than the signing key. So that a user can keep it on paper, it
has a form like that of an address:

    CHK  = H("tegami/copy/v1", 0x01 | RALG | SEED | KH)[0:4]
    COPY = "tgk1" | Base32(0x01 | RALG | SEED | KH | CHK)        116 characters

`SEED` is that of [A.3](a-local-storage.md#a3-the-reserve-key). With `KH`, the copy is all that is needed to make a
certificate for a new signing key. It does not open any mail.

A reader ignores white space and the difference between upper and lower case, and MUST check the prefix, the
length, the Base32, the versions and `CHK`. A program SHOULD tell its user what they have there when they give it a
copy in the place of an address, and MUST NOT send it anywhere. A QR code holds `COPY` and nothing else.

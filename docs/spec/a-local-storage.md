# Appendix A. Local storage

This does not concern other nodes. It is written down so that others can judge
how the reference implementation keeps keys and mail.

## A.1. Master key

    MK = Argon2id(password, SALT, M, T, P)      [32]

by default with M = 65536 KiB, T = 3, P = 1. `derivparams`, not encrypted, holds

| Field | Size | Content |
|---|---|---|
| MAGIC | [4] | `"TGdp"` |
| VER | u8 | 0x01 |
| ALG | u8 | 0x01, Argon2id version 0x13 |
| M, T, P | u32, u32, u32 | memory in KiB, passes, lanes |
| SALT | [16] | random |

A reader MUST refuse values outside 1 <= T <= 16, 1 <= P <= 16 and
8P <= M <= 4194304 before it computes anything. Without a password MK is
random, and kept by the operating system's key store.

## A.2. Files

    IK    = HKDF-SHA256(MK, salt = empty, info = "tegami/store-index/v1")
    NK    = HKDF-SHA256(MK, salt = FSALT, info = "tegami/store-name/v1")
    FK    = HKDF-SHA256(MK, salt = FSALT, info = "tegami/store/v2")
    FNAME = HMAC-SHA256(IK, name)
    AAD   = SOF | VER | FNAME

| Field | Size | Content |
|---|---|---|
| SOF | [4] | `"TGef"` |
| VER | u8 | 0x02 |
| FSALT | [32] | random, new at every write |
| NAME | [144] | ChaCha20-Poly1305(NK, 0^12, AAD, u8(length) \| name \| zeros to 128) |
| DATA | the rest | ChaCha20-Poly1305(FK, 0^12, AAD, content) |

On disk a file is called `FNAME` in hexadecimal. Whoever does not know the password
sees how many files there are, their sizes and times, but not what they are.
Files cannot be exchanged for one another. That a file was replaced by its own
older version is not noticed.

The destination's private key and the relay keys are not encrypted, because the
node has to run before anyone enters a password. They MUST be readable by their
owner only. The peers and relays the node has met, and the keys these are known by
([4.2](04-nodes.md#42-node-ids-and-records)), are not encrypted either: whoever reads the files sees in which network the node was, but not
whose mail it fetched.

## A.3. The reserve key

A reserve key ([3.1](03-identities.md#31-addresses)) is kept as a random seed of 32 bytes, with `RPK` beside it:

    SK.seed | SK.prf | PK.seed = HKDF-SHA256(seed, salt = empty, info = "tegami/reserve/v2", L = 72)

These are the inputs of `slh_keygen_internal` in FIPS 205, 24 bytes each.

The user can have the seed erased after copying it ([3.5](03-identities.md#35-the-copy-of-a-reserve-key)). Then only `RPK` is
kept. The state notes when the user last showed that they have a copy, `KH` and the certificate of an identity that has
replaced its signing key, and of correspondents who have the `HC`, `SINCE` and a hash of the signing key. It also notes which of them are known to have the
own certificate, and the secrets of private mailboxes that were given up but are still read
([8.4](08-mail.md#84-private-mailboxes)).

An identity of version 0x01 keeps its signing and encryption keys, and gets a
reserve key and with it a new address when the store is first opened.

## A.4. Backups

A backup is one file that holds everything in the store, under a password of its own.

| Field | Size | Content |
|---|---|---|
| SOB | [4] | `"TGbk"` |
| VER | u8 | 0x01 |
| KDF | [34] | the same as `derivparams` (A.1), with a new SALT |
| FSALT | [32] | random |
| PIECES | the rest | the content in pieces of 65536 bytes, the last one of 0 to 65536 |

    MK = Argon2id(password, KDF)
    BK = HKDF-SHA256(MK, salt = FSALT, info = "tegami/backup/v1")
    piece i = ChaCha20-Poly1305(BK, 0^3 | u64(i) | u8(last), AAD, content i)

`i` counts from 0, `last` is 1 for the last piece and 0 for the others, and `AAD` is everything before the
pieces. So pieces cannot be exchanged or left out, nor the file cut off, without notice. A reader MUST refuse
M > 262144, since the file may come from anywhere. If the first piece does not open, the password is wrong.

The content is

| Field | Size | Content |
|---|---|---|
| MADE | u64 | when it was made, Unix time in milliseconds |
| MOVED | u8 | 1 if the store it was made of has stopped using the network since, else 0 |

and then, for each file of the store,

| Field | Size | Content |
|---|---|---|
| NAME | u8 length, bytes | the name (A.2); `state`, with the identities and their keys, comes first |
| TIME | u64 | when it was last written, Unix time in milliseconds |
| DATA | u32 length, bytes | the file, not encrypted again |

The destination's private key is not in it: a restored store is on another node. Nor are the application
passwords for mail programs, which open only the store they were made for.

Whoever restores a store MUST give each identity a new encryption key, with a FROM later than any it has, and publish
its bundle: the bundle on the network may be of a key made after the backup. Without that, mail would be encrypted
to a lost key until that bundle expires. FROM SHOULD be the time at which the key is made, since the lost one may be only minutes old. And
since everybody can read it, several identities MUST NOT get their keys at the same time: the reference
implementation renews one at once, and the others one after the other, 20 to 60 minutes apart.

Two copies of one store MUST NOT use the network at the same time, since
each deletes mail that the other has not seen. If MOVED is 0, copies of mail that were waiting to be sent are not sent
again, because the other store has probably sent them.

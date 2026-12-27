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
owner only.

## A.3. The reserve key

A reserve key ([3.1](03-identities.md#31-addresses)) is kept as a random seed of 32 bytes, with `RPK` beside it:

    SK.seed | SK.prf | PK.seed = HKDF-SHA256(seed, salt = empty, info = "tegami/reserve/v2", L = 72)

These are the inputs of `slh_keygen_internal` in FIPS 205, 24 bytes each.

An identity of version 0x01 keeps its signing and encryption keys, and gets a
reserve key and with it a new address when the store is first opened.

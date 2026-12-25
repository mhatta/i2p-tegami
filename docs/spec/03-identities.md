# 3. Addresses and key bundles

## 3.1. Addresses

An identity has a long-term composite signing key. Its address is a hash of the
public half:

    AH   = H("tegami/addr/v1", SIGPK_ED | SIGPK_MLDSA)      [32]
    CHK  = H("tegami/chk/v1", 0x01 | AH)[0:4]
    ADDR = "tg1" | Base32(0x01 | AH | CHK)                  63 characters

`0x01` is the version of the address format.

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
| VER | u8 | 0x01 |
| SIGPK_ED | [32] | Ed25519 public key |
| SIGPK_MLDSA | [1952] | ML-DSA-65 public key |
| KEMPK | [1216] | X-Wing public key |
| KEMID | [8] | `H("tegami/kemid/v1", KEMPK)[0:8]` |
| FROM | u64 | KEMPK is valid from this time |
| UNTIL | u64 | and up to, not including, this one |
| POW | u8 | proof of work asked for in the public mailbox, in bits |
| SIG | [3373] | composite signature, `CTX` = `"bundle"`, over all fields above |

A bundle is 6600 bytes.

Whoever uses or stores a bundle MUST check that

1. `AH` computed from it is the one expected: that of the address, or the one
   behind the DHT key;
2. `KEMID` matches `KEMPK`;
3. `SIG` is valid;
4. `FROM` < `UNTIL`, and `UNTIL` - `FROM` is at most 90 days.

A sender MUST also check that the current time is in [`FROM`, `UNTIL`), and
SHOULD refuse a bundle that asks for more work than it can do in reasonable
time. The reference implementation refuses more than 20 bits.

## 3.3. Rotation

An encryption key SHOULD be valid for 30 days, and its successor be made and
published at least 7 days before it ends. The secret key MUST be erased
`RETENTION` (100 days) after `UNTIL`: no mail for it can still be in the DHT.
From then on nobody can open that mail, whatever keys leak later.

The owner stores the bundle again every 24 hours and after each rotation.

Version 1 has no way to revoke a signing key.

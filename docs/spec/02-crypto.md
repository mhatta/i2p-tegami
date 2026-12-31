# 2. Cryptography

## 2.1. The suite

Version 1 has one suite, PQ1 (0x01). There is no negotiation, and no suite
without post-quantum algorithms will be defined.

| Purpose | Algorithm | Sizes in bytes |
|---|---|---|
| key encapsulation | X-Wing (ML-KEM-768 with X25519), draft-connolly-cfrg-xwing-kem-10 | seed 32, public key 1216, ciphertext 1120, shared secret 32 |
| signature | Ed25519 (RFC 8032) and ML-DSA-65 (FIPS 204), both | public key 32 + 1952, signature 64 + 3309 |
| reserve key | SLH-DSA-SHA2-192s (FIPS 205) | public key 48, signature 16224 |
| encryption | ChaCha20-Poly1305 (RFC 8439) | key 32, nonce 12, tag 16 |
| key derivation | HKDF-SHA-256 (RFC 5869) | |
| hash | SHA-256 | 32 |

All keys, and `DA`, `MSID`, `CID`, `RAND` and mailbox secrets below, MUST come
from a cryptographic random number generator.

## 2.2. Composite signatures

    M'  = "tegami/sig/v1" | u8(len(CTX)) | CTX | M
    SIG = Ed25519.Sign(SK_ED, M') | ML-DSA-65.Sign(SK_MLDSA, M')   [3373]

`CTX` says what the signature is for: `"bundle"`, `"mail"` or `"node"`. The
context of ML-DSA itself is empty, and its hedged variant is used.

A verifier MUST check both signatures, and accept only if both are valid.

The reserve key ([3.1](03-identities.md#31-addresses)) takes no part in these signatures,
and signs nothing yet.

## 2.3. Sealing to a public key

    Seal(PK, LABEL, AAD, PT):
        (SS, CT) = XWing.Encapsulate(PK)
        KEY = HKDF-SHA256(ikm = SS, salt = SHA-256(CT), info = LABEL, L = 32)
        return CT | ChaCha20-Poly1305(KEY, nonce = 0^12, AAD, PT)

The result is 1136 bytes longer than `PT`. The nonce can be constant because
every encapsulation gives a new key.

`Open` reverses this. Decapsulation never fails: a ciphertext for another key
shows as a failure of the tag.

## 2.4. Sealing with a shared key

    SymSeal(K, LABEL, AAD, PT):
        KEY = HKDF-SHA256(ikm = K, salt = empty, info = LABEL, L = 32)
        return ChaCha20-Poly1305(KEY, nonce = 0^12, AAD, PT)

`K` MUST be used once only.

## 2.5. Labels

| Label | Use |
|---|---|
| `tegami/skey/v2`, `tegami/rkey/v2`, `tegami/addr/v2`, `tegami/chk/v1` | address and its checksum ([3.1](03-identities.md#31-addresses)) |
| `tegami/copy/v1` | checksum of the copy of a reserve key ([3.5](03-identities.md#35-the-copy-of-a-reserve-key)) |
| `tegami/succession/v1`, `tegami/cert/v1`, `tegami/cert-part/v1` | certificates ([3.4](03-identities.md#34-replaced-signing-keys)) |
| `tegami/bundle/v1`, `tegami/kemid/v1` | key bundle ([3.2](03-identities.md#32-key-bundles)) |
| `tegami/sig/v1` | composite signatures (2.2) |
| `tegami/node/v1`, `tegami/node-key/v1` | node IDs, and hashes of nodes' ML-DSA keys ([4.2](04-nodes.md#42-node-ids-and-records)) |
| `tegami/mail/v1`, `tegami/email-key/v1`, `tegami/dv/v1` | Email packets ([5.1](05-data-packets.md#51-email-packets-e)) |
| `tegami/msg/v1` | hash of a whole message ([5.2](05-data-packets.md#52-fragments-u)) |
| `tegami/mbx/pub/v1`, `tegami/mbx/pair/v1` | mailboxes ([5.3](05-data-packets.md#53-mailboxes)) |
| `tegami/pow/v1`, `tegami/email-pow/v1`, `tegami/bundle-pow/v1` | proof of work ([5.5](05-data-packets.md#55-proof-of-work)) |
| `tegami/relay/v1`, `tegami/ret/v1`, `tegami/ret-layer/v1` | relays ([7](07-relays.md)) |
| `tegami/store/v2`, `tegami/store-name/v1`, `tegami/store-index/v1`, `tegami/backup/v1`, `tegami/reserve/v2` | local storage ([A](a-local-storage.md)) |

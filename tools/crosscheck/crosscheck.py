#!/usr/bin/env python3
# Copyright (C) 2026  Masayuki Hatta <mhatta@mhatta.org>
#
# This file is part of I2P-Tegami.
#
# I2P-Tegami is free software: you can redistribute it and/or modify
# it under the terms of the GNU General Public License as published by
# the Free Software Foundation, either version 3 of the License, or
# (at your option) any later version.
#
# I2P-Tegami is distributed in the hope that it will be useful,
# but WITHOUT ANY WARRANTY; without even the implied warranty of
# MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
# GNU General Public License for more details.
#
# You should have received a copy of the GNU General Public License
# along with I2P-Tegami.  If not, see <https://www.gnu.org/licenses/>.
"""
Independent check of docs/test-vectors/crypto-v1.json.

Recomputes every vector from the specification text with Python libraries that
share no code with the Java reference implementation (which uses BouncyCastle):

  ML-KEM-768  kyber-py        ML-DSA-65  dilithium-py
  SLH-DSA     slh-dsa
  X25519, Ed25519, ChaCha20-Poly1305, HKDF  cryptography (OpenSSL)
  Argon2id    argon2-cffi (reference C implementation)
  SHA-2, SHA-3, SHAKE  hashlib

Usage:
    pip install -r tools/crosscheck/requirements.txt
    python3 tools/crosscheck/crosscheck.py
"""

import base64
import hashlib
import hmac
import json
import pathlib
import sys

from argon2.low_level import Type, hash_secret_raw
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from cryptography.hazmat.primitives.asymmetric.x25519 import X25519PrivateKey, X25519PublicKey
from cryptography.hazmat.primitives.ciphers.aead import ChaCha20Poly1305
from cryptography.hazmat.primitives.kdf.hkdf import HKDF
from dilithium_py.ml_dsa import ML_DSA_65
from kyber_py.ml_kem import ML_KEM_768
from slhdsa import sha2_192s
from slhdsa.lowlevel import xmss
from slhdsa.lowlevel.addresses import Address

ROOT = pathlib.Path(__file__).resolve().parents[2]
VECTORS = ROOT / "docs/test-vectors/crypto-v1.json"
XWING_VECTORS = ROOT / "tegami-crypto/src/test/resources/xwing/draft-10-test-vectors.json"

RAW = serialization.Encoding.Raw
RAW_PUB = serialization.PublicFormat.Raw
failures = 0
checks = 0


def check(cond, what):
    global failures, checks
    checks += 1
    if not cond:
        failures += 1
        print("FAIL:", what)


def h(label, *parts):
    return hashlib.sha256(label.encode("ascii") + b"".join(parts)).digest()


def hkdf(ikm, salt, info, length=32):
    return HKDF(algorithm=hashes.SHA256(), length=length, salt=salt or None, info=info).derive(ikm)


def aead(key, aad, pt):
    return ChaCha20Poly1305(key).encrypt(b"\x00" * 12, pt, aad)


def b32(data):
    return base64.b32encode(data).decode().rstrip("=").lower()


def shake_input(name, n):
    return hashlib.shake_256(("tegami/testvector/v1/" + name).encode()).digest(n)


# ---------------------------------------------------------------- X-Wing (draft-10)

XWING_LABEL = bytes.fromhex("5c2e2f2f5e5c")


def x25519(k, u):
    # Raw RFC 7748 function. OpenSSL refuses an all-zero result, which X-Wing
    # does not; that cannot occur with these vectors.
    return X25519PrivateKey.from_private_bytes(k).exchange(X25519PublicKey.from_public_bytes(u))


def x25519_base(k):
    return X25519PrivateKey.from_private_bytes(k).public_key().public_bytes(RAW, RAW_PUB)


def xwing_expand(seed):
    e = hashlib.shake_256(seed).digest(96)
    pk_m, sk_m = ML_KEM_768.key_derive(e[0:64])
    sk_x = e[64:96]
    return sk_m, sk_x, pk_m, x25519_base(sk_x)


def xwing_combiner(ss_m, ss_x, ct_x, pk_x):
    return hashlib.sha3_256(ss_m + ss_x + ct_x + pk_x + XWING_LABEL).digest()


def xwing_keygen(seed):
    _, _, pk_m, pk_x = xwing_expand(seed)
    return pk_m + pk_x


def xwing_encaps(pk, eseed):
    pk_m, pk_x = pk[:1184], pk[1184:]
    ek_x = eseed[32:64]
    ct_x = x25519_base(ek_x)
    ss_x = x25519(ek_x, pk_x)
    ss_m, ct_m = ML_KEM_768._encaps_internal(pk_m, eseed[0:32])
    return xwing_combiner(ss_m, ss_x, ct_x, pk_x), ct_m + ct_x


def xwing_decaps(ct, seed):
    sk_m, sk_x, _, pk_x = xwing_expand(seed)
    ct_m, ct_x = ct[:1088], ct[1088:]
    ss_m = ML_KEM_768.decaps(sk_m, ct_m)
    return xwing_combiner(ss_m, x25519(sk_x, ct_x), ct_x, pk_x)


# ---------------------------------------------------------------- addresses


def reserve_key(seed):
    """RPK of a reserve key: SK.seed | SK.prf | PK.seed come from the 32-byte seed (FIPS 205, algorithm 18)."""
    s = hkdf(seed, b"", b"tegami/reserve/v2", 72)
    sk_seed, pk_seed = s[:24], s[48:]
    top = Address(sha2_192s.d - 1, 0)
    return pk_seed + xmss.XMSS(sha2_192s).node(sk_seed, 0, sha2_192s.h_m, pk_seed, top)


def address_hash(ed_pk, ml_pk, rpk):
    kh = h("tegami/skey/v2", b"\x01", ed_pk, ml_pk)
    return h("tegami/addr/v2", kh, h("tegami/rkey/v2", b"\x01", rpk))


def address_of(ah):
    chk = h("tegami/chk/v1", b"\x02", ah)[:4]
    return "tg1" + b32(b"\x02" + ah + chk), chk


def parse_address(s):
    s = s.strip().lower()
    if s.endswith("@tegami"):
        s = s[: -len("@tegami")]
    if not s.startswith("tg1") or len(s) != 63:
        return None
    body = s[3:]
    try:
        raw = base64.b32decode(body.upper() + "=" * (-len(body) % 8))
    except Exception:
        return None
    if b32(raw) != body:  # rejects non-zero padding bits
        return None
    if raw[0] != 2 or h("tegami/chk/v1", raw[:1], raw[1:33])[:4] != raw[33:37]:
        return None
    return raw[1:33]


def main():
    v = json.loads(VECTORS.read_text())

    # X-Wing: official draft-10 vectors, then Tegami's
    for t in json.loads(XWING_VECTORS.read_text()):
        seed = bytes.fromhex(t["seed"])
        check(xwing_keygen(seed).hex() == t["pk"], "xwing draft-10 pk")
        ss, ct = xwing_encaps(bytes.fromhex(t["pk"]), bytes.fromhex(t["eseed"]))
        check(ct.hex() == t["ct"] and ss.hex() == t["ss"], "xwing draft-10 encaps")
        check(xwing_decaps(ct, seed).hex() == t["ss"], "xwing draft-10 decaps")
    for t in v["xwing"]:
        seed = shake_input(t["name"] + "/seed", 32)
        eseed = shake_input(t["name"] + "/eseed", 64)
        check(seed.hex() == t["seed"] and eseed.hex() == t["eseed"], "xwing inputs " + t["name"])
        pk = xwing_keygen(seed)
        check(pk.hex() == t["pk"], "xwing pk " + t["name"])
        ss, ct = xwing_encaps(pk, eseed)
        check(ct.hex() == t["ct"] and ss.hex() == t["ss"], "xwing encaps " + t["name"])
        check(xwing_decaps(ct, seed) == ss, "xwing decaps " + t["name"])

    # labelled hashes
    for t in v["labelled_hash"]:
        check(h(t["label"], bytes.fromhex(t["x"])).hex() == t["h"], "H " + t["label"])

    # addresses and signing keys
    mldsa_sk = {}
    for t in v["address"]["valid"]:
        ed_seed = shake_input(t["name"] + "/ed25519-seed", 32)
        ml_seed = shake_input(t["name"] + "/mldsa-seed", 32)
        check(ed_seed.hex() == t["ed25519_seed"] and ml_seed.hex() == t["mldsa_seed"], "seeds " + t["name"])
        ed_pk = Ed25519PrivateKey.from_private_bytes(ed_seed).public_key().public_bytes(RAW, RAW_PUB)
        ml_pk, ml_sk = ML_DSA_65.key_derive(ml_seed)
        mldsa_sk[t["name"]] = (ed_seed, ml_sk, ed_pk, ml_pk)
        check(ed_pk.hex() == t["sigpk_ed"], "SIGPK_ED " + t["name"])
        check(ml_pk.hex() == t["sigpk_mldsa"], "SIGPK_MLDSA " + t["name"])
        reserve_seed = shake_input(t["name"] + "/reserve-seed", 32)
        rpk = reserve_key(reserve_seed)
        check(reserve_seed.hex() == t["reserve_seed"] and rpk.hex() == t["rpk"], "RPK " + t["name"])
        check(h("tegami/rkey/v2", b"\x01", rpk).hex() == t["rh"], "RH " + t["name"])
        ah = address_hash(ed_pk, ml_pk, rpk)
        addr, chk = address_of(ah)
        check(ah.hex() == t["ah"] and chk.hex() == t["chk"], "AH/CHK " + t["name"])
        check(addr == t["address"] and t["mail_address"] == addr + "@tegami", "address " + t["name"])
        check(parse_address(addr) == ah, "parse " + t["name"])
    for t in v["address"]["normalised"]:
        check(parse_address(t["input"]) is not None and address_of(parse_address(t["input"]))[0] == t["address"],
              "normalised " + repr(t["input"]))
    for t in v["address"]["invalid"]:
        check(parse_address(t["input"]) is None, "invalid accepted: " + t["reason"])

    # composite signatures
    for t in v["composite_signature"]:
        ed_seed, ml_sk, ed_pk, ml_pk = mldsa_sk[t["key"]]
        m = bytes.fromhex(t["message"])
        ctx = t["ctx"].encode("ascii")
        mp = b"tegami/sig/v1" + bytes([len(ctx)]) + ctx + m
        check(mp.hex() == t["message_prime"], "M' " + t["ctx"])
        sig_ed = Ed25519PrivateKey.from_private_bytes(ed_seed).sign(mp)
        sig_ml = ML_DSA_65.sign(ml_sk, mp, ctx=b"", deterministic=True)
        check(sig_ed.hex() == t["sig_ed25519"], "Ed25519 signature " + t["ctx"])
        check(sig_ml.hex() == t["sig_mldsa"], "ML-DSA-65 signature " + t["ctx"])
        check((sig_ed + sig_ml).hex() == t["sig"], "composite signature " + t["ctx"])
        check(ML_DSA_65.verify(ml_pk, mp, bytes.fromhex(t["sig_mldsa"]), ctx=b""), "ML-DSA verify " + t["ctx"])

    # Seal
    s = v["seal"]
    seed = shake_input("seal/kem-seed", 32)
    eseed = shake_input("seal/eseed", 64)
    pk = xwing_keygen(seed)
    check(seed.hex() == s["kem_seed"] and pk.hex() == s["kem_pk"] and eseed.hex() == s["eseed"], "seal inputs")
    ss, ct = xwing_encaps(pk, eseed)
    key = hkdf(ss, hashlib.sha256(ct).digest(), s["label"].encode())
    check(ss.hex() == s["ss"] and ct.hex() == s["kem_ct"] and key.hex() == s["aead_key"], "seal key")
    sealed = ct + aead(key, bytes.fromhex(s["aad"]), bytes.fromhex(s["plaintext"]))
    check(sealed.hex() == s["sealed"], "seal output")
    check(len(sealed) == 1120 + len(bytes.fromhex(s["plaintext"])) + 16, "seal length")

    # SymSeal
    s = v["symseal"]
    check(shake_input("symseal/k", 32).hex() == s["k"], "symseal input")
    key = hkdf(bytes.fromhex(s["k"]), b"", s["label"].encode())
    check(key.hex() == s["aead_key"], "symseal key")
    check(aead(key, bytes.fromhex(s["aad"]), bytes.fromhex(s["plaintext"])).hex() == s["output"], "symseal output")

    # local storage
    s = v["store"]
    salt = shake_input("store/salt", 16)
    check(salt.hex() == s["salt"], "store salt")
    mk = hash_secret_raw(s["password"].encode(), salt, time_cost=s["argon2id_t"], memory_cost=s["argon2id_m_kib"],
                         parallelism=s["argon2id_p"], hash_len=32, type=Type.ID, version=19)
    check(mk.hex() == s["mk"], "Argon2id MK")
    dp = (b"TGdp" + b"\x01\x01" + s["argon2id_m_kib"].to_bytes(4, "big") + s["argon2id_t"].to_bytes(4, "big")
          + s["argon2id_p"].to_bytes(4, "big") + salt)
    check(dp.hex() == s["derivparams"], "derivparams")
    fsalt = shake_input("store/fsalt", 32)
    fk = hkdf(mk, fsalt, b"tegami/store/v2")
    ik = hkdf(mk, b"", b"tegami/store-index/v1")
    nk = hkdf(mk, fsalt, b"tegami/store-name/v1")
    name = s["name"].encode()
    fname = hmac.new(ik, name, hashlib.sha256).digest()
    check(ik.hex() == s["ik"] and nk.hex() == s["nk"], "IK, NK")
    check(fname.hex() == s["fname"], "FNAME")
    check(fsalt.hex() == s["fsalt"] and fk.hex() == s["fk"], "FK")
    header = b"TGef\x02"
    padded = (bytes([len(name)]) + name).ljust(128, b"\x00")
    check((header + fsalt + aead(nk, header + fname, padded)
           + aead(fk, header + fname, bytes.fromhex(s["plaintext"]))).hex() == s["file"], "TGef file")

    print(f"{checks - failures}/{checks} checks passed")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())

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
Independent check of docs/test-vectors/protocol-v1.json.

Parses every packet byte by byte from the layouts in the specification and
recomputes signatures, seals, hashes, mailbox keys, proofs of work and the
return path with the same independent libraries as crosscheck.py.

Usage:
    pip install -r tools/crosscheck/requirements.txt
    python3 tools/crosscheck/crosscheck_protocol.py
"""

import hashlib
import json
import struct
import sys

from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey, Ed25519PublicKey
from cryptography.hazmat.primitives.ciphers.aead import ChaCha20Poly1305
from dilithium_py.ml_dsa import ML_DSA_65
from slhdsa import PublicKey, sha2_192s

import crosscheck as cc

V = json.loads((cc.ROOT / "docs/test-vectors/protocol-v1.json").read_text())
EMAIL_SIZE = V["params"]["EMAIL_SIZE"]
MAX_RET_HOPS = V["params"]["MAX_RET_HOPS"]
U_SIZE = EMAIL_SIZE - 96 - 1136

checks = 0
failures = 0


def check(cond, what):
    global checks, failures
    checks += 1
    if not cond:
        failures += 1
        print("FAIL:", what)


class Reader:
    def __init__(self, b):
        self.b, self.p = b, 0

    def take(self, n):
        assert self.p + n <= len(self.b), "short read"
        out = self.b[self.p:self.p + n]
        self.p += n
        return out

    def u8(self):
        return self.take(1)[0]

    def u16(self):
        return struct.unpack(">H", self.take(2))[0]

    def u32(self):
        return struct.unpack(">I", self.take(4))[0]

    def u64(self):
        return struct.unpack(">Q", self.take(8))[0]

    def rest(self):
        return self.take(len(self.b) - self.p)


def key(who):
    ed_seed = cc.shake_input(who + "/ed25519-seed", 32)
    ml_pk, ml_sk = ML_DSA_65.key_derive(cc.shake_input(who + "/mldsa-seed", 32))
    ed_pk = Ed25519PrivateKey.from_private_bytes(ed_seed).public_key().public_bytes(cc.RAW, cc.RAW_PUB)
    return ed_seed, ed_pk, ml_sk, ml_pk


def m_prime(ctx, m):
    return b"tegami/sig/v1" + bytes([len(ctx)]) + ctx.encode() + m


def verify_composite(ed_pk, ml_pk, ctx, m, sig):
    if len(sig) != 3373:
        return False
    mp = m_prime(ctx, m)
    try:
        Ed25519PublicKey.from_public_bytes(ed_pk).verify(sig[:64], mp)
    except InvalidSignature:
        return False
    return ML_DSA_65.verify(ml_pk, mp, sig[64:], ctx=b"")


def sign_det(ed_seed, ml_sk, ctx, m):
    mp = m_prime(ctx, m)
    return Ed25519PrivateKey.from_private_bytes(ed_seed).sign(mp) + ML_DSA_65.sign(ml_sk, mp, ctx=b"", deterministic=True)


def open_seal(seed, label, aad, sealed):
    ct, c = sealed[:1120], sealed[1120:]
    ss = cc.xwing_decaps(ct, seed)
    k = cc.hkdf(ss, hashlib.sha256(ct).digest(), label.encode())
    return ChaCha20Poly1305(k).decrypt(b"\x00" * 12, c, aad)


def destination(ed_pk):
    return b"\x42" * (256 + 96) + ed_pk + bytes.fromhex("05000400070004")


def main():
    alice = key("alice")
    bob = key("bob")
    reserve = {who: cc.reserve_key(cc.shake_input(who + "/reserve-seed", 32)) for who in ("alice", "bob")}
    rh = {who: cc.h("tegami/rkey/v2", b"\x01", rpk) for who, rpk in reserve.items()}
    bob_ah = cc.address_hash(bob[1], bob[3], reserve["bob"])
    bob_kem_seed = cc.shake_input("bob/kem-seed", 32)
    bob_kem_pk = cc.xwing_keygen(bob_kem_seed)

    # ---- key bundle (4.3)
    kb = V["key_bundle"]
    b = bytes.fromhex(kb["bundle"])
    check(len(b) == 6642, "bundle length")
    r = Reader(b)
    check(r.take(2) == b"B\x02", "bundle TYPE/VER")
    ed, ml, brh, kem, kemid = r.take(32), r.take(1952), r.take(32), r.take(1216), r.take(8)
    check(brh == rh["bob"], "bundle RH = bob")
    frm, until, pow_, sig = r.u64(), r.u64(), r.u8(), r.take(3373)
    work = r.take(10)
    check(r.p == len(b), "bundle fully parsed")
    check(ed == bob[1] and ml == bob[3], "bundle SIGPK = bob")
    check(kem == bob_kem_pk, "bundle KEMPK = X-Wing(bob/kem-seed)")
    check(kemid == cc.h("tegami/kemid/v1", kem)[:8] and kemid.hex() == kb["kemid"], "KEMID")
    check(cc.h("tegami/bundle/v1", bob_ah).hex() == kb["bkey"], "BKEY")
    check(cc.address_of(bob_ah)[0] == kb["address"], "bundle address")
    check((frm, until, pow_) == (kb["from"], kb["until"], kb["pow"]), "bundle FROM/UNTIL/POW")
    work_ok = lambda n: int.from_bytes(cc.h("tegami/bundle-pow/v1", cc.h("tegami/bundle/v1", bob_ah), struct.pack(">Q", frm),
                                            work[1:2], struct.pack(">Q", n)), "big") >> (256 - 18) == 0
    nonce = struct.unpack(">Q", work[2:])[0]
    check(work[:2] == b"\x01\x12" and work_ok(nonce) and not any(work_ok(n) for n in range(nonce)), "bundle WORK")
    check(frm < until <= frm + 90 * 86400000, "bundle validity rule")
    check(verify_composite(ed, ml, "bundle", b[:-3383], sig), "bundle signature verifies")
    check(sign_det(bob[0], bob[2], "bundle", b[:-3383]) == sig, "bundle signature is the deterministic one")

    # ---- copy of a reserve key (3.5)
    seed, kh = cc.shake_input("bob/reserve-seed", 32), cc.h("tegami/skey/v2", b"\x01", bob[1], bob[3])
    body = b"\x01\x01" + seed + kh
    copy = "tgk1" + cc.b32(body + cc.h("tegami/copy/v1", body)[:4])
    check(V["reserve_copy"]["copy"] == copy and len(copy) == 116, "copy of the reserve key")
    check(V["reserve_copy"]["grouped"].replace(" ", "") == copy, "copy in groups")

    # ---- replaced signing key (3.4, 5.7)
    ce = V["certificate"]
    bob2 = key("bob-2")
    c = bytes.fromhex(ce["certificate"])
    r = Reader(c)
    check(len(c) == 18299 and r.take(1) == b"\x01" and r.take(32) == kh, "certificate VER, KH")
    check(r.take(1) == b"\x01" and r.take(48) == reserve["bob"] and r.u64() == ce["since"], "certificate RPK, SINCE")
    check(r.take(1) == b"\x01" and r.take(1984) == bob2[1] + bob2[3], "certificate SIGPK = bob-2")
    rpk = PublicKey((reserve["bob"][:24], reserve["bob"][24:]), sha2_192s)
    check(rpk.verify_pure(b"tegami/succession/v1" + c[:r.p], c[r.p:]), "certificate signature verifies")
    check(not rpk.verify_pure(b"tegami/succession/v1" + c[: r.p - 1] + b"\x00", c[r.p :]), "and not for other data")
    bkey = cc.h("tegami/bundle/v1", bob_ah)
    pieces = [c[i : i + 6100] for i in range(0, len(c), 6100)]
    hashes = [cc.h("tegami/cert-part/v1", bytes([i]), p) for i, p in enumerate(pieces)]
    hc = cc.h("tegami/cert/v1", *hashes)
    check(hc.hex() == ce["hc"], "HC")
    works = set()
    for i, p in enumerate(ce["parts"]):
        p = bytes.fromhex(p)
        head = b"C\x01" + bkey + struct.pack(">Q", ce["since"]) + bytes([i]) + b"".join(hashes)
        check(p[: len(head)] == head and p[len(head) + 10 :] == pieces[i], f"C packet {i}")
        works.add(p[len(head) : len(head) + 10])
    w = works.pop()
    digest = int.from_bytes(cc.h("tegami/bundle-pow/v1", bkey, struct.pack(">Q", ce["since"]), w[1:]), "big")
    check(not works and w[:2] == b"\x01\x12" and digest >> (256 - 18) == 0, "WORK of the C packets")
    b = bytes.fromhex(ce["bundle"])
    r = Reader(b)
    check(len(b) == 6706 and r.take(2) == b"B\x03" and r.take(1984) == bob2[1] + bob2[3], "bundle 3 VER, SIGPK")
    check(r.take(96) == rh["bob"] + kh + hc, "bundle 3 RH, KH, HC")
    check(r.take(1216) == cc.xwing_keygen(cc.shake_input("bob-2/kem-seed", 32)), "bundle 3 KEMPK")
    check(sign_det(bob2[0], bob2[2], "bundle", b[:-3383]) == b[-3383:-10], "bundle 3 signature")

    # ---- email (7.1, 7.2)
    em = V["email"]
    msg_all = bytes.fromhex(em["msg_all"])
    assembled = b""
    for fr in em["fragments"]:
        e = bytes.fromhex(fr["email_packet"])
        check(len(e) == EMAIL_SIZE, "Email packet length")
        r = Reader(e)
        check(r.take(2) == b"E\x01", "Email TYPE/VER")
        k, t, dv, rnd, epow, slen = r.take(32), r.u64(), r.take(32), r.take(8), r.take(10), r.u32()
        sealed = r.rest()
        check(t == 0 and slen == len(sealed) == EMAIL_SIZE - 96, "TIME = 0, SLEN")
        check(rnd.hex() == fr["rand"], "Email RAND")
        check(k == cc.h("tegami/email-key/v1", dv, rnd, sealed) and k.hex() == fr["key"], "Email KEY")
        check(epow.hex() == fr["pow"] and epow[0] == 1 and epow[1] == 12, "Email POW")
        zeros = lambda n: int.from_bytes(cc.h("tegami/email-pow/v1", k, epow[1:2], struct.pack(">Q", n)), "big") >> 244 == 0
        nonce = struct.unpack(">Q", epow[2:])[0]
        check(zeros(nonce) and not any(zeros(n) for n in range(nonce)), "Email POW is the first that works")
        aad = b"E\x01" + dv + rnd
        u = open_seal(bob_kem_seed, "tegami/mail/v1", aad, sealed)
        check(u.hex() == fr["fragment"] and len(u) == U_SIZE, "fragment plaintext")
        # the seal itself, recomputed with the given eseed
        ss, ct = cc.xwing_encaps(bob_kem_pk, bytes.fromhex(fr["eseed"]))
        key_ = cc.hkdf(ss, hashlib.sha256(ct).digest(), b"tegami/mail/v1")
        check(ct + ChaCha20Poly1305(key_).encrypt(b"\x00" * 12, u, aad) == sealed, "SEALED recomputed")

        r = Reader(u)
        check(r.take(2) == b"U\x02", "fragment TYPE/VER")
        msid, da, frid, nfr, hlen = r.take(32), r.take(32), r.u16(), r.u16(), r.u16()
        check(msid.hex() == em["msid"] and nfr == 2 and frid == fr["frid"], "MSID/FRID/NFR")
        check(da.hex() == fr["da"] and dv == cc.h("tegami/dv/v1", da) and dv.hex() == fr["dv"], "DA/DV")
        if frid == 0:
            hs = r.p
            flags, rcpt, msize, mhash = r.u8(), r.take(32), r.u32(), r.take(32)
            check(flags == 3 and rcpt == bob_ah and msize == len(msg_all), "HDR flags/RCPT/MSIZE")
            check(mhash == cc.h("tegami/msg/v1", b"\x00", msg_all) and mhash.hex() == em["mhash"], "MHASH")
            pairsec, pairfrom = r.take(32), r.u32()
            check(pairsec.hex() == em["pairsec"] and pairfrom == em["pairfrom"], "PAIR")
            ssig_ed, ssig_ml, srh, hsig = r.take(32), r.take(1952), r.take(32), r.take(3373)
            check(r.p - hs == hlen == 69 + 36 + 1984 + 32 + 3373, "HLEN")
            check(ssig_ed == alice[1] and ssig_ml == alice[3], "SSIGPK = alice")
            check(srh == rh["alice"], "SRH = alice")
            signed = msid + struct.pack(">H", nfr) + bytes([flags]) + rcpt + struct.pack(">I", msize) + mhash \
                + pairsec + struct.pack(">I", pairfrom) + srh
            check(verify_composite(ssig_ed, ssig_ml, "mail", signed, hsig), "mail signature verifies")
        else:
            check(hlen == 0, "HLEN = 0 outside fragment 0")
        calg, mlen = r.u8(), r.u32()
        part = r.take(mlen)
        check(calg == 0 and set(r.rest()) <= {0}, "CALG and zero PAD")
        assembled += part
    check(assembled == msg_all, "reassembled MSG_ALL")

    # ---- mailbox keys (9.1)
    mb = V["mailboxes"]
    check(mb["ah"] == bob_ah.hex(), "mailbox AH")
    p = bytes.fromhex(mb["p"])
    for kx in mb["keys"]:
        d = struct.pack(">I", kx["epoch"])
        check(cc.h("tegami/mbx/pub/v1", bob_ah, d).hex() == kx["mbx_pub"], "MBX_pub %d" % kx["epoch"])
        check(cc.h("tegami/mbx/pair/v1", p, d).hex() == kx["mbx_pair"], "MBX_pair %d" % kx["epoch"])

    # ---- proof of work (8.4), including minimality of the nonce
    pw = V["pow"]
    mbx, k = bytes.fromhex(pw["mbx"]), bytes.fromhex(pw["key"])
    for pr in pw["proofs"]:
        diff = pr["diff"]

        def ok(n):
            hh = cc.h("tegami/pow/v1", mbx, k, bytes([diff]), struct.pack(">Q", n))
            return int.from_bytes(hh, "big") >> (256 - diff) == 0, hh

        good, hh = ok(pr["nonce"])
        check(good and hh.hex() == pr["hash"], "POW DIFF %d valid" % diff)
        check(not any(ok(n)[0] for n in range(pr["nonce"])), "POW DIFF %d nonce minimal" % diff)
        check(pr["pow"] == "01" + "%02x" % diff + "%016x" % pr["nonce"], "POW encoding")

    # ---- return path (8.3)
    rp = V["return_path"]
    n1, n2, owner = key("node1"), key("node2"), key("owner")
    s1, s2 = cc.shake_input("node1/kem-seed", 32), cc.shake_input("node2/kem-seed", 32)
    check(rp["node1_dest"] == destination(n1[1]).hex() and rp["owner_dest"] == destination(owner[1]).hex(),
          "destinations")
    ret0, data0 = bytes.fromhex(rp["ret0"]), bytes.fromhex(rp["data0"])
    check(len(ret0) == MAX_RET_HOPS * 1584, "RET length")
    filler = cc.shake_input("ret/filler", MAX_RET_HOPS * 1584)
    check(ret0[2 * 1584:] == filler[2 * 1584:], "unused blocks are the filler")
    data, ret = data0, ret0
    for i, (seed, nxt, last, dly, kname, fresh) in enumerate([
            (s1, destination(n2[1]), 0, 5, "ret/k1", "ret/fresh1"),
            (s2, destination(owner[1]), 1, 7, "ret/k2", "ret/fresh2")]):
        hop = open_seal(seed, "tegami/ret/v1", b"K\x01", ret[:1584])
        check(len(hop) == 448 and hop.hex() == rp["hop%d" % (i + 1)], "HOP %d" % (i + 1))
        r = Reader(hop)
        fin, nlen = r.u8(), r.u16()
        dest, ki, d = r.take(nlen), r.take(32), r.u32()
        check(fin == last and dest == nxt and ki == cc.shake_input(kname, 32) and d == dly, "HOP %d fields" % (i + 1))
        k_layer = cc.hkdf(ki, b"", b"tegami/ret-layer/v1")
        data = ChaCha20Poly1305(k_layer).encrypt(b"\x00" * 12, data, b"")
        ret = ret[1584:] + cc.shake_input(fresh, 1584)
        check(ret.hex() == rp["ret%d" % (i + 1)] and data.hex() == rp["data%d" % (i + 1)], "after hop %d" % (i + 1))

    # ---- node record (6.2)
    nr = V["node_record"]
    z = bytes.fromhex(nr["record"])
    r = Reader(z)
    check(r.take(2) == b"Z\x01", "node record TYPE/VER")
    dlen = r.u16()
    dest = r.take(dlen)
    nkem, nsig, pver, frm, until, sig = r.take(1216), r.take(1952), r.u8(), r.u64(), r.u64(), r.take(3373)
    check(r.p == len(z), "node record fully parsed")
    check(dest == destination(n1[1]) and nkem == cc.xwing_keygen(s1) and nsig == n1[3] and pver == 1, "node record fields")
    check(cc.h("tegami/node/v1", dest).hex() == nr["node_id"], "node ID")
    check(verify_composite(dest[352:384], nsig, "node", z[:-3373], sig), "node record signature verifies")

    # ---- store request (8.2)
    sr = V["store_request"]
    s = bytes.fromhex(sr["packet"])
    r = Reader(s)
    check(r.take(4) == b"TGM1" and r.take(2) == b"S\x01" and r.take(32).hex() == sr["cid"], "S header")
    dlen = r.u32()
    idx = r.take(dlen)
    check(r.p == len(s) and dlen == 36 + 82, "S DLEN")
    r = Reader(idx)
    check(r.take(2) == b"I\x01" and r.take(32) == mbx and r.u16() == 1, "I header, NP = 1")
    ek, edv, et, ep = r.take(32), r.take(32), r.u64(), r.take(10)
    check(ek == k and et == 0 and ep.hex() == pw["proofs"][0]["pow"], "I entry")

    print(f"{checks - failures}/{checks} checks passed")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())

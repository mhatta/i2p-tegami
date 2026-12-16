/*
 * Copyright (C) 2026  Masayuki Hatta <mhatta@mhatta.org>
 *
 * This file is part of I2P-Tegami.
 *
 * I2P-Tegami is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * I2P-Tegami is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with I2P-Tegami.  If not, see <https://www.gnu.org/licenses/>.
 */

package i2p.tegami.crypto;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.security.SecureRandom;

import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;
import org.junit.jupiter.api.Test;

class CompositeSignatureTest {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final byte[] MSG = Bytes.utf8("Tegami: 手紙");

    @Test
    void sizes() {
        CompositeSignature.PrivateKey sk = CompositeSignature.generate(RANDOM);
        assertEquals(1984, sk.publicKey().encoded().length);
        assertEquals(64, sk.encoded().length);
        assertEquals(3373, CompositeSignature.sign(sk, Labels.CTX_MAIL, MSG, RANDOM).length);
    }

    @Test
    void messagePrimeLayout() {
        byte[] mp = CompositeSignature.messagePrime("mail", new byte[] {1, 2});
        assertArrayEquals(Bytes.concat(Bytes.ascii("tegami/sig/v1"), new byte[] {4}, Bytes.ascii("mail"),
                new byte[] {1, 2}), mp);
    }

    @Test
    void signAndVerify() {
        CompositeSignature.PrivateKey sk = CompositeSignature.generate(RANDOM);
        for (String ctx : new String[] {Labels.CTX_BUNDLE, Labels.CTX_MAIL, Labels.CTX_NODE}) {
            byte[] sig = CompositeSignature.sign(sk, ctx, MSG, RANDOM);
            assertTrue(CompositeSignature.verify(sk.publicKey(), ctx, MSG, sig), ctx);
        }
    }

    @Test
    void deterministicVariantIsDeterministicAndVerifies() {
        CompositeSignature.PrivateKey sk = CompositeSignature.generate(RANDOM);
        byte[] a = CompositeSignature.signDeterministic(sk, Labels.CTX_MAIL, MSG);
        byte[] b = CompositeSignature.signDeterministic(sk, Labels.CTX_MAIL, MSG);
        assertArrayEquals(a, b);
        assertTrue(CompositeSignature.verify(sk.publicKey(), Labels.CTX_MAIL, MSG, a));
    }

    @Test
    void hedgedSignaturesDiffer() {
        CompositeSignature.PrivateKey sk = CompositeSignature.generate(RANDOM);
        byte[] a = CompositeSignature.sign(sk, Labels.CTX_MAIL, MSG, RANDOM);
        byte[] b = CompositeSignature.sign(sk, Labels.CTX_MAIL, MSG, RANDOM);
        // Ed25519 halves are equal (deterministic), ML-DSA halves differ.
        assertArrayEquals(Bytes.slice(a, 0, 64), Bytes.slice(b, 0, 64));
        assertNotEquals(Bytes.toHex(Bytes.slice(a, 64, 3309)), Bytes.toHex(Bytes.slice(b, 64, 3309)));
    }

    @Test
    void contextLabelsSeparateDomains() {
        CompositeSignature.PrivateKey sk = CompositeSignature.generate(RANDOM);
        byte[] sig = CompositeSignature.sign(sk, Labels.CTX_MAIL, MSG, RANDOM);
        assertFalse(CompositeSignature.verify(sk.publicKey(), Labels.CTX_BUNDLE, MSG, sig));
        assertFalse(CompositeSignature.verify(sk.publicKey(), Labels.CTX_NODE, MSG, sig));
    }

    @Test
    void rejectsModifiedMessageWrongKeyAndWrongLength() {
        CompositeSignature.PrivateKey sk = CompositeSignature.generate(RANDOM);
        CompositeSignature.PrivateKey other = CompositeSignature.generate(RANDOM);
        byte[] sig = CompositeSignature.sign(sk, Labels.CTX_MAIL, MSG, RANDOM);
        byte[] msg2 = MSG.clone();
        msg2[0] ^= 1;
        assertFalse(CompositeSignature.verify(sk.publicKey(), Labels.CTX_MAIL, msg2, sig));
        assertFalse(CompositeSignature.verify(other.publicKey(), Labels.CTX_MAIL, MSG, sig));
        assertFalse(CompositeSignature.verify(sk.publicKey(), Labels.CTX_MAIL, MSG, Bytes.slice(sig, 0, 3372)));
    }

    /** Both halves are required (MUST in spec 5.3): breaking either one fails verification. */
    @Test
    void bothHalvesRequired() {
        CompositeSignature.PrivateKey sk = CompositeSignature.generate(RANDOM);
        byte[] sig = CompositeSignature.sign(sk, Labels.CTX_MAIL, MSG, RANDOM);

        byte[] badEd = sig.clone();
        badEd[10] ^= 1;
        assertFalse(CompositeSignature.verify(sk.publicKey(), Labels.CTX_MAIL, MSG, badEd));

        byte[] badMl = sig.clone();
        badMl[64 + 100] ^= 1;
        assertFalse(CompositeSignature.verify(sk.publicKey(), Labels.CTX_MAIL, MSG, badMl));

        // A signature whose ML-DSA half comes from a different key fails, even though the Ed25519 half is valid.
        CompositeSignature.PrivateKey other = CompositeSignature.generate(RANDOM);
        byte[] otherSig = CompositeSignature.sign(other, Labels.CTX_MAIL, MSG, RANDOM);
        byte[] mixed = Bytes.concat(Bytes.slice(sig, 0, 64), Bytes.slice(otherSig, 64, 3309));
        assertFalse(CompositeSignature.verify(sk.publicKey(), Labels.CTX_MAIL, MSG, mixed));
    }

    @Test
    void ed25519HalfIsPlainEd25519OverMessagePrime() {
        CompositeSignature.PrivateKey sk = CompositeSignature.generate(RANDOM);
        byte[] sig = CompositeSignature.sign(sk, Labels.CTX_NODE, MSG, RANDOM);
        Ed25519Signer v = new Ed25519Signer();
        v.init(false, new Ed25519PublicKeyParameters(sk.publicKey().ed25519()));
        byte[] mp = CompositeSignature.messagePrime(Labels.CTX_NODE, MSG);
        v.update(mp, 0, mp.length);
        assertTrue(v.verifySignature(Bytes.slice(sig, 0, 64)));
    }

    @Test
    void keyEncodingRoundTrip() {
        CompositeSignature.PrivateKey sk = CompositeSignature.generate(RANDOM);
        CompositeSignature.PrivateKey sk2 = CompositeSignature.PrivateKey.decode(sk.encoded());
        assertArrayEquals(sk.publicKey().encoded(), sk2.publicKey().encoded());
        CompositeSignature.PublicKey pk2 = CompositeSignature.PublicKey.decode(sk.publicKey().encoded());
        byte[] sig = CompositeSignature.sign(sk2, Labels.CTX_MAIL, MSG, RANDOM);
        assertTrue(CompositeSignature.verify(pk2, Labels.CTX_MAIL, MSG, sig));
    }

    @Test
    void rejectsBadContextLabelsAndRandomness() {
        CompositeSignature.PrivateKey sk = CompositeSignature.generate(RANDOM);
        assertThrows(IllegalArgumentException.class, () -> CompositeSignature.messagePrime("", MSG));
        assertThrows(IllegalArgumentException.class, () -> CompositeSignature.messagePrime("x".repeat(256), MSG));
        assertThrows(IllegalArgumentException.class, () -> CompositeSignature.messagePrime("メール", MSG));
        assertThrows(IllegalArgumentException.class, () -> CompositeSignature.sign(sk, "mail", MSG, null));
    }

    @Test
    void destroyedKeyCannotSign() {
        CompositeSignature.PrivateKey sk = CompositeSignature.generate(RANDOM);
        sk.destroy();
        assertTrue(sk.isDestroyed());
        assertThrows(IllegalStateException.class, () -> CompositeSignature.sign(sk, "mail", MSG, RANDOM));
    }
}

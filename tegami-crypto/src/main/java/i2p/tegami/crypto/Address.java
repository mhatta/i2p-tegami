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

import java.util.Locale;

/**
 * A Tegami address (spec section 4.2).
 *
 * <pre>
 * KH   = H("tegami/skey/v2", SUITE ‖ SIGPK_ED ‖ SIGPK_MLDSA)
 * AH   = H("tegami/addr/v2", KH ‖ RH)                        // 32 bytes; RH: see ReserveKey
 * CHK  = H("tegami/chk/v1", 0x02 ‖ AH), first 4 bytes
 * ADDR = "tg1" ‖ Base32(0x02 ‖ AH ‖ CHK)                     // 3 + 60 = 63 characters
 * </pre>
 *
 * The address depends only on the long-term signing key and the reserve key;
 * encryption keys are distributed separately in the signed key bundle. Mail
 * clients see it as {@code ADDR@tegami}.
 *
 * <p>Until 0.3.0 addresses had version 1: a hash of the signing key alone.
 * They are still read where old mail and contacts name them ({@link #parseAny},
 * {@link #isOld}), but nothing can be sent to them.
 */
public final class Address {
    public static final String PREFIX = "tg1";
    public static final int VERSION = 0x02;
    public static final int OLD_VERSION = 0x01;
    public static final int LENGTH = 63;
    public static final int HASH_SIZE = 32;
    public static final int CHECKSUM_SIZE = 4;
    public static final String MAIL_DOMAIN = "tegami";

    /** {@code SUITE} of the signing key: Ed25519 with ML-DSA-65. */
    private static final int SUITE = 0x01;

    private final int version;
    private final byte[] hash;
    private final String text;

    private Address(int version, byte[] hash) {
        this.version = version;
        this.hash = hash;
        this.text = PREFIX + Base32.encode(Bytes.concat(Bytes.u8(version), hash, checksum(version, hash)));
    }

    /**
     * The address of a composite signing key and a reserve key.
     *
     * @param reserveHash {@code RH}, see {@link ReserveKey#hash()}
     */
    public static Address of(CompositeSignature.PublicKey key, byte[] reserveHash) {
        return new Address(VERSION, addressHash(key, reserveHash));
    }

    /** The address of an identity by the hash of the signing key it began with, which it keeps when that is replaced. */
    public static Address of(byte[] keyHash, byte[] reserveHash) {
        return new Address(VERSION, addressHash(keyHash, reserveHash));
    }

    /** {@code AH} of a composite signing key and a reserve key. */
    public static byte[] addressHash(CompositeSignature.PublicKey key, byte[] reserveHash) {
        return addressHash(keyHash(key), reserveHash);
    }

    /** {@code AH} of {@code KH} and {@code RH}. */
    public static byte[] addressHash(byte[] keyHash, byte[] reserveHash) {
        if (keyHash.length != HASH_SIZE || reserveHash.length != ReserveKey.HASH_SIZE) {
            throw new IllegalArgumentException("KH and RH must be 32 bytes");
        }
        return Hashes.h(Labels.ADDR, keyHash, reserveHash);
    }

    /** {@code KH} of a composite signing key. */
    public static byte[] keyHash(CompositeSignature.PublicKey key) {
        return Hashes.h(Labels.SKEY, Bytes.u8(SUITE), key.encoded());
    }

    /** The version 1 address that a signing key had until 0.3.0. */
    public static Address oldOf(CompositeSignature.PublicKey key) {
        return new Address(OLD_VERSION, Hashes.h(Labels.ADDR_V1, key.encoded()));
    }

    /** The address with the given {@code AH}. */
    public static Address fromHash(byte[] ah) {
        if (ah.length != HASH_SIZE) {
            throw new IllegalArgumentException("AH must be 32 bytes");
        }
        return new Address(VERSION, ah.clone());
    }

    /**
     * Parses an address as typed or pasted by a user: surrounding white space is
     * removed and upper case is folded to lower case, then the prefix, length,
     * Base32 encoding, version and checksum are checked (MUST).
     *
     * @throws OldAddressException if it is a right address of version 1
     * @throws InvalidAddressException if any check fails
     */
    public static Address parse(String input) throws InvalidAddressException {
        Address a = parseAny(input);
        if (a.isOld()) {
            throw new OldAddressException();
        }
        return a;
    }

    /** {@link #parse} for what was written before: takes addresses of version 1 as well. */
    public static Address parseAny(String input) throws InvalidAddressException {
        String s = input.strip().toLowerCase(Locale.ROOT);
        if (s.startsWith(ReserveCopy.PREFIX)) {
            throw new ReserveCopyException();
        }
        if (!s.startsWith(PREFIX)) {
            throw new InvalidAddressException("address must start with " + PREFIX);
        }
        if (s.length() != LENGTH) {
            throw new InvalidAddressException("address must be " + LENGTH + " characters, got " + s.length());
        }
        byte[] raw;
        try {
            raw = Base32.decode(s.substring(PREFIX.length()));
        } catch (IllegalArgumentException e) {
            throw new InvalidAddressException("invalid Base32 in address", e);
        }
        int version = raw[0] & 0xFF;
        if (version != VERSION && version != OLD_VERSION) {
            throw new InvalidAddressException("unsupported address version " + version);
        }
        byte[] ah = Bytes.slice(raw, 1, HASH_SIZE);
        byte[] chk = Bytes.slice(raw, 1 + HASH_SIZE, CHECKSUM_SIZE);
        if (!Bytes.constantTimeEquals(chk, checksum(version, ah))) {
            throw new InvalidAddressException("address checksum mismatch");
        }
        return new Address(version, ah);
    }

    /** Parses {@code ADDR} or {@code ADDR@tegami}. */
    public static Address parseMailAddress(String input) throws InvalidAddressException {
        String s = input.strip();
        int at = s.lastIndexOf('@');
        if (at >= 0) {
            if (!s.substring(at + 1).equalsIgnoreCase(MAIL_DOMAIN)) {
                throw new InvalidAddressException("domain must be @" + MAIL_DOMAIN);
            }
            s = s.substring(0, at);
        }
        return parse(s);
    }

    /** {@code CHK}: the first four bytes of {@code H("tegami/chk/v1", version ‖ AH)}. */
    public static byte[] checksum(int version, byte[] ah) {
        return Bytes.slice(Hashes.h(Labels.CHK, Bytes.u8(version), ah), 0, CHECKSUM_SIZE);
    }

    /** Whether this address belongs to the given signing key and reserve key. */
    public boolean matches(CompositeSignature.PublicKey key, byte[] reserveHash) {
        return !isOld() && Bytes.constantTimeEquals(hash, addressHash(key, reserveHash));
    }

    /** Whether it is of version 1, to which nothing can be sent any more. */
    public boolean isOld() {
        return version == OLD_VERSION;
    }

    /** {@code AH}. */
    public byte[] hash() {
        return hash.clone();
    }

    /** {@code ADDR@tegami}. */
    public String toMailAddress() {
        return text + "@" + MAIL_DOMAIN;
    }

    /** The 63-character address. */
    @Override
    public String toString() {
        return text;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Address a && version == a.version && java.util.Arrays.equals(hash, a.hash);
    }

    @Override
    public int hashCode() {
        return java.util.Arrays.hashCode(hash);
    }
}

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
 * AH   = H("tegami/addr/v1", SIGPK_ED ‖ SIGPK_MLDSA)        // 32 bytes
 * CHK  = H("tegami/chk/v1", 0x01 ‖ AH), first 4 bytes
 * ADDR = "tg1" ‖ Base32(0x01 ‖ AH ‖ CHK)                     // 3 + 60 = 63 characters
 * </pre>
 *
 * The address depends only on the long-term signing key; encryption keys are
 * distributed separately in the signed key bundle. Mail clients see it as
 * {@code ADDR@tegami}.
 */
public final class Address {
    public static final String PREFIX = "tg1";
    public static final int VERSION = 0x01;
    public static final int LENGTH = 63;
    public static final int HASH_SIZE = 32;
    public static final int CHECKSUM_SIZE = 4;
    public static final String MAIL_DOMAIN = "tegami";

    private final byte[] hash;
    private final String text;

    private Address(byte[] hash) {
        this.hash = hash;
        this.text = PREFIX + Base32.encode(Bytes.concat(Bytes.u8(VERSION), hash, checksum(hash)));
    }

    /** The address of a composite signing key. */
    public static Address of(CompositeSignature.PublicKey key) {
        return new Address(addressHash(key));
    }

    /** {@code AH} of a composite signing key. */
    public static byte[] addressHash(CompositeSignature.PublicKey key) {
        return Hashes.h(Labels.ADDR, key.encoded());
    }

    /** The address with the given {@code AH}. */
    public static Address fromHash(byte[] ah) {
        if (ah.length != HASH_SIZE) {
            throw new IllegalArgumentException("AH must be 32 bytes");
        }
        return new Address(ah.clone());
    }

    /**
     * Parses an address as typed or pasted by a user: surrounding white space is
     * removed and upper case is folded to lower case, then the prefix, length,
     * Base32 encoding, version and checksum are checked (MUST).
     *
     * @throws InvalidAddressException if any check fails
     */
    public static Address parse(String input) throws InvalidAddressException {
        String s = input.strip().toLowerCase(Locale.ROOT);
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
        if ((raw[0] & 0xFF) != VERSION) {
            throw new InvalidAddressException("unsupported address version " + (raw[0] & 0xFF));
        }
        byte[] ah = Bytes.slice(raw, 1, HASH_SIZE);
        byte[] chk = Bytes.slice(raw, 1 + HASH_SIZE, CHECKSUM_SIZE);
        if (!Bytes.constantTimeEquals(chk, checksum(ah))) {
            throw new InvalidAddressException("address checksum mismatch");
        }
        return new Address(ah);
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

    /** {@code CHK}: the first four bytes of {@code H("tegami/chk/v1", 0x01 ‖ AH)}. */
    public static byte[] checksum(byte[] ah) {
        return Bytes.slice(Hashes.h(Labels.CHK, Bytes.u8(VERSION), ah), 0, CHECKSUM_SIZE);
    }

    /** Whether this address belongs to the given signing key. */
    public boolean matches(CompositeSignature.PublicKey key) {
        return Bytes.constantTimeEquals(hash, addressHash(key));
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
        return o instanceof Address a && java.util.Arrays.equals(hash, a.hash);
    }

    @Override
    public int hashCode() {
        return java.util.Arrays.hashCode(hash);
    }
}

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

import javax.security.auth.Destroyable;

/**
 * What a user writes down of a reserve key (spec 3.5): its seed, and the hash
 * of the signing key that the address began with, so that the copy alone gives
 * the address.
 *
 * <pre>"tgk1" | Base32(0x01 | RALG | SEED[32] | KH[32] | CHK[4])</pre>
 *
 * Whoever has it can take the address over.
 */
public final class ReserveCopy implements Destroyable {
    public static final String PREFIX = "tgk1";
    public static final int LENGTH = 116;
    private static final int VERSION = 0x01;
    private static final int CHECKED = 2 + ReserveKey.SEED_SIZE + Address.HASH_SIZE;
    private static final int GROUP = 4;

    private final byte[] seed;
    private final byte[] keyHash;

    /** @param keyHash {@code KH}, see {@link Address#keyHash} */
    public ReserveCopy(byte[] seed, byte[] keyHash) {
        if (seed.length != ReserveKey.SEED_SIZE || keyHash.length != Address.HASH_SIZE) {
            throw new IllegalArgumentException("the seed and KH must be 32 bytes");
        }
        this.seed = seed.clone();
        this.keyHash = keyHash.clone();
    }

    private static byte[] checksum(byte[] checked) {
        return Bytes.slice(Hashes.h(Labels.COPY, checked), 0, Address.CHECKSUM_SIZE);
    }

    /** In one piece, as in a QR code. */
    @Override
    public String toString() {
        byte[] b = Bytes.concat(Bytes.u8(VERSION), Bytes.u8(ReserveKey.ALGORITHM), seed, keyHash);
        return PREFIX + Base32.encode(Bytes.concat(b, checksum(b)));
    }

    /** In groups of four, to read and to type. */
    public String grouped() {
        String s = toString();
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i += GROUP) {
            b.append(i == 0 ? "" : " ").append(s, i, i + GROUP);
        }
        return b.toString();
    }

    /**
     * Reads a copy as it was typed or scanned: white space and hyphens do not
     * count, nor does upper case.
     *
     * @throws InvalidAddressException if it is not one, or mistyped
     */
    public static ReserveCopy parse(String input) throws InvalidAddressException {
        String s = input.replaceAll("[\\s\\-]", "").toLowerCase(Locale.ROOT);
        if (!s.startsWith(PREFIX)) {
            throw new InvalidAddressException("the copy of a reserve key starts with " + PREFIX);
        }
        if (s.length() != LENGTH) {
            throw new InvalidAddressException("the copy of a reserve key has " + LENGTH + " characters, not " + s.length());
        }
        byte[] raw;
        try {
            raw = Base32.decode(s.substring(PREFIX.length()));
        } catch (IllegalArgumentException e) {
            throw new InvalidAddressException("invalid character in the copy of a reserve key", e);
        }
        byte[] checked = Bytes.slice(raw, 0, CHECKED);
        if (!Bytes.constantTimeEquals(checksum(checked), Bytes.slice(raw, CHECKED, Address.CHECKSUM_SIZE))) {
            throw new InvalidAddressException("the copy of the reserve key is mistyped");
        }
        if (raw[0] != VERSION || raw[1] != ReserveKey.ALGORITHM) {
            throw new InvalidAddressException("the copy of a reserve key of an unknown kind");
        }
        return new ReserveCopy(Bytes.slice(raw, 2, ReserveKey.SEED_SIZE),
                Bytes.slice(raw, 2 + ReserveKey.SEED_SIZE, Address.HASH_SIZE));
    }

    /** The reserve key; computing its public half takes about 0.2 s on a PC. */
    public ReserveKey key() {
        return ReserveKey.fromSeed(seed);
    }

    /** {@code KH}. */
    public byte[] keyHash() {
        return keyHash.clone();
    }

    /** Whose copy it is. */
    public Address address() {
        ReserveKey k = key();
        try {
            return Address.of(keyHash, k.hash());
        } finally {
            k.destroy();
        }
    }

    @Override
    public void destroy() {
        Bytes.zeroize(seed);
    }
}

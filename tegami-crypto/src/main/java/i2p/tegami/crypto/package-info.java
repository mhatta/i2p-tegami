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

/**
 * Cipher suite PQ1 of the I2P-Tegami protocol (spec section 5): X-Wing,
 * the composite Ed25519 + ML-DSA-65 signature, Seal/Open, SymSeal/SymOpen,
 * labelled hashes and addresses.
 * <p>
 * Every method that takes randomness has a derandomised twin whose name ends
 * in {@code Derand} or {@code Deterministic}; those exist only to produce the
 * published test vectors and must not be used for real traffic.
 */
package i2p.tegami.crypto;

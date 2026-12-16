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

package i2p.tegami.protocol.comm;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.MalformedPacketException;

/**
 * A communication packet with a known {@code TYPE} but an unknown {@code VER}.
 * Requests of this kind SHOULD be answered with status 8 (spec 8.1); the
 * correlation ID needed for that answer is kept here.
 */
public class UnsupportedVersionException extends MalformedPacketException {
    private static final long serialVersionUID = 1L;

    private final byte type;
    private final int version;
    private final transient Bytes32 cid;

    public UnsupportedVersionException(byte type, int version, Bytes32 cid) {
        super("unsupported version " + version + " of packet type " + (char) type);
        this.type = type;
        this.version = version;
        this.cid = cid;
    }

    public byte type() {
        return type;
    }

    public int version() {
        return version;
    }

    public Bytes32 cid() {
        return cid;
    }
}

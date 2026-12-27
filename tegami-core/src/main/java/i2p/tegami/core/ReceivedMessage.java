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

package i2p.tegami.core;

import java.nio.charset.StandardCharsets;

import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.InvalidAddressException;
import i2p.tegami.protocol.ByteReader;
import i2p.tegami.protocol.ByteWriter;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.MalformedPacketException;

/**
 * A received mail as kept on the device: the RFC 5322 bytes after
 * {@link HeaderFilter#incoming}, so that IMAP can show it as is (spec 10.3).
 *
 * @param signer the address proved by the signature, or {@code null} for anonymous mail;
 *               of version 1 ({@link Address#isOld}) in mail received until 0.3.0
 */
public record ReceivedMessage(Bytes32 msid, long received, Address signer, byte[] message) {
    private static final byte[] MAGIC = {'T', 'G', 'm', 'l'};

    public ReceivedMessage {
        message = message.clone();
    }

    @Override
    public byte[] message() {
        return message.clone();
    }

    public String text() {
        return new String(message, StandardCharsets.UTF_8);
    }

    byte[] encode() {
        ByteWriter w = new ByteWriter().bytes(MAGIC).u8(1).bytes32(msid).u64(received);
        w.var16(signer == null ? new byte[0] : signer.toString().getBytes(StandardCharsets.US_ASCII));
        return w.var32(message).toByteArray();
    }

    static ReceivedMessage decode(byte[] data) throws MalformedPacketException {
        ByteReader r = new ByteReader(data);
        for (byte b : MAGIC) {
            r.expect(b & 0xFF, "magic");
        }
        r.expect(1, "version");
        Bytes32 msid = r.bytes32("MSID");
        long received = r.u64("received");
        byte[] s = r.bytes(r.length16("signer", 0xFF), "signer");
        Address signer;
        try {
            signer = s.length == 0 ? null : Address.parseAny(new String(s, StandardCharsets.US_ASCII));
        } catch (InvalidAddressException e) {
            throw new MalformedPacketException("bad signer address");
        }
        byte[] m = r.bytes(r.length32("message", MessageCodec.MAX_MESSAGE), "message");
        r.expectEnd("message");
        return new ReceivedMessage(msid, received, signer, m);
    }
}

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

package i2p.tegami.transport;

import i2p.tegami.protocol.comm.Status;
import i2p.tegami.protocol.data.DataPacket;

/**
 * What a {@link RequestHandler} answers: a status and the response's DATA.
 * The {@link Messenger} adds the request's correlation ID.
 */
public record Reply(Status status, byte[] data) {
    public Reply {
        data = data.clone();
    }

    @Override
    public byte[] data() {
        return data.clone();
    }

    public static Reply of(Status status) {
        return new Reply(status, new byte[0]);
    }

    public static Reply of(DataPacket packet) {
        return new Reply(Status.SUCCESS, packet.encode());
    }
}

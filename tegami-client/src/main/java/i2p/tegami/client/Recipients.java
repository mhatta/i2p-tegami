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

package i2p.tegami.client;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import i2p.tegami.client.ClientException.Reason;
import i2p.tegami.core.HeaderFilter;
import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.InvalidAddressException;
import i2p.tegami.crypto.OldAddressException;
import i2p.tegami.crypto.ReserveCopyException;

/**
 * To whom a mail goes: addresses {@code tg1...}, with or without the domain.
 *
 * @param bcc those the others are not told of
 */
public record Recipients(List<String> to, List<String> cc, List<String> bcc) {
    /** The most of them one mail can have. */
    public static final int MAX = 50;

    public Recipients {
        to = List.copyOf(to);
        cc = List.copyOf(cc);
        bcc = List.copyOf(bcc);
    }

    public static Recipients to(String address) {
        return new Recipients(List.of(address), List.of(), List.of());
    }

    /**
     * What a mail program means that names {@code recipients} besides the
     * message, as with SMTP: those that its headers do not name are blind
     * copies.
     */
    public static Recipients of(List<String> recipients, byte[] message) {
        List<String> inTo = Mime.addresses(HeaderFilter.header(message, "to"));
        List<String> inCc = Mime.addresses(HeaderFilter.header(message, "cc"));
        List<String> to = new ArrayList<>();
        List<String> cc = new ArrayList<>();
        List<String> bcc = new ArrayList<>();
        for (String r : recipients) {
            String a = parse(r).toString();
            (inTo.contains(a) ? to : inCc.contains(a) ? cc : bcc).add(r);
        }
        return new Recipients(to, cc, bcc);
    }

    /**
     * Each address once, where it is named first, those under To first.
     *
     * @throws ClientException if one is no address, or there are none or too many
     */
    Map<Address, SentMail.Kind> checked() {
        Map<Address, SentMail.Kind> out = new LinkedHashMap<>();
        to.forEach(a -> out.putIfAbsent(parse(a), SentMail.Kind.TO));
        cc.forEach(a -> out.putIfAbsent(parse(a), SentMail.Kind.CC));
        bcc.forEach(a -> out.putIfAbsent(parse(a), SentMail.Kind.BCC));
        if (out.isEmpty()) {
            throw new ClientException(Reason.BAD_ADDRESS, "a recipient is needed");
        }
        if (out.size() > MAX) {
            throw new ClientException(Reason.TOO_MANY_RECIPIENTS, MAX, "at most " + MAX + " recipients");
        }
        return out;
    }

    static Address parse(String a) {
        try {
            return Address.parseMailAddress(a);
        } catch (OldAddressException e) {
            throw new ClientException(Reason.OLD_ADDRESS, e.getMessage());
        } catch (ReserveCopyException e) {
            throw new ClientException(Reason.COPY_IS_SECRET, e.getMessage());
        } catch (InvalidAddressException e) {
            throw new ClientException(Reason.BAD_ADDRESS, "bad address: " + e.getMessage());
        }
    }
}

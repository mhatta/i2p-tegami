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

package i2p.tegami.mail;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.function.LongSupplier;

/**
 * Who may use the web interface. Others who use the same computer can reach
 * 127.0.0.1 too, so the page has to show that this user opened it.
 *
 * <p>A page is opened with a code in its address, after the {@code #}, which
 * browsers do not send. The page changes the code for a token, and from then
 * on only that token works. The code has to be good for one time only: the
 * address is on the browser's command line, which every user can read. If a
 * code comes a second time, somebody else has used it, before or after, and
 * nobody gets in until the user opens a new page.
 */
final class Door {
    /** Long enough for a browser that starts slowly. */
    static final long CODE_MILLIS = 10 * 60_000;

    private final SecureRandom random = new SecureRandom();
    private final LongSupplier clock;
    private String code;
    private long codeMade;
    private boolean used;
    private String token;

    Door(LongSupplier clock) {
        this.clock = clock;
    }

    /** A new code; the last one no longer works, a page that is open still does. */
    synchronized String code() {
        code = secret();
        codeMade = clock.getAsLong();
        used = false;
        return code;
    }

    /** The token for {@code given}, or {@code null}. Pages opened before no longer work. */
    synchronized String enter(String given) {
        if (!same(code, given)) {
            return null;
        }
        if (used) {
            token = null;
            return null;
        }
        used = true;
        if (clock.getAsLong() - codeMade > CODE_MILLIS) {
            return null;
        }
        token = secret();
        return token;
    }

    synchronized boolean admits(String given) {
        return same(token, given);
    }

    String secret() {
        byte[] b = new byte[16];
        random.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    static boolean same(String want, String given) {
        return want != null && given != null && MessageDigest.isEqual(
                want.getBytes(StandardCharsets.UTF_8), given.getBytes(StandardCharsets.UTF_8));
    }
}

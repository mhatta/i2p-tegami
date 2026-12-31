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

/**
 * Domain-separation labels (spec section 5.6).
 * <p>
 * Every hash, key derivation and seal in the protocol is bound to one of these
 * labels, so that a value computed for one purpose can never be accepted for
 * another. Labels are ASCII strings without a terminator.
 */
public final class Labels {
    private Labels() {
    }

    // 4.2 Address
    public static final String SKEY = "tegami/skey/v2";
    public static final String RKEY = "tegami/rkey/v2";
    public static final String ADDR = "tegami/addr/v2";
    public static final String RESERVE = "tegami/reserve/v2";
    /** Address version 1, read only in old mail and to convert old identities. */
    public static final String ADDR_V1 = "tegami/addr/v1";
    public static final String CHK = "tegami/chk/v1";
    /** Checksum of the written copy of a reserve key. */
    public static final String COPY = "tegami/copy/v1";

    // 3.4 Replaced signing keys
    /** Prefix of what a reserve key signs. */
    public static final String SUCCESSION = "tegami/succession/v1";
    public static final String CERT = "tegami/cert/v1";
    public static final String CERT_PART = "tegami/cert-part/v1";

    // 4.3 Key bundle
    public static final String BUNDLE = "tegami/bundle/v1";
    public static final String KEMID = "tegami/kemid/v1";

    // 3.3 When the next encryption key is due; never leaves the program
    public static final String ROTATE = "tegami/rotate/v1";

    // 5.3 Composite signature prefix
    public static final String SIG = "tegami/sig/v1";

    // 7.1, 7.2 Email packet
    public static final String MAIL = "tegami/mail/v1";
    public static final String EMAIL_KEY = "tegami/email-key/v1";
    public static final String DV = "tegami/dv/v1";
    public static final String MSG = "tegami/msg/v1";

    // 9.1 Mailboxes
    public static final String MBX_PUB = "tegami/mbx/pub/v1";
    public static final String MBX_PAIR = "tegami/mbx/pair/v1";

    // 6, 8.3, 9.3 Nodes and relays
    public static final String NODE = "tegami/node/v1";
    public static final String NODE_KEY = "tegami/node-key/v1";
    public static final String RELAY = "tegami/relay/v1";
    public static final String RET = "tegami/ret/v1";
    public static final String RET_LAYER = "tegami/ret-layer/v1";

    // 8.4 Proof of work
    public static final String POW = "tegami/pow/v1";
    public static final String EMAIL_POW = "tegami/email-pow/v1";
    public static final String BUNDLE_POW = "tegami/bundle-pow/v1";

    // 10 Local storage
    public static final String STORE = "tegami/store/v2";
    public static final String STORE_NAME = "tegami/store-name/v1";
    public static final String STORE_INDEX = "tegami/store-index/v1";
    /** File version 1, read only to convert it. */
    public static final String STORE_V1 = "tegami/store/v1";
    public static final String BACKUP = "tegami/backup/v1";

    /** Context labels of the composite signature (spec 5.3, appendix B). */
    public static final String CTX_BUNDLE = "bundle";
    public static final String CTX_MAIL = "mail";
    public static final String CTX_NODE = "node";
}

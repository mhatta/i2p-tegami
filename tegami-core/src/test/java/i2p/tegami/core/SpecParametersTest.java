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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import i2p.tegami.dht.DhtConfig;
import i2p.tegami.dht.RelayKeys;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.protocol.data.Succession;
import i2p.tegami.transport.Messenger;

/** The tables of docs/spec/09-parameters.md say what the code does. */
class SpecParametersTest {
    private static final long DAY = 86_400_000L;

    /** A constant that its package keeps to itself. */
    private static long hidden(String cls, String field) throws Exception {
        Field f = Class.forName(cls).getDeclaredField(field);
        f.setAccessible(true);
        return ((Number) f.get(null)).longValue();
    }

    @Test
    void theTablesMatchTheCode() throws Exception {
        Map<String, Long> spec = new TreeMap<>();
        Matcher m = Pattern.compile("(?m)^\\| `(\\w+)` \\| (\\d+) \\|").matcher(
                Files.readString(Path.of("..", "docs", "spec", "09-parameters.md")));
        while (m.find()) {
            spec.put(m.group(1), Long.parseLong(m.group(2)));
        }
        ProtocolParams p = ProtocolParams.DEFAULT;
        DhtConfig d = DhtConfig.DEFAULT;
        MailConfig c = MailConfig.DEFAULT;
        Map<String, Long> code = new TreeMap<>();
        code.put("VERSION", (long) Protocol.VERSION);
        code.put("MAX_DGRAM", (long) Protocol.MAX_DGRAM);
        code.put("EMAIL_SIZE", (long) p.emailSize());
        code.put("FRAGMENT_SIZE", (long) p.fragmentSize());
        code.put("BUNDLE_SIZE", (long) KeyBundle.SIZE);
        code.put("BUNDLE_SIZE_REPLACED", (long) KeyBundle.SIZE_REPLACED);
        code.put("CERT_SIZE", (long) Succession.SIZE);
        code.put("CERT_PARTS", (long) Succession.PARTS);
        code.put("CERT_RETENTION", Protocol.CERT_RETENTION.toDays());
        code.put("RELAY_SIZE", (long) p.relaySize());
        code.put("RETURN_DATA_SIZE", hidden("i2p.tegami.protocol.relay.ReturnData", "SIZE"));
        code.put("RET_BLOCK_SIZE", hidden("i2p.tegami.protocol.relay.ReturnPath", "BLOCK_SIZE"));
        code.put("MAX_RET_HOPS", (long) p.maxRetHops());
        code.put("MAX_FRAGMENTS", (long) p.maxFragments());
        code.put("PUB_MAX_FRAGMENTS", (long) p.pubMaxFragments());
        code.put("K", (long) Protocol.K);
        code.put("INDEX_RESPONSE_MAX", (long) Protocol.INDEX_RESPONSE_MAX);
        code.put("RETENTION", Protocol.RETENTION.toDays());
        code.put("BUNDLE_MAX_VALIDITY", Protocol.BUNDLE_MAX_VALIDITY.toDays());
        code.put("BUNDLE_MAX_FUTURE", Protocol.BUNDLE_MAX_FUTURE.toDays());
        code.put("ALPHA", (long) d.alpha());
        code.put("SIBLINGS", (long) d.siblings());
        code.put("LOOKUP_PATHS", hidden("i2p.tegami.dht.NodeLookup", "PATHS"));
        code.put("REGION_SAMPLES", hidden("i2p.tegami.dht.Region", "SAMPLES"));
        code.put("REGION_NODES", hidden("i2p.tegami.dht.Region", "MOST") * d.k());
        code.put("PAIR_REST", Contact.RETIRED_REST_MILLIS / DAY);
        code.put("STORE_MIN_ACK", (long) d.storeMinAck());
        code.put("BUNDLE_POW", (long) d.bundlePow());
        code.put("POW_FLOOR", (long) d.powFloor());
        code.put("POW_DEFAULT", (long) c.bundlePow());
        code.put("POW_MAX_SEND", (long) MailClient.MAX_POW);
        code.put("BETTER_TIME", hidden("i2p.tegami.dht.LocalStorage", "BETTER_TIME_MILLIS") / DAY);
        code.put("REQUEST_TIMEOUT", Messenger.DEFAULT_TIMEOUT.toSeconds());
        code.put("KEM_LIFETIME", c.kemLifetime().toDays());
        code.put("KEM_ROTATE_BEFORE", c.rotateBefore().toDays());
        code.put("BUNDLE_REPUBLISH", c.bundleRepublish().toHours());
        code.put("PAIR_VALID", c.pairValid().toDays());
        code.put("NODE_KEY_LIFETIME", RelayKeys.LIFETIME_MILLIS / DAY);
        code.put("NODE_KEY_GRACE", RelayKeys.GRACE_MILLIS / DAY);
        code.put("RELAY_SEEN", hidden("i2p.tegami.dht.RelayService", "SEEN_MILLIS") / 3_600_000L);
        code.put("RELAY_MAX_DELAY", hidden("i2p.tegami.dht.RelayService", "MAX_DELAY_SECONDS"));
        code.put("MAX_INDEX_ENTRIES", (long) d.maxIndexEntries());
        assertEquals(code, spec);
    }
}

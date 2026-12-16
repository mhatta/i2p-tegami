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

package i2p.tegami.testvectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.InvalidAddressException;

class GeneratorTest {

    /**
     * The committed vectors must equal freshly generated ones. If this fails after
     * an intended change, regenerate with
     * {@code ./gradlew :tegami-testvectors:run --args=docs/test-vectors} and review the diff.
     */
    @Test
    void committedVectorsAreUpToDate() throws Exception {
        String dir = System.getProperty("tegami.vectorsDir");
        assertTrue(dir != null, "tegami.vectorsDir not set");
        for (Map.Entry<String, String> e : Generator.generate().entrySet()) {
            Path p = Path.of(dir, e.getKey());
            assertTrue(Files.exists(p), "missing " + p);
            assertEquals(Files.readString(p, StandardCharsets.UTF_8), e.getValue(), e.getKey() + " is stale");
        }
    }

    @Test
    void generationIsDeterministic() {
        assertEquals(Generator.generate(), Generator.generate());
    }

    @Test
    void addressVectorsBehaveAsLabelled() throws Exception {
        String json = Generator.generate().get(Generator.JSON_FILE);
        String invalid = json.substring(json.indexOf("\"invalid\""));
        Matcher m = Pattern.compile("\"input\": \"([^\"]*)\"").matcher(invalid);
        int n = 0;
        while (m.find()) {
            String input = m.group(1);
            assertThrows(InvalidAddressException.class, () -> Address.parse(input), input);
            n++;
        }
        assertEquals(6, n);
        Matcher v = Pattern.compile("\"address\": \"(tg1[a-z2-7]{60})\"").matcher(json);
        assertTrue(v.find());
        Address.parse(v.group(1));
    }

    @Test
    void inputDerivation() {
        // SHAKE256("tegami/testvector/v1/x"), so anyone can reproduce the inputs.
        assertEquals(32, Generator.input("x", 32).length);
        assertEquals(i2p.tegami.crypto.Bytes.toHex(Generator.input("x", 32)),
                i2p.tegami.crypto.Bytes.toHex(Generator.input("x", 64)).substring(0, 64));
    }
}

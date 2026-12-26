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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigTest {
    @TempDir
    Path tmp;

    @Test
    void worksWithoutAFile() {
        Config c = Config.parse(new Properties(), tmp, tmp.resolve("data"));
        assertEquals("127.0.0.1:7654", c.i2cp());
        assertEquals(tmp.resolve("data"), c.dataDir());
        assertNull(c.builtinNodes());
        assertEquals(List.of(0, 2525, 1143, 0), List.of(c.webPort(), c.smtpPort(), c.imapPort(), c.sendRateKiB()));
        assertEquals("Tegami-mail", c.i2cpOptions().get("inbound.nickname"));
    }

    @Test
    void theExampleIsRightWithEveryLineOn() throws IOException {
        List<String> on = Files.readAllLines(Path.of("src/dist/tegami-mail.conf.example")).stream()
                .map(l -> l.matches("#[a-z0-9.]+ = .*") ? l.substring(1) : l).toList();
        Path f = tmp.resolve("tegami-mail.conf");
        Files.write(f, on);
        Config c = Config.load(f, tmp.resolve("other"));
        assertEquals(Config.DEFAULT_WEB_PORT, c.webPort());
        assertEquals(tmp.resolve("data"), c.dataDir(), "relative to the file");
        assertEquals(tmp.resolve("builtin-nodes.txt"), c.builtinNodes());
        assertEquals("3", c.i2cpOptions().get("inbound.length"));
    }

    @Test
    void whatItDoesNotKnowIsAnError() {
        for (String line : List.of("web.host=0.0.0.0", "web.port=0", "web.port=x", "smtp.port=70000", "send.rate=-1")) {
            Properties p = new Properties();
            p.setProperty(line.substring(0, line.indexOf('=')), line.substring(line.indexOf('=') + 1));
            assertThrows(IllegalArgumentException.class, () -> Config.parse(p, tmp, tmp), line);
        }
    }

    @Test
    void placesByTheSystem() {
        Path home = tmp.resolve("home");
        assertEquals(home.resolve(".local/share/tegami"), Config.defaultDataDir("Linux", Map.of(), home));
        assertEquals(home.resolve(".config/tegami-mail.conf"), Config.defaultFile("Linux", Map.of(), home));
        assertEquals(tmp.resolve("d/tegami"),
                Config.defaultDataDir("Linux", Map.of("XDG_DATA_HOME", tmp.resolve("d").toString()), home));
        assertEquals(home.resolve(".local/share/tegami"),
                Config.defaultDataDir("Linux", Map.of("XDG_DATA_HOME", "d"), home));
        Map<String, String> win = Map.of("LOCALAPPDATA", tmp.resolve("Local").toString());
        assertEquals(tmp.resolve("Local/Tegami"), Config.defaultDataDir("Windows 11", win, home));
        assertEquals(tmp.resolve("Local/Tegami/tegami-mail.conf"), Config.defaultFile("Windows 11", win, home));
    }

    @Test
    void theBrowser() {
        assertNull(Browser.command("Linux", Map.of(), "http://x"), "no screen");
        assertEquals(List.of("xdg-open", "http://x"), Browser.command("Linux", Map.of("DISPLAY", ":0"), "http://x"));
        assertEquals(List.of("D:\\Win\\System32\\rundll32.exe", "url.dll,FileProtocolHandler", "http://x"),
                Browser.command("Windows 11", Map.of("SystemRoot", "D:\\Win"), "http://x"));
    }
}

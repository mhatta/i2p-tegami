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

package i2p.tegami.echo;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

import i2p.tegami.transport.i2cp.I2cpConfig;

/**
 * The configuration file, a Java properties file; {@code echo.conf} in the
 * distribution says what each line means. Relative paths are taken from the
 * directory of the file.
 *
 * @param keyFile the key that opens the mail store; made if there is no store yet
 * @param perAddress answers to one address in 24 hours
 * @param perHour answers to all in an hour
 * @param minFree bytes of free disk, below which no mail is fetched
 */
public record EchoConfig(I2cpConfig i2cp, Path dataDir, Path keyFile, Path builtinNodes, int sendRateKiB, String name,
        String operator, Duration poll, int perAddress, int perHour, long minFree) {
    private static final String OPTION_PREFIX = "i2cp.option.";
    private static final String NICKNAME = "Tegami-echo";
    private static final int MAX_NAME = 64;

    public static EchoConfig load(Path file) throws IOException {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            p.load(r);
        }
        return parse(p, file.toAbsolutePath().getParent());
    }

    static EchoConfig parse(Properties p, Path base) throws IOException {
        try {
            I2cpConfig hostPort = I2cpConfig.parse(text(p, "i2cp", "127.0.0.1:7654"));
            Map<String, String> options = new LinkedHashMap<>();
            options.put("inbound.nickname", NICKNAME);
            options.put("outbound.nickname", NICKNAME);
            for (String k : p.stringPropertyNames()) {
                if (k.startsWith(OPTION_PREFIX)) {
                    options.put(k.substring(OPTION_PREFIX.length()), p.getProperty(k).strip());
                }
            }
            String operator = text(p, "operator", "");
            if (operator.isEmpty()) {
                throw new IllegalArgumentException("operator is missing: every answer says who runs the address");
            }
            String name = text(p, "name", "Tegami Echo");
            if (name.isEmpty() || name.length() > MAX_NAME) {
                throw new IllegalArgumentException("name must have 1 to " + MAX_NAME + " characters");
            }
            return new EchoConfig(new I2cpConfig(hostPort.host(), hostPort.port(), options),
                    base.resolve(text(p, "data.dir", "data")), base.resolve(text(p, "key.file", "data/store.key")),
                    base.resolve(text(p, "builtin.nodes", "builtin-nodes.txt")), number(p, "send.rate", 0, 0), name,
                    operator, Duration.ofMinutes(number(p, "poll.minutes", 2, 1)), number(p, "limit.address", 5, 1),
                    number(p, "limit.all", 60, 1), number(p, "min.free.mb", 1024, 0) * 1048576L);
        } catch (IllegalArgumentException e) {
            throw new IOException("bad configuration: " + e.getMessage(), e);
        }
    }

    private static String text(Properties p, String key, String otherwise) {
        return p.getProperty(key, otherwise).strip();
    }

    private static int number(Properties p, String key, int otherwise, int least) {
        int n;
        try {
            n = Integer.parseInt(text(p, key, String.valueOf(otherwise)));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(key + " must be a whole number", e);
        }
        if (n < least) {
            throw new IllegalArgumentException(key + " must be at least " + least);
        }
        return n;
    }
}

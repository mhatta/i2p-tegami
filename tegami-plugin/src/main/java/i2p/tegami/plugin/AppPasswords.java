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

package i2p.tegami.plugin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import i2p.tegami.crypto.Aead;
import i2p.tegami.crypto.Base32;
import i2p.tegami.crypto.DecryptionException;
import i2p.tegami.crypto.Hkdf;

/**
 * Application passwords for mail programs (spec 11). Each one opens the
 * store as the main password does, but only for one identity, and can be
 * withdrawn alone. The file {@code apppasswords} next to {@code derivparams}
 * holds, for each, a random salt and the master key and the identity's
 * address sealed with a key derived from the password; it is read while the
 * store is locked, since a mail program may log in then. A password is 128
 * random bits, so HKDF is enough to derive its key.
 */
final class AppPasswords {
    static final String FILE = "apppasswords";
    private static final String LABEL = "tegami/apppw/v1";

    private final Path file;
    private final SecureRandom random;

    AppPasswords(Path mailDir, SecureRandom random) {
        this.file = mailDir.resolve(FILE);
        this.random = random;
    }

    /** A new password: {id, password}. The password is shown once and kept nowhere. */
    synchronized String[] add(byte[] masterKey, String address) throws IOException {
        byte[] pw = new byte[16];
        random.nextBytes(pw);
        String password = normalize(Base32.encode(pw));
        byte[] idb = new byte[8];
        random.nextBytes(idb);
        String id = HexFormat.of().formatHex(idb);
        byte[] salt = new byte[16];
        random.nextBytes(salt);
        byte[] addr = address.getBytes(StandardCharsets.UTF_8);
        byte[] plain = new byte[masterKey.length + addr.length];
        System.arraycopy(masterKey, 0, plain, 0, masterKey.length);
        System.arraycopy(addr, 0, plain, masterKey.length, addr.length);
        byte[] box = Aead.encrypt(key(password, salt), aad(id), plain);
        Arrays.fill(plain, (byte) 0);
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("id", id);
        entry.put("salt", Base64.getEncoder().encodeToString(salt));
        entry.put("box", Base64.getEncoder().encodeToString(box));
        List<Object> all = new ArrayList<>(read());
        all.add(entry);
        write(all);
        return new String[] {id, password};
    }

    /**
     * The master key and the identity of a password, or {@code null} if no
     * entry opens with it.
     */
    synchronized Opened open(String password) throws IOException {
        String p = normalize(password);
        for (Object o : read()) {
            if (!(o instanceof Map<?, ?> m)) {
                continue;
            }
            try {
                String id = (String) m.get("id");
                byte[] salt = Base64.getDecoder().decode((String) m.get("salt"));
                byte[] box = Base64.getDecoder().decode((String) m.get("box"));
                byte[] plain = Aead.decrypt(key(p, salt), aad(id), box);
                byte[] mk = Arrays.copyOf(plain, 32);
                String addr = new String(plain, 32, plain.length - 32, StandardCharsets.UTF_8);
                Arrays.fill(plain, (byte) 0);
                return new Opened(id, mk, addr);
            } catch (DecryptionException | RuntimeException e) {
                // not this one
            }
        }
        return null;
    }

    record Opened(String id, byte[] masterKey, String address) {
    }

    synchronized void remove(String id) throws IOException {
        List<Object> all = new ArrayList<>(read());
        all.removeIf(o -> o instanceof Map<?, ?> m && id.equals(m.get("id")));
        write(all);
    }

    private static byte[] key(String password, byte[] salt) {
        return Hkdf.key(password.getBytes(StandardCharsets.US_ASCII), salt, LABEL);
    }

    private static byte[] aad(String id) {
        return (LABEL + "|" + id).getBytes(StandardCharsets.US_ASCII);
    }

    /** Groups of four letters, for typing; spaces, dashes and case do not matter when it is given back. */
    private static String group(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            if (i > 0 && i % 4 == 0) {
                b.append('-');
            }
            b.append(s.charAt(i));
        }
        return b.toString();
    }

    static String normalize(String password) {
        String s = password.replace("-", "").replace(" ", "").toLowerCase(Locale.ROOT);
        return group(s);
    }

    private List<?> read() throws IOException {
        if (!Files.exists(file)) {
            return List.of();
        }
        try {
            Object v = Json.parse(Files.readString(file, StandardCharsets.UTF_8));
            return v instanceof List<?> l ? l : List.of();
        } catch (Json.ParseException e) {
            throw new IOException("cannot read " + file, e);
        }
    }

    private void write(List<Object> all) throws IOException {
        Path tmp = file.resolveSibling(FILE + ".tmp");
        Files.writeString(tmp, Json.write(all), StandardCharsets.UTF_8);
        Engine.ownerOnly(tmp);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}

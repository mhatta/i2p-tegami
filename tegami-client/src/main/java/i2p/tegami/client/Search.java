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

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What the user looks for: words, all of which must be found, each in any
 * place and also inside of longer ones, as Japanese has no spaces between
 * them. Upper and lower case are the same, and so are the wide and the narrow
 * form of a character.
 */
final class Search {
    private static final int LEAST_OF_ADDRESS = 6;
    private final List<String> words = new ArrayList<>();

    Search(String words) {
        for (String w : plain(words).split("[\\s\\p{Z}]+")) {
            if (!w.isEmpty()) {
                this.words.add(w);
            }
        }
    }

    private static String plain(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }

    /** One mail to look through, piece by piece; reading its text can be left out once {@link #found}. */
    Looking look() {
        return new Looking();
    }

    final class Looking {
        private final List<String> missing = new ArrayList<>(words);

        Looking in(String s) {
            if (s != null && !missing.isEmpty()) {
                String p = plain(s);
                missing.removeIf(p::contains);
            }
            return this;
        }

        /** An address is found only by a longer piece of it: two or three letters are somewhere in most of them. */
        Looking address(String a) {
            if (a != null) {
                missing.removeIf(w -> w.length() >= LEAST_OF_ADDRESS && a.contains(w));
            }
            return this;
        }

        Looking in(Mime.Parsed m) {
            in(m.text());
            m.attachments().forEach(a -> in(a.name()));
            return this;
        }

        boolean found() {
            return missing.isEmpty();
        }
    }
}

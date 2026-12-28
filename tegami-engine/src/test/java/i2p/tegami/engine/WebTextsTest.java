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

package i2p.tegami.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import i2p.tegami.client.ClientException;
import i2p.tegami.client.Json;

/** The texts of the web interface (docs/translating.md): a language that lacks one would show it in English. */
class WebTextsTest {
    private static final Path WEB = Path.of("src/web");
    private static final Pattern PLURAL = Pattern.compile("(.+)_(zero|one|two|few|many|other)");
    private static final Pattern PLACE = Pattern.compile("\\{(\\w+)}");

    private static Map<String, Object> read(String name) throws Exception {
        return Json.object(Files.readString(WEB.resolve("lang").resolve(name + ".json")));
    }

    private static String base(String key) {
        Matcher m = PLURAL.matcher(key);
        return m.matches() ? m.group(1) : key;
    }

    /** The places in the texts by key, without the forms of the plural. */
    private static Map<String, Set<String>> places(Map<String, Object> texts) {
        Map<String, Set<String>> out = new TreeMap<>();
        texts.forEach((k, v) -> {
            Set<String> all = out.computeIfAbsent(base(k), x -> new TreeSet<>());
            PLACE.matcher((String) v).results().forEach(r -> all.add(r.group(1)));
        });
        return out;
    }

    @Test
    void everyLanguageHasEveryText() throws Exception {
        Set<String> files;
        try (Stream<Path> s = Files.list(WEB.resolve("lang"))) {
            files = s.map(p -> p.getFileName().toString().replace(".json", "")).collect(Collectors.toCollection(TreeSet::new));
        }
        files.remove("languages");
        assertEquals(files, new TreeSet<>(read("languages").keySet()), "lang/languages.json names the files beside it");
        Map<String, Set<String>> english = places(read("en"));
        for (String code : files) {
            Map<String, Object> texts = read(code);
            Map<String, Set<String>> places = places(texts);
            assertEquals(english.keySet(), places.keySet(), code);
            assertEquals(english, places, code + ": what stands in braces");
            for (Map.Entry<String, Object> t : texts.entrySet()) {
                assertFalse(((String) t.getValue()).isBlank(), code + ": " + t.getKey());
                if (!base(t.getKey()).equals(t.getKey())) {
                    assertTrue(texts.containsKey(base(t.getKey()) + "_other"), code + ": " + t.getKey());
                }
            }
        }
    }

    @Test
    void thePagesUseTheTextsThereAreAndNoOthers() throws Exception {
        String html = Files.readString(WEB.resolve("index.html"));
        String js = Files.readString(WEB.resolve("app.js"));
        Set<String> keys = places(read("en")).keySet();
        Set<String> used = new TreeSet<>();
        Pattern.compile("data-t(?:-placeholder)?=\"([^\"]+)\"").matcher(html).results().forEach(r -> used.add(r.group(1)));
        Pattern.compile("(?:\\bt|parts)\\('([^']+)'[,)]").matcher(js).results().forEach(r -> used.add(r.group(1)));
        for (String k : used) {
            assertTrue(keys.contains(k), "no text for " + k);
        }
        // and those that the program puts together, or chooses between: t('state.' + ...), t(x ? 'a' : 'b')
        Set<String> beginnings = Pattern.compile("'([a-z.-]+[.-])' \\+").matcher(js).results().map(r -> r.group(1))
                .collect(Collectors.toSet());
        for (String k : keys) {
            assertTrue(used.contains(k) || js.contains("'" + k + "'") || beginnings.stream().anyMatch(k::startsWith),
                    "nothing uses " + k);
        }
    }

    /** What the page can get back is said in the user's language; the others are mistakes of the page. */
    @Test
    void thereIsATextForWhatGoesWrong() throws Exception {
        Set<String> keys = places(read("en")).keySet();
        for (ClientException.Reason r : ClientException.Reason.values()) {
            if (r != ClientException.Reason.BAD_ID && r != ClientException.Reason.BAD_SETTING) {
                assertTrue(keys.contains("error." + r), r.name());
            }
        }
    }

    /** The pages may not run or load anything but their own files: a text is never taken for markup. */
    @Test
    void thePagesMakeNoMarkupOfTexts() throws IOException {
        for (String f : new String[] {"app.js", "lang.js"}) {
            String js = Files.readString(WEB.resolve(f));
            for (String bad : new String[] {"innerHTML", "outerHTML", "insertAdjacentHTML", "document.write", "eval("}) {
                assertFalse(js.contains(bad), f + ": " + bad);
            }
        }
    }
}

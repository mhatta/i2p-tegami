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

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Opens a page in the user's browser, with the system's own command for it. */
final class Browser {
    private Browser() {
    }

    /** The command, or {@code null} where there is no screen. */
    static List<String> command(String os, Map<String, String> env, String page) {
        String o = os.toLowerCase(Locale.ROOT);
        if (o.startsWith("windows")) {
            // by its full name: Windows looks in the current directory before its own
            String root = env.getOrDefault("SystemRoot", "C:\\Windows");
            return List.of(root + "\\System32\\rundll32.exe", "url.dll,FileProtocolHandler", page);
        }
        if (o.startsWith("mac")) {
            return List.of("open", page);
        }
        return env.containsKey("DISPLAY") || env.containsKey("WAYLAND_DISPLAY") ? List.of("xdg-open", page) : null;
    }

    /** Whether the browser seems to have been opened. */
    static boolean open(String page) {
        List<String> command = command(System.getProperty("os.name"), System.getenv(), page);
        if (command == null) {
            return false;
        }
        try {
            Process p = new ProcessBuilder(command).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            // it may stay for as long as the browser does
            return !p.waitFor(5, TimeUnit.SECONDS) || p.exitValue() == 0;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}

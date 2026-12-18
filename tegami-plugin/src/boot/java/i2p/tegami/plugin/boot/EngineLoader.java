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


package i2p.tegami.plugin.boot;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

/**
 * Loads the engine from the plugin's {@code lib/} directory. Tegami's own
 * classes and BouncyCastle come from {@code lib/} first: the router's
 * {@code router.jar} carries part of an older BouncyCastle in the same
 * packages, and webapps load parent-first. Everything else (the JDK, I2P,
 * the servlet API) comes from the parent, so that the engine uses the
 * router's I2P.
 */
public final class EngineLoader extends URLClassLoader {
    static {
        registerAsParallelCapable();
    }

    public EngineLoader(URL[] jars, ClassLoader parent) {
        super(jars, parent);
    }

    /** Whether a class or resource comes from {@code lib/} before the parent. */
    static boolean ownFirst(String name) {
        String n = name.replace('/', '.');
        return (n.startsWith("i2p.tegami.") && !n.startsWith("i2p.tegami.plugin.boot."))
                || n.startsWith("org.bouncycastle.");
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        synchronized (getClassLoadingLock(name)) {
            Class<?> c = findLoadedClass(name);
            if (c == null && ownFirst(name)) {
                try {
                    c = findClass(name);
                } catch (ClassNotFoundException e) {
                    // not in lib/: ask the parent
                }
            }
            if (c == null) {
                c = super.loadClass(name, false);
            }
            if (resolve) {
                resolveClass(c);
            }
            return c;
        }
    }

    @Override
    public URL getResource(String name) {
        if (ownFirst(name)) {
            URL u = findResource(name);
            if (u != null) {
                return u;
            }
        }
        return super.getResource(name);
    }

    @Override
    public Enumeration<URL> getResources(String name) throws IOException {
        if (!ownFirst(name)) {
            return super.getResources(name);
        }
        List<URL> out = new ArrayList<>(Collections.list(findResources(name)));
        ClassLoader p = getParent();
        if (p != null) {
            for (URL u : Collections.list(p.getResources(name))) {
                if (!out.contains(u)) {
                    out.add(u);
                }
            }
        }
        return Collections.enumeration(out);
    }
}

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

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

import javax.servlet.ServletContext;
import javax.servlet.ServletContextEvent;
import javax.servlet.ServletContextListener;

import net.i2p.I2PAppContext;

/**
 * Starts the engine when the router starts the plugin's webapp, and stops it
 * when the webapp stops (plugin stop, update, removal, router shutdown).
 *
 * <pre>
 * $CONFIG/plugins/tegami/lib/*.jar             the engine (see {@link EngineLoader})
 * $CONFIG/plugins/tegami/builtin-nodes.txt     built-in nodes, replaced by each update
 * $CONFIG/tegami/                              data, kept when the plugin is removed
 * $CONFIG/tegami/lib-run/run-NNN/              the copies of lib/ that the engine runs from
 * </pre>
 *
 * The engine runs from copies of the jars, not from {@code lib/}: on Windows
 * a jar that a class loader has opened cannot be deleted or replaced, so the
 * router could neither remove nor update the plugin while the engine ran (and
 * Java may keep jars open even after the loader is closed). Each start
 * deletes the copies of earlier runs that are no longer in use.
 *
 * The context parameters {@code tegami.pluginDir} and {@code tegami.dataDir}
 * override the two directories, for tests.
 */
public final class BootListener implements ServletContextListener {
    static final String ENGINE = "i2p.tegami.engine";
    static final String ENGINE_CLASS = "i2p.tegami.engine.Engine";

    /** The engine as the webapp sees it: JDK types only. */
    static final class Handle {
        final Function<Object[], Object[]> api;
        final AutoCloseable engine;
        final EngineLoader loader;
        final File runDir;
        final AtomicBoolean stopped = new AtomicBoolean();
        volatile PluginApp app;

        Handle(Function<Object[], Object[]> api, AutoCloseable engine, EngineLoader loader, File runDir) {
            this.api = api;
            this.engine = engine;
            this.loader = loader;
            this.runDir = runDir;
        }
    }

    @Override
    public void contextInitialized(ServletContextEvent event) {
        ServletContext sc = event.getServletContext();
        I2PAppContext ctx = I2PAppContext.getGlobalContext();
        File pluginDir = dir(sc, "tegami.pluginDir", new File(new File(ctx.getConfigDir(), "plugins"), "tegami"));
        File dataDir = dir(sc, "tegami.dataDir", new File(ctx.getConfigDir(), "tegami"));
        try {
            PluginApp.stopLeft(ctx); // it would hold the data directory
            Handle h = start(pluginDir, dataDir, sendRate(ctx), mailPorts(ctx));
            sc.setAttribute(ENGINE, h);
            h.app = PluginApp.register(ctx, h, sc);
        } catch (Exception e) {
            sc.log("I2P-Tegami: cannot start the engine", e);
            sc.setAttribute(ENGINE + ".error", String.valueOf(e));
        }
    }

    private static File dir(ServletContext sc, String param, File dflt) {
        String v = sc.getInitParameter(param);
        return v == null || v.isEmpty() ? dflt : new File(v);
    }

    /**
     * Half of the router's outbound bandwidth, at least 8 KiB/s: Tegami must
     * not fill the router's share (m5.md, the mixed run).
     */
    static long sendRate(I2PAppContext ctx) {
        int kbps = ctx.getProperty("i2np.bandwidth.outboundKBytesPerSecond", 60);
        return Math.max(8, kbps / 2) * 1024L;
    }

    /**
     * The ports of the local SMTP and IMAP servers, if the router's advanced
     * configuration sets {@code tegami.smtp.port} or {@code tegami.imap.port}
     * (0 turns a server off); otherwise the engine's defaults, 2525 and 1143.
     */
    static Map<String, String> mailPorts(I2PAppContext ctx) {
        Map<String, String> m = new HashMap<>();
        for (String k : new String[] {"smtp.port", "imap.port"}) {
            String v = ctx.getProperty("tegami." + k);
            if (v != null && v.trim().matches("\\d{1,5}")) {
                m.put(k, v.trim());
            }
        }
        return m;
    }

    static Handle start(File pluginDir, File dataDir, long sendRate) throws Exception {
        return start(pluginDir, dataDir, sendRate, Map.of());
    }

    @SuppressWarnings("unchecked")
    static Handle start(File pluginDir, File dataDir, long sendRate, Map<String, String> extra) throws Exception {
        File lib = new File(pluginDir, "lib");
        File[] jars = lib.listFiles((d, n) -> n.endsWith(".jar"));
        if (jars == null || jars.length == 0) {
            throw new IOException("no jars in " + lib);
        }
        Arrays.sort(jars);
        File runDir = copyJars(jars, new File(dataDir, "lib-run"));
        jars = runDir.listFiles((d, n) -> n.endsWith(".jar"));
        Arrays.sort(jars);
        List<URL> urls = new ArrayList<>();
        for (File j : jars) {
            try {
                urls.add(j.toURI().toURL());
            } catch (MalformedURLException e) {
                throw new IOException(e);
            }
        }
        EngineLoader loader = new EngineLoader(urls.toArray(new URL[0]), BootListener.class.getClassLoader());
        Map<String, String> config = new HashMap<>();
        config.put("dataDir", dataDir.getAbsolutePath());
        config.put("builtinNodes", new File(pluginDir, "builtin-nodes.txt").getAbsolutePath());
        config.put("sendRate", Long.toString(sendRate));
        config.put("version", version(pluginDir));
        config.putAll(extra);
        Thread t = Thread.currentThread();
        ClassLoader before = t.getContextClassLoader();
        t.setContextClassLoader(loader);
        try {
            Object engine = loader.loadClass(ENGINE_CLASS).getConstructor(Map.class).newInstance(config);
            return new Handle((Function<Object[], Object[]>) engine, (AutoCloseable) engine, loader, runDir);
        } catch (Exception | LinkageError e) {
            loader.close();
            deleteTree(runDir);
            if (e instanceof InvocationTargetException && e.getCause() instanceof Exception cause) {
                throw cause; // the engine's own reason, for the web interface to show
            }
            throw e;
        } finally {
            t.setContextClassLoader(before);
        }
    }

    private static String version(File pluginDir) {
        Properties p = new Properties();
        try (InputStream in = new FileInputStream(new File(pluginDir, "plugin.config"))) {
            p.load(in);
        } catch (IOException e) {
            return "dev";
        }
        return p.getProperty("version", "dev");
    }

    @Override
    public void contextDestroyed(ServletContextEvent event) {
        ServletContext sc = event.getServletContext();
        Object h = sc.getAttribute(ENGINE);
        sc.removeAttribute(ENGINE);
        System.err.println("I2P-Tegami: the router stops the webapp" + (h instanceof Handle ? "" : "; no engine was running"));
        if (h instanceof Handle handle) {
            stop(handle, sc);
            if (handle.app != null) {
                handle.app.unregister();
            }
        }
    }

    /** Stops the engine once; the router may ask twice (plugin stop, then the webapp). */
    static void stop(Handle h, ServletContext sc) {
        if (!h.stopped.compareAndSet(false, true)) {
            return;
        }
        try {
            h.engine.close();
        } catch (Exception | LinkageError e) {
            // also on standard error, which reaches wrapper.log with the engine's own log
            System.err.println("I2P-Tegami: error while stopping: " + e);
            e.printStackTrace();
            if (sc != null) {
                sc.log("I2P-Tegami: error while stopping", e);
            }
        }
        try {
            h.loader.close();
        } catch (IOException e) {
            // nothing more to do
        }
        // may fail on Windows while Java still holds a jar; the next start tries again
        if (h.runDir != null) {
            deleteTree(h.runDir);
        }
    }

    /**
     * Copies the jars to a new directory under {@code base}, after deleting
     * the directories of earlier runs that can be deleted.
     */
    static File copyJars(File[] jars, File base) throws IOException {
        File[] old = base.listFiles(File::isDirectory);
        if (old != null) {
            for (File d : old) {
                deleteTree(d);
            }
        }
        Files.createDirectories(base.toPath());
        File dir = Files.createTempDirectory(base.toPath(), "run-").toFile();
        for (File j : jars) {
            Files.copy(j.toPath(), new File(dir, j.getName()).toPath(), StandardCopyOption.COPY_ATTRIBUTES);
        }
        return dir;
    }

    /** Deletes a directory and what is in it, as far as it can. */
    static void deleteTree(File f) {
        File[] in = f.listFiles();
        if (in != null) {
            for (File c : in) {
                deleteTree(c);
            }
        }
        // fails while in use (Windows); the next start tries again
        f.delete();
    }
}

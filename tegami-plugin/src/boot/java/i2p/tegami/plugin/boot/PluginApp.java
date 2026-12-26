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

import javax.servlet.ServletContext;

import net.i2p.I2PAppContext;
import net.i2p.app.ClientApp;
import net.i2p.app.ClientAppManager;
import net.i2p.app.ClientAppState;

/**
 * The engine registered with the router under the plugin's name, so that the
 * router's own "stop plugin" (also run on update and removal) stops it
 * directly. The router stops a plugin's webapps too, which stops the engine
 * through {@link BootListener}; but a removed plugin was seen to keep its node
 * running, I2CP session and all, until the router restarted, with no sign
 * that the webapp had been stopped. PluginStarter.stopPlugin calls
 * {@link #shutdown} on a registered app before anything else.
 */
final class PluginApp implements ClientApp {
    static final String NAME = "tegami";

    private final ClientAppManager manager;
    private final BootListener.Handle handle;
    private final ServletContext sc;
    private volatile ClientAppState state = ClientAppState.RUNNING;

    private PluginApp(ClientAppManager manager, BootListener.Handle handle, ServletContext sc) {
        this.manager = manager;
        this.handle = handle;
        this.sc = sc;
    }

    /**
     * Stops an engine still registered from an earlier start of the plugin:
     * it holds the data directory and the same I2P destination.
     */
    static void stopLeft(I2PAppContext ctx) {
        ClientAppManager m = ctx.clientAppManager();
        ClientApp old = m == null ? null : m.getRegisteredApp(NAME);
        if (old == null) {
            return;
        }
        System.err.println("I2P-Tegami: stopping an engine left from an earlier start");
        try {
            old.shutdown(null);
        } catch (Throwable t) {
            System.err.println("I2P-Tegami: " + t);
        }
        m.unregister(old);
    }

    /** Registers the engine. Returns null if the context has no client app manager (not a router). */
    static PluginApp register(I2PAppContext ctx, BootListener.Handle handle, ServletContext sc) {
        ClientAppManager m = ctx.clientAppManager();
        if (m == null) {
            return null;
        }
        PluginApp app = new PluginApp(m, handle, sc);
        if (!m.register(app)) {
            return null;
        }
        return app;
    }

    void unregister() {
        manager.unregister(this);
    }

    @Override
    public void startup() {
        // started with the webapp
    }

    @Override
    public synchronized void shutdown(String[] args) {
        if (state != ClientAppState.RUNNING) {
            return;
        }
        System.err.println("I2P-Tegami: the router stops the plugin");
        state = ClientAppState.STOPPING;
        BootListener.stop(handle, sc);
        state = ClientAppState.STOPPED;
        manager.notify(this, ClientAppState.STOPPED, "stopped", null);
    }

    @Override
    public ClientAppState getState() {
        return state;
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDisplayName() {
        return "I2P-Tegami";
    }
}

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

/**
 * What a screen shows of the client, also while the store is locked.
 *
 * @param node the state of the DHT node
 * @param nodeError why it could not be started the last time, or lost the router; or {@code null}
 * @param destination the node's {@code .b32.i2p} name, or {@code null} while it is not running
 * @param peers the peers in the node's routing table
 * @param initialized whether there is a store
 * @param unlocked whether the store and the screen are open
 * @param screenLocked whether the store is open and only the screen is locked
 * @param ready whether mail can be sent: {@code unlocked}, and the node runs
 * @param password whether the store has a password; if not, a key kept elsewhere opens it
 * @param checking whether a {@link TegamiClient#check} is under way
 * @param checkIncomplete whether the last check could not read every mailbox, so that there may be mail it did not see
 * @param movedAway whether the store was given up for a copy on another device ({@link TegamiClient#backup}), so
 *     that nothing is fetched or sent here; false while the store is closed
 */
public record Status(NodeState node, String nodeError, String destination, int peers, boolean initialized,
        boolean unlocked, boolean screenLocked, boolean ready, boolean password, boolean checking,
        boolean checkIncomplete, RelayStatus relays, boolean movedAway) {

    /** The state of the DHT node. */
    public enum NodeState {
        /** Connecting to the router. */
        STARTING,
        RUNNING,
        /** The router could not be reached, or went away; tried again every minute. */
        FAILED
    }

    /**
     * What a screen shows of the relays.
     *
     * @param mode the setting
     * @param known relays known
     * @param needed relays needed before mail goes through them
     * @param inUse whether mail goes through relays now, or would if there were any
     * @param relaying whether this node relays for others
     */
    public record RelayStatus(RelayMode mode, int known, int needed, boolean inUse, boolean relaying) {
    }
}

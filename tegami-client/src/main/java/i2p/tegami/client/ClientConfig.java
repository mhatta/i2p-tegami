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

import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.function.Supplier;

import i2p.tegami.core.MailConfig;
import i2p.tegami.crypto.store.KdfParameters;
import i2p.tegami.protocol.ProtocolParams;

/**
 * How a {@link TegamiClient} runs.
 *
 * <pre>
 * dataDir/node/      the DHT node: node.key, and the files of i2p.tegami.dht.Node
 * dataDir/mail/      the encrypted local store (spec 10)
 * </pre>
 *
 * @param builtinNodes the file with the nodes to join through
 * @param sendRate bytes a second of outgoing datagrams, 0 for no limit
 * @param poll how often to look for new mail ({@code POLL_INTERVAL}), or {@code null} to look only when
 *     {@link TegamiClient#check} is called
 * @param autoLock what is locked after a while without activity
 * @param kdf makes the Argon2id parameters of a new store
 */
public record ClientConfig(Path dataDir, Path builtinNodes, long sendRate, Duration poll, AutoLock autoLock,
        Supplier<KdfParameters> kdf, ProtocolParams params, MailConfig mail) {

    /** What is locked after a while without activity. */
    public enum AutoLock {
        /** The store: no mail is fetched, and the key is gone from memory (the plugin). */
        STORE,
        /** The screen alone: mail is still fetched, and the key stays in memory (the Android app). */
        SCREEN
    }

    /** With the default parameters. */
    public ClientConfig(Path dataDir, Path builtinNodes, long sendRate, Duration poll, AutoLock autoLock) {
        this(dataDir, builtinNodes, sendRate, poll, autoLock, () -> KdfParameters.generateDefault(new SecureRandom()),
                ProtocolParams.DEFAULT, MailConfig.DEFAULT);
    }
}

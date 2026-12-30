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

package i2p.tegami.daemon;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import i2p.tegami.crypto.XWing;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.comm.CommPacket;
import i2p.tegami.protocol.comm.StoreRequest;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.Fragment;
import i2p.tegami.transport.Transport;
import i2p.tegami.transport.i2cp.I2cpConfig;

/**
 * Reach and delay of store requests by {@code EMAIL_SIZE} (implementation
 * plan, section 6: send 1,000 Datagram2 of each size and keep the largest
 * size that still arrives 95 % of the time).
 *
 * <p>Each datagram is a real {@code S} packet carrying an Email packet of the
 * candidate size, so the measured size is what the network will carry. The
 * sizes take turns, so that changes on the network over the run affect all
 * of them alike. The receiver identifies each datagram by its {@code CID}.
 */
final class DatagramMeasurement {
    private DatagramMeasurement() {
    }

    private record Sent(int seq, int size, long unixMillis, long nanos, boolean failed) {
    }

    static void run(I2cpConfig from, I2cpConfig to, List<Integer> emailSizes, int count, long intervalMillis,
            long waitMillis, Report out, RawLog raw) throws Exception {
        SecureRandom r = new SecureRandom();
        Path dir = Files.createTempDirectory("tegami-measure");
        Transport a = Sessions.open(from, dir, "sender");
        Transport b = Sessions.open(to, dir, "receiver");
        try {
            long warmStart = System.currentTimeMillis();
            long warm = Sessions.warmUp(a, b, 15 * 60_000L);
            raw.row("warmup", 0, 0, warmStart, warm, true, "");
            byte[] kem = XWing.generateKeyPair(r).publicKey();
            List<EmailPacket> packets = new ArrayList<>();
            List<Integer> lengths = new ArrayList<>();
            for (int size : emailSizes) {
                ProtocolParams p = new ProtocolParams(size, 3000, 16, 4, 0);
                Fragment f = new Fragment(Bytes32.random(r), Bytes32.random(r), 1, 2, null, 0,
                        Sessions.random(r, p.fragmentSize() - Fragment.FIXED_SIZE));
                EmailPacket e = EmailPacket.seal(f, kem, p, r);
                packets.add(e);
                lengths.add(new StoreRequest(Bytes32.ZERO, e).encode().length);
            }
            Map<Bytes32, Sent> sent = new ConcurrentHashMap<>();
            Map<Bytes32, Long> arrived = new ConcurrentHashMap<>();
            b.setHandler((src, payload) -> {
                if (payload.length > CommPacket.HEADER_SIZE) {
                    int off = CommPacket.PREFIX.length + 2; // PFX, TYPE, VER
                    byte[] cid = java.util.Arrays.copyOfRange(payload, off, off + Bytes32.SIZE);
                    arrived.putIfAbsent(Bytes32.of(cid), System.nanoTime());
                }
            });
            int[] failedSends = new int[emailSizes.size()];
            for (int i = 0; i < count * emailSizes.size(); i++) {
                int k = i % emailSizes.size();
                Bytes32 cid = Bytes32.random(r);
                byte[] dgram = new StoreRequest(cid, packets.get(k)).encode();
                long unix = System.currentTimeMillis();
                long nanos = System.nanoTime();
                boolean failed = false;
                try {
                    a.send(b.localDestination(), dgram);
                } catch (Exception e) {
                    failedSends[k]++;
                    failed = true;
                }
                sent.put(cid, new Sent(i, k, unix, nanos, failed));
                Thread.sleep(intervalMillis);
            }
            Thread.sleep(waitMillis);

            List<Map.Entry<Bytes32, Sent>> inOrder = new ArrayList<>(sent.entrySet());
            inOrder.sort(Comparator.comparingInt(e -> e.getValue().seq()));
            for (Map.Entry<Bytes32, Sent> e : inOrder) {
                Sent s = e.getValue();
                Long t = arrived.get(e.getKey());
                raw.row("datagram", s.seq(), emailSizes.get(s.size()), s.unixMillis(),
                        t == null ? null : (t - s.nanos()) / 1_000_000, t != null,
                        s.failed() ? "send_error=1" : "");
            }

            out.heading("Store requests over I2P by EMAIL_SIZE");
            out.line("From I2CP " + from.host() + ":" + from.port() + " to " + to.host() + ":" + to.port()
                    + "; " + count + " of each size, one every " + intervalMillis * emailSizes.size()
                    + " ms per size; " + Report.seconds(waitMillis) + " allowed after the last. Warm-up took "
                    + Report.seconds(warm) + ".");
            out.line("");
            List<List<Object>> rows = new ArrayList<>();
            for (int k = 0; k < emailSizes.size(); k++) {
                List<Long> delays = new ArrayList<>();
                int n = 0;
                for (Map.Entry<Bytes32, Sent> e : sent.entrySet()) {
                    if (e.getValue().size() != k) {
                        continue;
                    }
                    n++;
                    Long t = arrived.get(e.getKey());
                    if (t != null) {
                        delays.add((t - e.getValue().nanos()) / 1_000_000);
                    }
                }
                rows.add(List.of(emailSizes.get(k), lengths.get(k), n, delays.size(),
                        Report.percent(delays.size(), n), Report.seconds(Report.percentile(delays, 50)),
                        Report.seconds(Report.percentile(delays, 95)), failedSends[k]));
            }
            out.table(List.of("EMAIL_SIZE", "datagram bytes", "sent", "arrived", "rate", "median delay",
                "95th percentile", "send errors"), rows);
            out.line("Decision rule (implementation plan): the largest size with at least 95 % arriving.");
        } finally {
            a.close();
            b.close();
        }
    }
}

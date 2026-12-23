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

package i2p.tegami.mailserver;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;

/** One connection of a line-based protocol, which can turn to TLS (STARTTLS). */
final class Conn implements Closeable {
    /** Longest command line read; a literal is read apart. */
    static final int MAX_LINE = 64 * 1024;

    private Socket socket;
    private InputStream in;
    private OutputStream out;
    private boolean tls;

    Conn(Socket socket) throws IOException {
        this.socket = socket;
        this.in = new BufferedInputStream(socket.getInputStream());
        this.out = new BufferedOutputStream(socket.getOutputStream());
    }

    boolean tls() {
        return tls;
    }

    /**
     * Turns the connection to TLS, as the server. The caller first makes sure,
     * with {@link #pending()} before it answers STARTTLS, that the client sent
     * nothing after the command: that would have come in the clear, and must
     * not be taken as if it came over TLS.
     */
    void startTls(SSLContext ctx) throws IOException {
        SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket(socket, null, socket.getPort(), true);
        s.setUseClientMode(false);
        s.setEnabledProtocols(new String[] {"TLSv1.3", "TLSv1.2"});
        s.startHandshake();
        socket = s;
        in = new BufferedInputStream(s.getInputStream());
        out = new BufferedOutputStream(s.getOutputStream());
        tls = true;
    }

    /** A line without its CRLF (a bare LF is taken too), or {@code null} at the end. */
    String readLine() throws IOException {
        byte[] l = readRawLine(MAX_LINE);
        return l == null ? null : new String(l, StandardCharsets.UTF_8);
    }

    /** A line as bytes, without its CRLF, or {@code null} at the end. */
    byte[] readRawLine(int max) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        while (true) {
            int c = in.read();
            if (c < 0) {
                if (b.size() == 0) {
                    return null;
                }
                throw new EOFException("connection closed in a line");
            }
            if (c == '\n') {
                byte[] l = b.toByteArray();
                if (l.length > 0 && l[l.length - 1] == '\r') {
                    return java.util.Arrays.copyOf(l, l.length - 1);
                }
                return l;
            }
            if (b.size() >= max) {
                throw new IOException("line too long");
            }
            b.write(c);
        }
    }

    /** Exactly {@code n} bytes. */
    byte[] read(int n) throws IOException {
        byte[] b = in.readNBytes(n);
        if (b.length < n) {
            throw new EOFException("connection closed in a literal");
        }
        return b;
    }

    /** Whether the client has sent something that has not been read yet. */
    boolean pending() throws IOException {
        return in.available() > 0;
    }

    void setTimeout(int millis) throws IOException {
        socket.setSoTimeout(millis);
    }

    void write(String s) throws IOException {
        out.write(s.getBytes(StandardCharsets.UTF_8));
    }

    void write(byte[] b) throws IOException {
        out.write(b);
    }

    /** Writes a line and a CRLF, and sends what is waiting. */
    void line(String s) throws IOException {
        write(s);
        out.write('\r');
        out.write('\n');
        out.flush();
    }

    void flush() throws IOException {
        out.flush();
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }
}

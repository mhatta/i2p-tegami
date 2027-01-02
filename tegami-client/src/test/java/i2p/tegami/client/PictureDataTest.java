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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;

/** The pictures, of 32 by 20 points, were taken in Tokyo by a "Phone X" of "ACME", in 2027. */
class PictureDataTest {
    private static byte[] file(String name) throws IOException {
        try (InputStream in = PictureDataTest.class.getResourceAsStream("/pictures/" + name)) {
            return in.readAllBytes();
        }
    }

    private static boolean has(byte[] d, String words) {
        return new String(d, StandardCharsets.ISO_8859_1).contains(words);
    }

    @Test
    void whatAPictureSaysIsFoundAndTakenOut() throws Exception {
        for (String name : List.of("gps.jpg", "rot6.jpg", "gps.png", "rot.png", "gps.webp", "rot.webp", "gps.heic", "motion.heic", "gps.avif")) {
            byte[] d = file(name);
            assertEquals(new PictureData.Found(true, true, true), PictureData.look(d), name);
            byte[] c = PictureData.clean(d);
            assertFalse(PictureData.look(c).any(), name);
            assertTrue(has(d, "ACME"), name);
            for (String s : List.of("ACME", "Phone X", "2027", "GPSLat", "\u00A9xyz")) {
                assertFalse(has(c, s), name + " " + s);
            }
            assertSame(c, PictureData.clean(c), name);
        }
    }

    /** Not a point changes, and programs that can read the picture still do. */
    @Test
    void thePictureStaysAsItIs() throws Exception {
        for (String name : List.of("gps.jpg", "rot6.jpg", "trail.jpg", "gps.png", "rot.png")) {
            BufferedImage a = ImageIO.read(new ByteArrayInputStream(file(name)));
            BufferedImage b = ImageIO.read(new ByteArrayInputStream(PictureData.clean(file(name))));
            assertEquals(32, b.getWidth());
            assertArrayEquals(a.getRGB(0, 0, 32, 20, null, 0, 32), b.getRGB(0, 0, 32, 20, null, 0, 32), name);
        }
        // where things are found by their position, nothing moves
        for (String name : List.of("gps.heic", "motion.heic", "gps.avif")) {
            assertEquals(file(name).length, PictureData.clean(file(name)).length, name);
        }
    }

    /** A picture that was turned only by a note in it must not lie on its side then. */
    @Test
    void whichWayIsUpStays() throws Exception {
        byte[] tag = {0x12, 1, 3, 0, 1, 0, 0, 0};
        for (String[] x : new String[][] {{"rot6.jpg", "6"}, {"rot.png", "8"}, {"rot.webp", "3"}}) {
            byte[] c = PictureData.clean(file(x[0]));
            int at = new String(c, StandardCharsets.ISO_8859_1).indexOf(new String(tag, StandardCharsets.ISO_8859_1));
            assertTrue(at > 0, x[0]);
            assertEquals(Integer.parseInt(x[1]), c[at + tag.length], x[0]);
        }
    }

    @Test
    void whatIsBehindThePictureGoesToo() throws Exception {
        byte[] d = file("trail.jpg");
        assertTrue(PictureData.look(d).location(), "the video of a moving picture");
        assertArrayEquals(file("plain.jpg"), PictureData.clean(d));
    }

    @Test
    void whatCannotBeTakenOutIsSaid() throws Exception {
        byte[] video = file("gps.mp4");
        assertEquals(new PictureData.Found(true, false, false), PictureData.look(video));
        assertSame(video, PictureData.clean(video));
        byte[] broken = Arrays.copyOf(file("gps.jpg"), 1_250);
        assertEquals(new PictureData.Found(true, true, false), PictureData.look(broken));
        assertSame(broken, PictureData.clean(broken));
    }

    @Test
    void otherFilesAreLeftAlone() throws Exception {
        for (byte[] d : List.of(file("plain.jpg"), new byte[0], new byte[] {(byte) 0xFF}, "GPSLatitude".getBytes(StandardCharsets.US_ASCII),
                "%PDF-1.7 GPSLatitude".getBytes(StandardCharsets.US_ASCII))) {
            assertFalse(PictureData.look(d).any());
            assertSame(d, PictureData.clean(d));
        }
        Mime.Attachment a = new Mime.Attachment("a.jpg", "image/jpeg", file("plain.jpg"));
        assertSame(a, PictureData.clean(a));
        Mime.Attachment b = new Mime.Attachment("b.jpg", "image/jpeg", file("gps.jpg"));
        assertNotSame(b, PictureData.clean(b));
        assertEquals("b.jpg", PictureData.clean(b).name());
    }

    /** Whatever somebody passes on, it neither fails nor takes long. */
    @Test
    void brokenFilesDoNoHarm() throws Exception {
        Random r = new Random(7);
        for (String name : List.of("gps.jpg", "gps.png", "gps.webp", "gps.heic", "gps.avif", "gps.mp4")) {
            byte[] d = file(name);
            for (int i = 0; i < 3_000; i++) {
                byte[] x = r.nextInt(4) == 0 ? Arrays.copyOf(d, r.nextInt(d.length)) : d.clone();
                for (int k = r.nextInt(6); k > 0 && x.length > 0; k--) {
                    x[r.nextInt(Math.min(x.length, 600))] = (byte) r.nextInt(256);
                }
                PictureData.Found f = PictureData.look(x);
                byte[] c = PictureData.clean(x);
                assertTrue(f.removable() || c == x, name);
            }
        }
    }
}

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

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;

/**
 * What a picture says besides what it shows: where and when it was taken,
 * with which camera, by whom. {@link #look} finds it, and {@link #clean} takes
 * it out without touching the picture itself, so nothing is compressed anew.
 *
 * <p>Goes by the content, not by the name. JPEG, PNG and WebP keep only the
 * parts that are known to be needed to show them, and which way is up. In HEIC
 * and AVIF, where everything is found by its position, the information is
 * overwritten. In videos and raw pictures only the place is looked for, and cannot be taken
 * out. Of other files, such as documents, nothing is known here.
 */
public final class PictureData {
    /**
     * @param location whether the file says where it was taken
     * @param other whether it says something else, or has parts that are not known here
     * @param removable whether {@link #clean} takes all of it out
     */
    public record Found(boolean location, boolean other, boolean removable) {
        public boolean any() {
            return location || other;
        }
    }

    private static final Found NOTHING = new Found(false, false, true);

    private boolean location;
    private boolean other;
    private int orientation = 1;

    private PictureData() {
    }

    public static Found look(byte[] data) {
        PictureData p = new PictureData();
        byte[] cleaned = p.read(data);
        return p.location || p.other ? new Found(p.location, p.other, cleaned != null) : NOTHING;
    }

    /** {@code data} without the information; the same array if there is none, or it cannot be taken out. */
    public static byte[] clean(byte[] data) {
        PictureData p = new PictureData();
        byte[] cleaned = p.read(data);
        return cleaned != null && (p.location || p.other) ? cleaned : data;
    }

    /** As {@link #clean(byte[])}, for an attachment. */
    public static Mime.Attachment clean(Mime.Attachment a) {
        byte[] data = clean(a.data());
        return data == a.data() ? a : new Mime.Attachment(a.name(), a.type(), data);
    }

    /** Finds what there is; returns the file without it, or {@code null} if that cannot be made. */
    private byte[] read(byte[] d) {
        try {
            if (starts(d, 0, "\u00FF\u00D8\u00FF")) {
                return jpeg(d);
            } else if (starts(d, 0, "\u0089PNG\r\n\u001A\n")) {
                return png(d);
            } else if (starts(d, 0, "RIFF") && starts(d, 8, "WEBP")) {
                return webp(d);
            } else if (starts(d, 4, "ftyp")) {
                return boxes(d);
            } else if (starts(d, 0, "II*\0") || starts(d, 0, "MM\0*")) {
                tiff(d, 0, d.length); // also most raw pictures
                other = true;
                return null;
            }
            return d;
        } catch (RuntimeException e) {
            other = true; // broken, or not as it is known here: it may say anything
            return null;
        }
    }

    // ---- JPEG

    private byte[] jpeg(byte[] d) {
        ByteArrayOutputStream segments = new ByteArrayOutputStream(d.length);
        int i = 2;
        while (i < d.length) {
            if (d[i] != (byte) 0xFF) {
                throw new IllegalArgumentException("no marker");
            }
            int m = d[i + 1] & 0xFF;
            if (m == 0xFF) { // filling
                i++;
                continue;
            }
            if (m == 0xD9) {
                segments.write(d, i, 2);
                i += 2;
                break;
            }
            int end = i + 2 + u16(d, i + 2);
            if (end > d.length || end < i + 4) {
                throw new IllegalArgumentException("a segment that is too long");
            }
            if (m == 0xDA) {
                end = scanEnd(d, end);
            }
            if (keep(d, m, i + 4, end)) {
                segments.write(d, i, end - i);
            }
            i = end;
        }
        for (int j = i; j < d.length && !other; j++) {
            other = d[j] != 0; // a second picture, or a video
        }
        placeIn(d, i, d.length);
        byte[] s = segments.toByteArray();
        ByteArrayOutputStream out = new ByteArrayOutputStream(s.length + 64);
        out.write(d, 0, 2);
        int first = 0;
        if (s.length > 4 && s[0] == (byte) 0xFF && s[1] == (byte) 0xE0) {
            first = 2 + u16(s, 2);
            out.write(s, 0, first);
        }
        if (orientation != 1) {
            byte[] exif = exif();
            int n = 2 + 6 + exif.length;
            write(out, new byte[] {(byte) 0xFF, (byte) 0xE1, (byte) (n >> 8), (byte) n, 'E', 'x', 'i', 'f', 0, 0});
            write(out, exif);
        }
        out.write(s, first, s.length - first);
        return out.toByteArray();
    }

    /** Whether a segment is needed to show the picture; if not, sees what it says. */
    private boolean keep(byte[] d, int m, int from, int end) {
        if (m == 0xE0) {
            if (starts(d, from, "JFIF\0")) {
                return true;
            }
            other = true; // JFXX has a small picture
            return false;
        }
        if (m == 0xE1 && starts(d, from, "Exif\0")) {
            tiff(d, from + 6, end);
            return false;
        }
        if (m == 0xE2 && starts(d, from, "ICC_PROFILE\0") || m == 0xEE && starts(d, from, "Adobe")) {
            return true;
        }
        if (m >= 0xE1 && m <= 0xEF || m == 0xFE) {
            other = true;
            placeIn(d, from, end);
            return false;
        }
        return true;
    }

    /** Where the marker after the compressed data is. */
    private static int scanEnd(byte[] d, int i) {
        while (i + 1 < d.length) {
            int next = d[i + 1] & 0xFF;
            if (d[i] == (byte) 0xFF && next != 0 && next != 0xFF && !(next >= 0xD0 && next <= 0xD7)) {
                return i;
            }
            i++;
        }
        return d.length;
    }

    // ---- PNG

    private static final Set<String> PNG = Set.of("IHDR", "PLTE", "IDAT", "IEND", "tRNS", "gAMA", "cHRM", "sRGB", "iCCP", "cICP",
            "mDCV", "cLLI", "sBIT", "bKGD", "pHYs", "hIST", "sPLT", "acTL", "fcTL", "fdAT");

    private byte[] png(byte[] d) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(d.length);
        out.write(d, 0, 8);
        int header = 0;
        int i = 8;
        boolean ended = false;
        while (i < d.length && !ended) {
            int end = Math.addExact(i + 12, size32(d, i));
            if (end > d.length) {
                throw new IllegalArgumentException("a chunk that is too long");
            }
            String type = latin(d, i + 4, i + 8);
            if (PNG.contains(type)) {
                out.write(d, i, end - i);
                header = header == 0 ? out.size() : header;
            } else if (type.equals("eXIf")) {
                tiff(d, i + 8, end - 4);
            } else {
                other = true;
                placeIn(d, i + 8, end - 4);
            }
            ended = type.equals("IEND");
            i = end;
        }
        if (i < d.length) {
            other = true;
            placeIn(d, i, d.length);
        }
        if (orientation == 1) {
            return out.toByteArray();
        }
        byte[] body = concat("eXIf".getBytes(StandardCharsets.US_ASCII), exif());
        CRC32 crc = new CRC32();
        crc.update(body, 0, body.length);
        byte[] s = out.toByteArray();
        return concat(Arrays.copyOf(s, header), be32(body.length - 4), body, be32((int) crc.getValue()),
                Arrays.copyOfRange(s, header, s.length));
    }

    // ---- WebP

    private byte[] webp(byte[] d) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(d.length);
        int whole = Math.addExact(8, le32(d, 4));
        if (whole > d.length) {
            throw new IllegalArgumentException("cut off");
        }
        int flags = -1;
        int i = 12;
        while (i + 8 <= whole) {
            int n = le32(d, i + 4);
            int end = Math.addExact(i + 8, n);
            if (n < 0 || end > whole) {
                throw new IllegalArgumentException("a chunk that is too long");
            }
            String type = latin(d, i, i + 4);
            switch (type) {
                case "VP8 ", "VP8L", "ALPH", "ANIM", "ANMF", "ICCP" -> out.write(d, i, end - i);
                case "VP8X" -> {
                    flags = out.size() + 8;
                    out.write(d, i, end - i);
                }
                case "EXIF" -> {
                    tiff(d, starts(d, i + 8, "Exif\0\0") ? i + 14 : i + 8, end);
                    i = end + (n & 1);
                    continue;
                }
                default -> {
                    other = true;
                    placeIn(d, i + 8, end);
                    i = end + (n & 1);
                    continue;
                }
            }
            if ((n & 1) != 0) {
                out.write(0);
            }
            i = end + (n & 1);
        }
        if (whole < d.length) {
            other = true;
            placeIn(d, whole, d.length);
        }
        if (orientation != 1 && flags >= 0) {
            byte[] exif = exif();
            write(out, "EXIF".getBytes(StandardCharsets.US_ASCII));
            write(out, le32(exif.length));
            write(out, exif);
        }
        byte[] s = out.toByteArray();
        if (flags >= 0) {
            s[flags] = (byte) (s[flags] & ~0x0C | (orientation != 1 ? 0x08 : 0)); // has Exif, has XMP
        }
        return concat("RIFF".getBytes(StandardCharsets.US_ASCII), le32(s.length + 4), "WEBP".getBytes(StandardCharsets.US_ASCII), s);
    }

    // ---- HEIC, AVIF and videos (ISO 14496-12 and 23008-12)

    private record Box(String type, int from, int start, int end) {
    }

    private static List<Box> in(byte[] d, int from, int end) {
        List<Box> all = new ArrayList<>();
        int i = from;
        while (i + 8 <= end) {
            long n = u32(d, i);
            int head = 8;
            if (n == 1) {
                n = u32(d, i + 8) << 32 | u32(d, i + 12);
                head = 16;
            } else if (n == 0) {
                n = end - i;
            }
            if (n < head || n > end - i) {
                throw new IllegalArgumentException("a box that is too long");
            }
            all.add(new Box(latin(d, i + 4, i + 8), i, i + head, (int) (i + n)));
            i += (int) n;
        }
        return all;
    }

    private static final Set<String> PICTURES = Set.of("heic", "heix", "heim", "heis", "hevc", "hevx", "mif1", "mif2", "msf1", "avif",
            "avis", "miaf", "MiHB", "MiHE", "MA1B", "MA1A", "1pic");
    private static final Set<String> KNOWN = Set.of("ftyp", "meta", "mdat", "free", "skip", "wide");

    private byte[] boxes(byte[] d) {
        Box f = in(d, 0, Math.min(d.length, size32(d, 0))).get(0);
        boolean picture = PICTURES.contains(latin(d, f.start(), f.start() + 4));
        for (int i = f.start() + 8; i + 4 <= f.end() && !picture; i += 4) {
            picture = PICTURES.contains(latin(d, i, i + 4));
        }
        if (!picture) {
            for (Box b : in(d, 0, d.length)) {
                if (b.type().equals("moov")) {
                    placeIn(d, b.start(), b.end());
                }
            }
            return location ? null : d;
        }
        byte[] out = d.clone();
        boolean sure = true;
        for (Box b : in(d, 0, d.length)) {
            if (b.type().equals("meta")) {
                sure &= items(d, out, b);
            } else if (b.type().equals("moov")) { // a row of pictures; what it says stays
                boolean before = location;
                location = false;
                placeIn(d, b.start(), b.end());
                sure &= !location;
                location |= before;
            } else if (!KNOWN.contains(b.type())) { // such as the video of a moving picture
                other = true;
                placeIn(d, b.start(), b.end());
                out[b.from() + 4] = 'f';
                out[b.from() + 5] = 'r';
                out[b.from() + 6] = 'e';
                out[b.from() + 7] = 'e';
                Arrays.fill(out, b.start(), b.end(), (byte) 0);
            }
        }
        return sure ? out : null;
    }

    /** Overwrites the items of a picture that say something about it; whether that worked. */
    private boolean items(byte[] d, byte[] out, Box meta) {
        Map<Long, String> kinds = new HashMap<>();
        int data = -1;
        Box places = null;
        for (Box b : in(d, meta.start() + 4, meta.end())) {
            switch (b.type()) {
                case "iinf" -> {
                    for (Box e : in(d, b.start() + (d[b.start()] == 0 ? 6 : 8), b.end())) {
                        int v = d[e.start()];
                        int at = e.start() + 4 + (v == 2 ? 2 : 4);
                        if (v < 2) {
                            return false; // from before there were such pictures
                        }
                        String type = latin(d, at + 2, at + 6);
                        if (type.equals("Exif") || type.equals("mime") || type.equals("uri ")) {
                            kinds.put(v == 2 ? u16(d, e.start() + 4) : u32(d, e.start() + 4), type);
                        }
                    }
                }
                case "iloc" -> places = b;
                case "idat" -> data = b.start();
                default -> {
                }
            }
        }
        if (kinds.isEmpty()) {
            return true;
        }
        if (places == null) {
            throw new IllegalArgumentException("items, and nobody says where");
        }
        int v = d[places.start()];
        int i = places.start() + 4;
        int offset = d[i] >> 4 & 15;
        int length = d[i] & 15;
        int base = d[i + 1] >> 4 & 15;
        int index = v == 0 ? 0 : d[i + 1] & 15;
        i += 2;
        long count = v < 2 ? u16(d, i) : u32(d, i);
        i += v < 2 ? 2 : 4;
        boolean sure = true;
        for (long n = 0; n < count; n++) {
            long id = v < 2 ? u16(d, i) : u32(d, i);
            i += v < 2 ? 2 : 4;
            int method = 0;
            if (v > 0) {
                method = u16(d, i) & 15;
                i += 2;
            }
            boolean elsewhere = u16(d, i) != 0;
            i += 2;
            long from = number(d, i, base);
            i += base;
            int extents = u16(d, i);
            i += 2;
            String kind = kinds.remove(id);
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            List<int[]> parts = new ArrayList<>();
            for (int x = 0; x < extents; x++) {
                i += index;
                long o = from + number(d, i, offset) + (method == 1 ? data : 0);
                i += offset;
                long l = number(d, i, length);
                i += length;
                if (kind == null) {
                    continue;
                }
                if (method > 1 || method == 1 && data < 0 || elsewhere || l == 0 || o < 0 || l > d.length || o + l > d.length) {
                    sure = false;
                    other = true;
                    continue;
                }
                all.write(d, (int) o, (int) l);
                parts.add(new int[] {(int) o, (int) l});
            }
            if (kind != null) {
                says(kind, all.toByteArray());
                blank(kind, out, parts);
            }
        }
        if (!kinds.isEmpty()) {
            other = true;
            return false;
        }
        return sure;
    }

    private void says(String kind, byte[] item) {
        boolean blank = true;
        for (byte b : item) {
            blank &= b == ' ' || b == 0;
        }
        if (kind.equals("Exif") && item.length >= 4) {
            tiff(item, Math.addExact(4, size32(item, 0)), item.length);
        } else if (!blank) {
            other = true;
            placeIn(item, 0, item.length);
        }
    }

    /** No Exif tag at all; which way is up is not said there in these pictures. */
    private static void blank(String kind, byte[] out, List<int[]> parts) {
        for (int[] p : parts) {
            Arrays.fill(out, p[0], p[0] + p[1], (byte) (kind.equals("Exif") ? 0 : ' '));
        }
        byte[] none = {0, 0, 0, 0, 'I', 'I', '*', 0, 8, 0, 0, 0, 0, 0, 0, 0, 0, 0};
        if (kind.equals("Exif") && !parts.isEmpty() && parts.get(0)[1] >= none.length) {
            System.arraycopy(none, 0, out, parts.get(0)[0], none.length);
        }
    }

    // ---- what the information says

    /** Tags of the picture itself: which way is up, and how large it is printed. */
    private static final Set<Integer> HARMLESS = Set.of(0x0112, 0x011A, 0x011B, 0x0128, 0x0213);
    private static final int GPS = 0x8825;

    /** Exif is a TIFF file without a picture. */
    private void tiff(byte[] d, int from, int end) {
        boolean little = starts(d, from, "II");
        if (!little && !starts(d, from, "MM")) {
            other = true;
            return;
        }
        long at = from + n32(d, from + 4, little);
        if (at + 2 > end) {
            other = true;
            return;
        }
        int n = n16(d, (int) at, little);
        for (int k = 0; k < n; k++) {
            int e = (int) at + 2 + 12 * k;
            if (e + 12 > end) {
                other = true;
                return;
            }
            int tag = n16(d, e, little);
            if (tag == 0x0112) {
                int o = n16(d, e + 8, little);
                orientation = o >= 1 && o <= 8 ? o : 1;
            } else if (!HARMLESS.contains(tag)) {
                other = true;
            }
            if (tag == GPS) {
                place(d, from, end, from + n32(d, e + 8, little), little);
            }
        }
        int next = (int) at + 2 + 12 * n;
        if (next + 4 <= end && n32(d, next, little) != 0) {
            other = true; // a small picture, which may show what was cut off the large one
        }
    }

    private void place(byte[] d, int from, int end, long at, boolean little) {
        if (at + 2 > end) {
            return;
        }
        int n = n16(d, (int) at, little);
        for (int k = 0; k < n && at + 2 + 12L * (k + 1) <= end; k++) {
            int tag = n16(d, (int) at + 2 + 12 * k, little);
            // latitude and longitude, of the camera and of what it was pointed at; names of a place
            location |= tag == 2 || tag == 4 || tag == 20 || tag == 22 || tag == 28;
        }
    }

    /** Words that go before a place, in XMP, IPTC in XMP, and in videos. */
    private static final List<byte[]> PLACES = latin("GPSLatitude", "GPSLongitude", "photoshop:City", "Iptc4xmpCore:Location",
            "LocationCreated", "LocationShown", "\u00A9xyz", "location.ISO6709", "loci\0\0\0\0");

    private static List<byte[]> latin(String... words) {
        List<byte[]> out = new ArrayList<>();
        for (String w : words) {
            out.add(w.getBytes(StandardCharsets.ISO_8859_1));
        }
        return out;
    }

    private void placeIn(byte[] d, int from, int end) {
        for (byte[] w : PLACES) {
            for (int i = from; i + w.length <= end && !location; i++) {
                location = d[i] == w[0] && matches(d, i, w);
            }
        }
    }

    /** Exif with nothing but which way is up. */
    private byte[] exif() {
        return new byte[] {'I', 'I', '*', 0, 8, 0, 0, 0, 1, 0, 0x12, 1, 3, 0, 1, 0, 0, 0, (byte) orientation, 0, 0, 0, 0, 0, 0, 0};
    }

    // ---- bytes

    private static boolean matches(byte[] d, int at, byte[] with) {
        for (int i = 0; i < with.length; i++) {
            if (d[at + i] != with[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean starts(byte[] d, int at, String with) {
        return at >= 0 && d.length - at >= with.length() && matches(d, at, with.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static String latin(byte[] d, int from, int end) {
        return new String(d, from, end - from, StandardCharsets.ISO_8859_1);
    }

    private static int u16(byte[] d, int i) {
        return (d[i] & 0xFF) << 8 | d[i + 1] & 0xFF;
    }

    private static long u32(byte[] d, int i) {
        return (long) u16(d, i) << 16 | u16(d, i + 2);
    }

    private static int size32(byte[] d, int i) {
        return Math.toIntExact(u32(d, i));
    }

    private static long number(byte[] d, int i, int bytes) {
        return bytes == 0 ? 0 : bytes == 4 ? u32(d, i) : bytes == 8 ? u32(d, i) << 32 | u32(d, i + 4) : bad();
    }

    private static long bad() {
        throw new IllegalArgumentException("no such size");
    }

    private static int le32(byte[] d, int i) {
        return Math.toIntExact(n32(d, i, true));
    }

    private static int n16(byte[] d, int i, boolean little) {
        return little ? (d[i + 1] & 0xFF) << 8 | d[i] & 0xFF : u16(d, i);
    }

    private static long n32(byte[] d, int i, boolean little) {
        return little ? (long) n16(d, i + 2, true) << 16 | n16(d, i, true) : u32(d, i);
    }

    private static byte[] be32(int n) {
        return new byte[] {(byte) (n >> 24), (byte) (n >> 16), (byte) (n >> 8), (byte) n};
    }

    private static byte[] le32(int n) {
        return new byte[] {(byte) n, (byte) (n >> 8), (byte) (n >> 16), (byte) (n >> 24)};
    }

    private static void write(ByteArrayOutputStream out, byte[] b) {
        out.write(b, 0, b.length); // writeBytes came to Android late
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) {
            out.write(p, 0, p.length);
        }
        return out.toByteArray();
    }
}

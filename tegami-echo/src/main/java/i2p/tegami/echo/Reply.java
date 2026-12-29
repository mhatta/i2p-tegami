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

package i2p.tegami.echo;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Locale;

import i2p.tegami.client.Mime;
import i2p.tegami.core.ReceivedMessage;

/** What an answer says, in English and in Japanese. */
final class Reply {
    /** The first line of every answer: mail that begins with it comes from another echo. */
    static final String FIRST_LINE = "This is an automatic answer from a test address of Tegami.";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'", Locale.ROOT);
    private static final int MAX_LISTED = 20;
    private static final int MAX_NAME = 100;
    private static final int MAX_SUBJECT = 150;
    private static final String GUIDE = "https://github.com/mhatta/i2p-tegami/blob/main/docs/getting-started.md";
    private static final String ISSUES = "https://github.com/mhatta/i2p-tegami/issues";

    private Reply() {
    }

    /** Whether a mail is itself such an answer: two echoes would write to each other until the limit stops them. */
    static boolean isOne(Mime.Parsed mail) {
        return mail.text() != null && mail.text().startsWith(FIRST_LINE);
    }

    static String subject(Mime.Parsed mail) {
        String s = clean(mail.subject() == null ? "" : mail.subject(), MAX_SUBJECT);
        return s.regionMatches(true, 0, "Re:", 0, 3) ? s : ("Re: " + s).strip();
    }

    static String text(EchoConfig c, ReceivedMessage received, Mime.Parsed mail) {
        String when = TIME.format(Instant.ofEpochMilli(received.received()).atOffset(ZoneOffset.UTC));
        String written = written(mail.date());
        String size = String.format(Locale.ROOT, "%,d", received.message().length);
        StringBuilder attachments = new StringBuilder();
        for (Mime.AttachmentInfo a : mail.attachments()) {
            if (a.index() == MAX_LISTED) {
                attachments.append("  ... (").append(mail.attachments().size() - MAX_LISTED).append(" more)\n");
                break;
            }
            byte[] data = Mime.attachment(received.message(), a.index());
            attachments.append("  - ").append(clean(a.name() == null ? "?" : a.name(), MAX_NAME)).append(", ")
                    .append(String.format(Locale.ROOT, "%,d", data.length)).append(" bytes\n    SHA-256: ")
                    .append(sha256(data)).append('\n');
        }
        StringBuilder t = new StringBuilder(FIRST_LINE).append("\n\n")
                .append("Your mail has arrived. That you can read this shows that mail reaches you, too.\n\n");
        if (written != null) {
            t.append("  Written:  ").append(written).append(" (as your mail says)\n");
        }
        t.append("  Received: ").append(when).append("\n  Size:     ").append(size).append(" bytes\n");
        if (attachments.length() > 0) {
            t.append("  Attachments:\n").append(attachments);
        }
        t.append("\nThis address is run by ").append(c.operator()).append(". No person reads what comes in, and it is deleted ")
                .append("once this answer has gone out. But the operator could read it: send nothing here that matters. ")
                .append("At most ").append(c.perAddress()).append(" mails from one address are answered in 24 hours.\n\n")
                .append("What next? Give your address to somebody you know, and send them this guide:\n").append(GUIDE)
                .append("\nDid something go wrong? Please tell us:\n").append(ISSUES).append("\n\n");
        t.append("----\n\nTegami の試験用アドレスからの自動返信です。\n\n")
                .append("メールは届きました。これが読めていれば、あなたへのメールも届いています。\n\n");
        if (written != null) {
            t.append("  書かれた日時：").append(written).append("（メールの記載）\n");
        }
        t.append("  届いた日時：").append(when).append("\n  大きさ：").append(size).append(" バイト\n");
        if (attachments.length() > 0) {
            t.append("  添付ファイル：").append(mail.attachments().size()).append(" 個（詳細は上の英文にあります）\n");
        }
        t.append("\nこのアドレスの運営者は ").append(c.operator())
                .append(" です。届いたメールを人が読むことはなく、この返信を送り終えたら削除します。")
                .append("ただし、運営者が読もうと思えば読めるので、大事なことは書かないでください。")
                .append("返信するのは、1 つのアドレスにつき 24 時間に ").append(c.perAddress()).append(" 通までです。\n\n")
                .append("次は、知り合いに自分のアドレスを知らせてみてください。使い方の案内（英語）：\n").append(GUIDE)
                .append("\nおかしなところがあれば、知らせてください：\n").append(ISSUES).append('\n');
        return t.toString();
    }

    /** The date in the mail, if it is one. The sender chose it, so it is shown in our form. */
    private static String written(String date) {
        if (date == null) {
            return null;
        }
        try {
            return TIME.format(ZonedDateTime.parse(date.strip(), DateTimeFormatter.RFC_1123_DATE_TIME)
                    .withZoneSameInstant(ZoneOffset.UTC));
        } catch (DateTimeException e) {
            return null;
        }
    }

    /** On one line, and without what could turn the text around. */
    private static String clean(String s, int most) {
        StringBuilder b = new StringBuilder();
        s.codePoints().limit(most).map(c -> switch (Character.getType(c)) {
            case Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR,
                    Character.SURROGATE -> ' ';
            default -> c;
        }).forEach(b::appendCodePoint);
        return b.toString().strip();
    }

    private static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every Java has it
        }
    }
}

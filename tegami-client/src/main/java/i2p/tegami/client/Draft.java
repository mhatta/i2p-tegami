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
 * A mail that is being written, as {@link TegamiClient#saveDraft} keeps it in
 * the encrypted store. Attachments are not kept.
 *
 * @param id its name in the store, or {@code null} for one that is not there yet
 * @param saved when it was last saved, in milliseconds
 * @param from the identity's address, or {@code null} for anonymous mail
 * @param to what stands under To, as it was typed, as {@code cc} and {@code bcc}
 * @param answers the message it answers, or {@code null}
 */
public record Draft(String id, long saved, String from, boolean signed, String to, String cc, String bcc,
        String subject, String text, TegamiClient.Answered answers) {
}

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

package i2p.tegami.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import i2p.tegami.android.MainViewModel
import i2p.tegami.android.Place
import i2p.tegami.android.Problem
import i2p.tegami.android.R
import i2p.tegami.client.ClientException.Reason

/** The screen that the state of the store asks for, and within the open store the place the user went to. */
@Composable
fun App(model: MainViewModel) {
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(model, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { model.watch() }
    }
    Surface(Modifier.fillMaxSize()) {
        val s = model.status
        when {
            s == null -> Waiting()
            !s.initialized && !model.routerDone -> RouterScreen(model, s)
            !s.initialized -> {
                BackHandler { model.backToRouter() }
                PasswordScreen(model)
            }
            !s.unlocked -> UnlockScreen(model, s)
            model.identities == null -> model.problem?.let { Page { ProblemText(it) } } ?: Waiting()
            model.identities.orEmpty().isEmpty() && model.place != Place.Recover && model.place != Place.ScanCopy ->
                NewIdentityScreen(model, back = null)
            else -> {
                BackHandler(enabled = model.canGoBack) { model.back() }
                when (val at = model.place) {
                    Place.Inbox -> InboxScreen(model, s)
                    is Place.Message -> MessageScreen(model)
                    is Place.Attached -> AttachmentScreen(model, at.index)
                    Place.Compose -> ComposeScreen(model)
                    Place.Sent -> SentScreen(model)
                    is Place.SentMessage -> SentMessageScreen(model, at.id)
                    Place.Contacts -> ContactsScreen(model)
                    is Place.Contact -> ContactScreen(model, at)
                    Place.Settings -> SettingsScreen(model, s)
                    Place.Privacy -> PrivacyScreen(model, s)
                    Place.Blocked -> BlockedScreen(model)
                    Place.Unwanted -> UnwantedScreen(model)
                    Place.Backup -> BackupScreen(model, s)
                    Place.Trash -> TrashScreen(model)
                    Place.Address -> AddressScreen(model)
                    Place.NewIdentity -> NewIdentityScreen(model, back = { model.back() })
                    Place.RenameAddress -> RenameAddressScreen(model)
                    Place.DeleteAddress -> DeleteAddressScreen(model, s)
                    Place.Reserve -> ReserveScreen(model, s)
                    Place.ScanCopy -> ScanCopyScreen(model)
                    Place.Replace -> ReplaceScreen(model, s)
                    is Place.Tell -> TellScreen(model, at.people)
                    Place.Recover -> RecoverScreen(model)
                    Place.Password -> ChangePasswordScreen(model, s)
                    Place.Licences -> LicencesScreen(model)
                    is Place.Scan -> ScanScreen(model)
                }
                model.waitingDraft?.let { WaitingDraftDialog(model) }
            }
        }
    }
}

@Composable
fun Waiting() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

/** What went wrong, in the user's language. */
@Composable
fun text(p: Problem): String = when (p) {
    is Problem.KeyFailed -> stringResource(R.string.unlock_key_failed, "Android Keystore")
    is Problem.AttachmentsTooLarge -> stringResource(R.string.error_attachments)
    is Problem.AnonymousTooLarge -> stringResource(R.string.error_large_anonymous, p.kib)
    is Problem.Failed -> stringResource(R.string.error_other, p.message)
    is Problem.Refused -> when (p.reason) {
        Reason.PASSWORD_TOO_SHORT -> stringResource(R.string.error_password_short)
        Reason.WRONG_PASSWORD -> stringResource(R.string.error_password_wrong)
        Reason.TOO_MANY_ATTEMPTS -> pluralStringResource(R.plurals.error_wait, p.detail.toInt(), p.detail.toInt())
        Reason.NOT_CONNECTED -> stringResource(R.string.error_not_connected)
        Reason.BUSY -> stringResource(R.string.error_busy)
        Reason.BAD_ADDRESS -> stringResource(R.string.error_address)
        Reason.OLD_ADDRESS -> stringResource(R.string.error_old_address)
        Reason.COPY_IS_SECRET -> stringResource(R.string.error_copy_secret)
        Reason.BAD_COPY -> stringResource(R.string.error_copy_bad)
        Reason.OTHER_COPY -> stringResource(R.string.error_copy_other)
        Reason.NO_RESERVE_KEY -> stringResource(R.string.error_no_reserve)
        Reason.ADDRESS_HERE -> stringResource(R.string.error_address_here)
        Reason.TOO_MANY_RECIPIENTS -> stringResource(R.string.error_recipients, p.detail)
        Reason.TOO_LARGE -> stringResource(R.string.error_large, p.detail)
        Reason.TOO_LARGE_FIRST_MAIL -> stringResource(R.string.error_large_first, p.detail)
        Reason.CONTENT_NOT_KEPT -> stringResource(R.string.error_not_kept)
        Reason.BAD_BACKUP -> stringResource(R.string.error_backup)
        Reason.NEWER_BACKUP -> stringResource(R.string.error_backup_newer)
        Reason.MOVED_AWAY -> stringResource(R.string.error_moved)
        Reason.NO_SUCH_MESSAGE -> stringResource(R.string.error_no_message)
        else -> stringResource(R.string.error_other, p.reason.name)
    }
}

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

package i2p.tegami.android

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import i2p.tegami.client.ClientException
import i2p.tegami.client.ContactEntry
import i2p.tegami.client.MessageSummary
import i2p.tegami.client.Mime
import i2p.tegami.client.Status
import i2p.tegami.client.TegamiClient
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One of the user's addresses. */
data class Mine(val name: String, val address: String, val published: Boolean) {
    val mailAddress: String get() = "$address@tegami"
}

/** A mail as the inbox and the mail screen show it. */
data class Mail(val summary: MessageSummary, val sender: Sender)

/** An opened mail. */
class OpenMail(val mail: Mail, val text: String, val attachments: List<Mime.AttachmentInfo>)

/** Something to tell the user that went wrong. */
sealed interface Problem {
    data class Refused(val reason: ClientException.Reason, val detail: Long) : Problem
    data class Failed(val message: String) : Problem
    data object KeyFailed : Problem
}

/** Where the user went from the inbox. */
sealed interface Place {
    data object Inbox : Place
    data class Message(val id: String) : Place
    data object Address : Place
    data object NewIdentity : Place
}

/**
 * What the screens show, and what they do. All calls to the client run on
 * [io]; it answers slowly while it derives a key or reads the store.
 */
class MainViewModel(
    host: () -> ClientHost,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val host by lazy(host)
    private val client: TegamiClient get() = this.host.client

    /** Null until the client was asked for the first time. */
    var status by mutableStateOf<Status?>(null)
        private set
    var routerDone by mutableStateOf(false)
        private set
    var routerAddress by mutableStateOf(ClientHost.DEFAULT_ROUTER)
        private set
    var place by mutableStateOf<Place>(Place.Inbox)
        private set

    /** Null until they were read. */
    var identities by mutableStateOf<List<Mine>?>(null)
        private set

    /** The address whose inbox is shown. */
    var current by mutableStateOf<String?>(null)
        private set
    var mails by mutableStateOf<List<Mail>?>(null)
        private set
    var open by mutableStateOf<OpenMail?>(null)
        private set
    var working by mutableStateOf(false)
        private set
    var problem by mutableStateOf<Problem?>(null)

    val currentIdentity: Mine? get() = identities?.find { it.address == current }

    /** Keeps the state fresh for as long as a screen is shown. */
    suspend fun watch() {
        while (viewModelScope.isActive) {
            refresh()
            delay(REFRESH_MS)
        }
    }

    suspend fun refresh() {
        val s = withContext(io) {
            routerDone = host.routerDone
            routerAddress = host.routerAddress
            var s = client.status()
            if (s.initialized && !s.password && !s.unlocked && problem != Problem.KeyFailed) {
                try {
                    client.unlockWithKey(host.deviceKey::read)
                    s = client.status()
                } catch (e: IOException) {
                    problem = Problem.KeyFailed
                }
            }
            s
        }
        if (!s.unlocked) {
            forget()
        }
        status = s
        if (s.unlocked) {
            reload()
        }
    }

    /** What was read from the store leaves the memory with the lock. */
    private fun forget() {
        identities = null
        mails = null
        open = null
        place = Place.Inbox
    }

    private suspend fun reload() {
        try {
            val (ids, address, list) = withContext(io) {
                val ids = client.identities().map { Mine(it.name(), it.address().toString(), it.published() > 0) }
                val address = current.takeIf { c -> ids.any { it.address == c } } ?: ids.firstOrNull()?.address
                Triple(ids, address, address?.let { read(it, ids) }.orEmpty())
            }
            identities = ids
            current = address
            mails = list
        } catch (e: ClientException) {
            if (e.reason() != ClientException.Reason.LOCKED) { // locked meanwhile: the next refresh shows it
                throw e
            }
        } catch (e: IOException) {
            problem = Problem.Failed(e.message ?: e.toString())
        }
    }

    private fun read(address: String, ids: List<Mine>): List<Mail> {
        val known = client.contacts() + ids.map { ContactEntry(it.name, it.address) }
        return client.messages(address).map { Mail(it, Sender.of(it.from(), it.signer(), known)) }
    }

    /** Runs something the user asked for, one at a time, and shows what went wrong. */
    private fun act(after: () -> Unit = {}, block: suspend () -> Unit) {
        if (working) {
            return
        }
        working = true
        problem = null
        viewModelScope.launch {
            try {
                withContext(io) { block() }
                refresh()
                after()
            } catch (e: ClientException) {
                problem = Problem.Refused(e.reason(), e.detail())
            } catch (e: IOException) {
                problem = Problem.Failed(e.message ?: e.toString())
            } finally {
                working = false
            }
        }
    }

    // ---- the first start

    fun connectNow() = act { client.connectNow() }

    fun setRouter(address: String) = act { host.setRouter(address) }

    fun routerDone() = act { host.routerDone = true }

    fun backToRouter() = act { host.routerDone = false }

    fun setPassword(password: String) = act { wiping(password) { client.setup(it) } }

    fun goWithoutPassword() = act {
        val key = host.deviceKey.create()
        try {
            client.setupWithKey(key)
        } finally {
            key.fill(0)
        }
        client.setAutoLockMinutes(0) // there is nothing to unlock it with
    }

    fun unlock(password: String) = act { wiping(password) { client.unlock(it) } }

    private inline fun wiping(password: String, block: (ByteArray) -> Unit) {
        val p = password.toByteArray()
        try {
            block(p)
        } finally {
            p.fill(0)
        }
    }

    // ---- mail

    fun touch() {
        if (status?.unlocked == true) {
            viewModelScope.launch(io) { client.touch() }
        }
    }

    fun check() = act { client.check() }

    fun createIdentity(name: String) = act(after = { place = Place.Inbox }) {
        current = client.createIdentity(name.trim()).address().toString()
    }

    fun show(address: String) {
        current = address
        mails = null
        act { }
    }

    fun go(to: Place) {
        problem = null
        place = to
        open = null
        if (to is Place.Message) {
            val mail = mails?.find { it.summary.id() == to.id } ?: return
            val address = current ?: return
            act {
                val p = Mime.parse(client.message(address, to.id).message())
                client.setSeen(address, to.id, true)
                open = OpenMail(mail, p.text().orEmpty(), p.attachments())
            }
        }
    }

    fun deleteOpen() {
        val id = open?.mail?.summary?.id() ?: return
        val address = current ?: return
        act(after = { go(Place.Inbox) }) { client.deleteMessage(address, id) }
    }

    fun addContact(name: String, address: String) = act(
        after = {
            open = open?.let { o ->
                mails?.find { it.summary.id() == o.mail.summary.id() }?.let { OpenMail(it, o.text, o.attachments) } ?: o
            }
        },
    ) { client.putContact(name, address) }

    /** Writes an attachment of the open mail to where the user said. */
    fun saveAttachment(index: Int, to: Uri, stream: (Uri) -> OutputStream?, saved: () -> Unit) {
        val id = open?.mail?.summary?.id() ?: return
        val address = current ?: return
        act(after = saved) {
            val data = Mime.attachment(client.message(address, id).message(), index)
            (stream(to) ?: throw IOException("cannot write to $to")).use { it.write(data) }
        }
    }

    companion object {
        private const val REFRESH_MS = 2_000L
    }
}

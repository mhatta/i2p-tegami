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

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import i2p.tegami.client.ClientException
import i2p.tegami.client.ContactEntry
import i2p.tegami.client.MessageSummary
import i2p.tegami.client.Mime
import i2p.tegami.client.PictureData
import i2p.tegami.client.Recipients
import i2p.tegami.client.RelayMode
import i2p.tegami.client.SentMail
import i2p.tegami.client.Settings
import i2p.tegami.client.Status
import i2p.tegami.client.TegamiClient
import i2p.tegami.core.HeaderFilter
import i2p.tegami.core.MailClient
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.logging.Level
import java.util.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One of the user's addresses.
 *
 * @property anonymous whether it takes anonymous mail
 * @property work what it asks of strangers, in bits
 */
data class Mine(
    val name: String,
    val address: String,
    val published: Boolean,
    val oldAddress: String? = null,
    val anonymous: Boolean = true,
    val work: Int = TegamiClient.USUAL_WORK,
    val reserveHere: Boolean = false,
    val reserveCopied: Long = 0,
    /** When its signing key was replaced, 0 if never. */
    val replaced: Long = 0,
    /** Whether it was replaced on another device after that. */
    val elsewhere: Boolean = false,
    /** How much mail in its inbox was not opened yet. */
    val unread: Int = 0,
    /** When all its mailboxes were read the last time, 0 if they were not since the store was opened. */
    val checked: Long = 0,
) {
    val mailAddress: String get() = "$address@tegami"

    /** Whether [a] is this address, or the one it had until 0.3.0, which old mail names. */
    fun has(a: String) = a == address || a == oldAddress
}

/** A mail as the inbox and the mail screen show it. */
data class Mail(val summary: MessageSummary, val sender: Sender)

/**
 * An opened mail.
 *
 * @property to the addresses under To, as the sender wrote them, and [cc] those under Cc
 * @property blind whether they do not name the one it was sent to: then it is a blind copy
 * @property unproven whom it names as its sender without proof
 */
class OpenMail(
    val mail: Mail,
    val text: String,
    val attachments: List<Mime.AttachmentInfo>,
    val to: List<String>,
    val cc: List<String>,
    val blind: Boolean,
    val unproven: HeaderFilter.Unproven? = null,
) {
    fun of(again: Mail) = OpenMail(again, text, attachments, to, cc, blind, unproven)
}

/** Something to tell the user that went wrong. */
sealed interface Problem {
    data class Refused(val reason: ClientException.Reason, val detail: Long) : Problem
    data class Failed(val message: String) : Problem
    data object KeyFailed : Problem
    data object AttachmentsTooLarge : Problem
    data class AnonymousTooLarge(val kib: Long) : Problem
}

/** Where the user is in the open store. */
sealed interface Place {
    /** Those the bar at the bottom leads to. */
    sealed interface Tab : Place

    data object Inbox : Tab
    data object Sent : Tab
    data object Contacts : Tab
    data object Settings : Tab
    data class Message(val id: String) : Place
    data class SentMessage(val id: String) : Place

    /** An attachment of the open mail, or, with [WHOLE_TEXT], its text. */
    data class Attached(val index: Int) : Place
    data object Compose : Place

    companion object {
        const val WHOLE_TEXT = -1
    }

    /** A new contact, or one to rename: then [address] is known. */
    data class Contact(val address: String?, val name: String, val warn: Boolean = false) : Place
    data object Privacy : Place
    data object Blocked : Place
    data object Unwanted : Place
    data object Backup : Place
    data object Trash : Place
    data object Address : Place
    data object NewIdentity : Place
    data object RenameAddress : Place
    data object DeleteAddress : Place

    /** The reserve key of an address: writing it down, and checking the copy. */
    data object Reserve : Place
    data object ScanCopy : Place

    /** Replacing the signing key of an address, and then telling others. */
    data object Replace : Place
    data class Tell(val people: List<TegamiClient.Correspondent>) : Place

    /** Getting an address back from the copy of its reserve key; also while there is none. */
    data object Recover : Place
    data object Password : Place
    data object Licences : Place

    /** Reading a QR code: the recipient of the draft, or a new contact, whose [name] may be typed already. */
    data class Scan(val forDraft: Boolean, val name: String = "", val kind: SentMail.Kind = SentMail.Kind.TO) : Place
}

/**
 * @property text the copy of the reserve key as the QR code holds it, null while it is not shown
 * @property address whose copy was typed, for an address to get back
 */
data class Reserve(val text: String? = null, val grouped: String = "", val typed: String = "", val result: Result = Result.NONE, val address: String? = null) {
    enum class Result { NONE, RIGHT, FORGOTTEN }

    override fun toString() = "Reserve" // the copy must not get into a log
}

/** A sent mail and the names of those it went to, as far as they are known, by address. */
data class Outgoing(val mail: SentMail, val names: Map<String, String>) {
    /** The first of them; how many more there are says [more]. */
    val name: String? get() = names[mail.to()]
    val more: Int get() = mail.recipients.size - 1
}

/** An opened sent mail; [text] is null if its content was not kept. */
class OpenSent(val id: String, val text: String?, val attachments: List<Mime.AttachmentInfo>)

/**
 * What is being written. Kept in the encrypted store until it is sent, but
 * for the attachments, of which only the names are.
 *
 * @property from the address it goes out from, if it is signed
 * @property to one address or several with commas, as [cc] and [bcc]
 * @property answers the received mail it answers, by the address that received it and its ID
 * @property lost the names of attachments that are gone since the app was closed
 * @property found what pictures among the attachments say besides what they show
 * @property clean whether that is taken out before they are sent
 */
data class Draft(
    val from: String,
    val to: String = "",
    val subject: String = "",
    val text: String = "",
    val signed: Boolean = true,
    val attachments: List<Mime.Attachment> = emptyList(),
    val lost: List<String> = emptyList(),
    val cc: String = "",
    val bcc: String = "",
    val answers: Pair<String, String>? = null,
    val found: Map<Mime.Attachment, PictureData.Found> = emptyMap(),
    val clean: Boolean = true,
) {
    /** What the user typed under a header. */
    fun typed(kind: SentMail.Kind) = when (kind) {
        SentMail.Kind.TO -> to
        SentMail.Kind.CC -> cc
        SentMail.Kind.BCC -> bcc
    }

    fun typed(kind: SentMail.Kind, addresses: String) = when (kind) {
        SentMail.Kind.TO -> copy(to = addresses)
        SentMail.Kind.CC -> copy(cc = addresses)
        SentMail.Kind.BCC -> copy(bcc = addresses)
    }

    fun addresses(kind: SentMail.Kind) = typed(kind).split(',', ';', ' ').map { it.trim() }.filter { it.isNotEmpty() }

    /** With one more address, given without the domain, unless it is there. */
    fun plus(kind: SentMail.Kind, address: String): Draft {
        val there = addresses(kind)
        val new = "$address@tegami"
        return if (new in there) this else typed(kind, (there + new).joinToString(","))
    }

    val hasRecipient: Boolean get() = SentMail.Kind.entries.any { addresses(it).isNotEmpty() }

    val isBlank: Boolean
        get() = !hasRecipient && subject.isBlank() && text.isBlank() && attachments.isEmpty() && lost.isEmpty()

    fun toDocument(): Map<String, Any> = mapOf(
        "from" to from, "to" to to, "cc" to cc, "bcc" to bcc,
        "answers" to listOfNotNull(answers?.first, answers?.second), "subject" to subject, "text" to text, "signed" to signed,
        "attachments" to lost + attachments.map { it.name },
    )

    companion object {
        fun of(document: Any?): Draft? {
            val d = document as? Map<*, *> ?: return null
            fun s(key: String) = d[key] as? String ?: ""
            return Draft(
                s("from"), s("to"), s("subject"), s("text"), d["signed"] != false,
                lost = (d["attachments"] as? List<*>).orEmpty().filterIsInstance<String>(),
                cc = s("cc"), bcc = s("bcc"),
                answers = (d["answers"] as? List<*>).orEmpty().filterIsInstance<String>().let { if (it.size == 2) it[0] to it[1] else null },
            )
        }
    }
}

/** What the settings screens show. */
data class Choices(
    val store: Settings,
    val checkMinutes: Int,
    val stay: Boolean,
    val noticesAllowed: Boolean,
)

/**
 * What the screens show, and what they do. All calls to the client run on
 * [io]; it answers slowly while it derives a key or reads the store.
 */
class MainViewModel(
    host: () -> ClientHost,
    private val notices: Notices,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val checkWhileShown: Boolean = false,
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

    /** The way the user came; the last is where they are. */
    private var way by mutableStateOf<List<Place>>(listOf(Place.Inbox))
    val place: Place get() = way.last()

    /** The tab to light up. */
    val tab: Place.Tab get() = way.filterIsInstance<Place.Tab>().last()

    /** Null until they were read. */
    var identities by mutableStateOf<List<Mine>?>(null)
        private set

    /** The address whose inbox is shown. */
    var current by mutableStateOf<String?>(null)
        private set
    var mails by mutableStateOf<List<Mail>?>(null)
        private set
    /** What was deleted from the inbox, here or by a mail program before the mail moved to this device. */
    var trash by mutableStateOf<List<Mail>>(emptyList())
        private set
    /** The long mails that are arriving, as far as is known here without asking anybody. */
    var incoming by mutableStateOf<List<MailClient.Incoming>>(emptyList())
        private set
    /** The words that must be in the [mails] shown; null while the user does not search. */
    var search by mutableStateOf<String?>(null)
        private set
    var open by mutableStateOf<OpenMail?>(null)
        private set

    /** The attachment that is open; null while it is read. */
    var attachment by mutableStateOf<Attachment?>(null)
        private set
    var sent by mutableStateOf<List<Outgoing>?>(null)
        private set
    var openSent by mutableStateOf<OpenSent?>(null)
        private set
    var contacts by mutableStateOf<List<ContactEntry>>(emptyList())
        private set

    /** The addresses whose mail is dropped. */
    var blocked by mutableStateOf<List<String>>(emptyList())
        private set
    var choices by mutableStateOf<Choices?>(null)
        private set
    var draft by mutableStateOf<Draft?>(null)
        private set

    /** What is in the store of [draft]. */
    private var savedDraft: Draft? = null

    /** A reply that would replace what is being written: the user has to say. */
    var waitingDraft by mutableStateOf<Draft?>(null)
        private set

    /** Whether to offer notifications on the inbox. */
    var offerNotices by mutableStateOf(false)
        private set

    /** Whether to say that the user's own addresses are new since 0.3.0. */
    var addressesChanged by mutableStateOf(false)
        private set

    /** Whether to say once that the reserve key should be written down. */
    var reserveHint by mutableStateOf(false)
        private set
    var working by mutableStateOf(false)
        private set
    var problem by mutableStateOf<Problem?>(null)

    val currentIdentity: Mine? get() = identities?.find { it.address == current }

    /** Keeps the state fresh for as long as a screen is shown. */
    suspend fun watch() {
        try {
            withContext(io) { host.shown = true } // not in refresh: what the user began may end when they have left
            while (viewModelScope.isActive) {
                refresh()
                delay(REFRESH_MS)
            }
        } finally {
            withContext(NonCancellable + io) {
                host.shown = false
                saveDraft()
            }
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
            withContext(io) {
                saveDraft()
                host.toldLocked = false
                notices.opened()
                if (place == Place.Inbox) {
                    notices.mailSeen()
                }
                notices.newMail(host)
                host.scheduleChecks()
                checkNowAndThen(s)
            }
        }
        withContext(io) { host.stayIfNeeded() }
    }

    private var checked = Long.MIN_VALUE

    /**
     * Looks for mail when the app is opened, and every two minutes while it is, unless the user wants to do that by
     * hand. Only through relays: otherwise the nodes that keep the mail would see when this one's user is there.
     */
    private fun checkNowAndThen(s: Status) {
        val now = System.nanoTime() / 1_000_000
        if (checkWhileShown && s.ready && s.relays.inUse && !s.checking && host.checkMinutes > 0 && (checked == Long.MIN_VALUE || now - checked >= SHOWN_CHECK_MS)) {
            checked = now
            try {
                client.check(true)
            } catch (_: ClientException) {
                // locked or disconnected just now
            }
        }
    }

    /** What was read from the store leaves the memory with the lock. */
    private fun forget() {
        identities = null
        mails = null
        trash = emptyList()
        incoming = emptyList()
        search = null
        found = null
        open = null
        attachment = null
        AttachmentProvider.takeBack()
        sent = null
        openSent = null
        contacts = emptyList()
        blocked = emptyList()
        choices = null
        draft = null
        savedDraft = null
        waitingDraft = null
        reserve = null
        next = null
        way = listOf(Place.Inbox)
    }

    /** What [reload] read, to be shown all at once. */
    private class Read(
        val ids: List<Mine>,
        val address: String?,
        val contacts: List<ContactEntry>,
        val blocked: List<String>,
        val mails: List<Mail>,
        val trash: List<Mail>,
        val incoming: List<MailClient.Incoming>,
        val sent: List<Outgoing>?,
        val choices: Choices?,
        val draft: Draft?,
        val offerNotices: Boolean,
        val addressesChanged: Boolean,
        val reserveHint: Boolean,
    )

    private suspend fun reload() {
        try {
            val at = place
            val r = withContext(io) {
                val ids = client.identities().map {
                    val a = it.address().toString()
                    Mine(it.name(), a, it.published() > 0, it.oldAddress()?.toString(), client.takesAnonymous(a), it.pow(), it.hasReserveKey(), it.copied(),
                        it.replaced(), client.replacedElsewhere(a), client.unseen(a), client.lastCheck(a))
                }
                val address = current.takeIf { c -> ids.any { it.address == c } } ?: ids.firstOrNull()?.address
                val contacts = client.contacts()
                val known = contacts + entries(ids)
                Read(
                    ids, address, contacts, client.blocked(),
                    address?.let { a -> messages(a).map { Mail(it, Sender.of(it.from(), it.signer(), known)) } }.orEmpty(),
                    address?.let { a -> client.trash(a).map { Mail(it, Sender.of(it.from(), it.signer(), known)) } }.orEmpty(),
                    address?.let { a -> client.incoming(a) }.orEmpty(),
                    if (at == Place.Sent || at is Place.SentMessage) {
                        client.sent().map { m -> Outgoing(m, names(m.recipients.map { it.address }, known)) }
                    } else {
                        null
                    },
                    if (at == Place.Settings || at == Place.Privacy) {
                        Choices(client.settings(), host.checkMinutes, host.stay, notices.allowed)
                    } else {
                        null
                    },
                    if (identities == null) Draft.of(client.document(DRAFT)) else null, // just opened
                    !host.askedForNotices && !notices.allowed,
                    client.newAddresses().isNotEmpty(),
                    client.reserveHint(),
                )
            }
            if (identities == null && r.draft != null && draft == null) {
                draft = r.draft
                savedDraft = r.draft
            }
            identities = r.ids
            current = r.address
            contacts = r.contacts
            blocked = r.blocked
            mails = r.mails
            trash = r.trash
            incoming = r.incoming
            offerNotices = r.offerNotices
            addressesChanged = r.addressesChanged
            reserveHint = r.reserveHint
            r.address?.let { a -> // the address it was to go out from may be deleted
                draft = draft?.let { d -> if (r.ids.any { it.address == d.from }) d else d.copy(from = a) }
            }
            r.sent?.let { sent = it }
            r.choices?.let { choices = it }
        } catch (e: ClientException) {
            // locked, or the address deleted, meanwhile: the next refresh shows it
            if (e.reason() != ClientException.Reason.LOCKED && e.reason() != ClientException.Reason.NO_SUCH_IDENTITY) {
                problem = Problem.Refused(e.reason(), e.detail())
            }
        } catch (e: IOException) {
            problem = Problem.Failed(e.message ?: e.toString())
        } catch (e: RuntimeException) {
            problem = failed(e) // such as a store that cannot be read
        }
    }

    /** Something nobody thought of. The app says so, and goes on. */
    private fun failed(e: RuntimeException): Problem {
        if (e is CancellationException) {
            throw e
        }
        LOG.log(Level.SEVERE, "an error; going on", e)
        return Problem.Failed(e.message ?: e.toString())
    }

    /** What a search found, and in which mail: looking through all of it again at every refresh would take too long. */
    private class Found(val words: String, val address: String, val among: List<String>, val ids: Set<String>)

    @Volatile
    private var found: Found? = null

    private fun messages(address: String): List<MessageSummary> {
        val all = client.messages(address)
        val words = search?.takeIf { it.isNotBlank() } ?: return all
        val among = all.map { it.id() }
        var f = found
        if (f == null || f.words != words || f.address != address || f.among != among) {
            f = Found(words, address, among, client.search(address, words).map { it.id() }.toSet())
            found = f
        }
        return all.filter { it.id() in f.ids }
    }

    private var searching: Job? = null

    /** Shows the mail in which these words are, a moment after the last key; or all of it, for null. */
    fun search(words: String?) {
        search = words
        touch()
        searching?.cancel()
        searching = viewModelScope.launch {
            delay(300)
            if (status?.unlocked == true) {
                reload()
            }
        }
    }

    /** Writes the draft to the store if it changed; it is lost with the lock otherwise. */
    private fun saveDraft() {
        val d = draft?.takeUnless { it.isBlank }
        if (d == savedDraft) {
            return
        }
        try {
            client.setDocument(DRAFT, d?.toDocument())
            savedDraft = d
        } catch (_: ClientException) {
            // locked just now
        } catch (e: IOException) {
            problem = Problem.Failed(e.message ?: e.toString())
        }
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
                // to anonymous mail the limit of a first mail applies for ever
                problem = if (e.reason() == ClientException.Reason.TOO_LARGE_FIRST_MAIL && draft?.signed == false) {
                    Problem.AnonymousTooLarge(e.detail())
                } else {
                    Problem.Refused(e.reason(), e.detail())
                }
            } catch (_: TooLarge) {
                problem = Problem.AttachmentsTooLarge
            } catch (e: IOException) {
                problem = Problem.Failed(e.message ?: e.toString())
            } catch (e: RuntimeException) {
                problem = failed(e) // such as another app that does not let its file be read after all
            } finally {
                working = false
                next?.let {
                    next = null
                    it()
                }
            }
        }
    }

    /** What to read once [act] is done. */
    private var next: (() -> Unit)? = null

    /**
     * Reads what the place shows to which the user went. Unlike a button, which
     * does nothing meanwhile, it waits for what is being done: else the
     * place would stay empty.
     */
    private fun load(after: () -> Unit = {}, block: suspend () -> Unit) {
        if (working) {
            next = { act(after, block) }
        } else {
            act(after, block)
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

    /** Gives the store another password, or its first one. */
    fun changePassword(old: String, new: String, done: () -> Unit) = act(after = { back(); done() }) {
        val had = client.status().password
        wiping(old) { o -> wiping(new) { client.changePassword(o, it) } }
        if (!had) {
            host.deviceKey.forget()
            client.setAutoLockMinutes(TegamiClient.AUTO_LOCK_DEFAULT_MINUTES)
        }
    }

    fun removePassword(old: String, done: () -> Unit) = act(after = { back(); done() }) {
        wiping(old) { client.checkPassword(it) }
        val key = host.deviceKey.create() // first: the store must not have a key that is kept nowhere
        try {
            wiping(old) { client.removePassword(it, key) }
        } finally {
            key.fill(0)
        }
        client.setAutoLockMinutes(0) // there is nothing to unlock it with
    }

    // ---- backups, and moving to another device

    /** Goes on with [then] if a file could be made with this password; one for the file if the store has none. */
    fun checkBackupPassword(password: String, then: () -> Unit) = act(after = then) {
        wiping(password) {
            client.checkPassword(it)
            if (it.size < 8) {
                throw ClientException(ClientException.Reason.PASSWORD_TOO_SHORT, "too short")
            }
        }
    }

    /**
     * Writes everything to a file; with [move], mail is used on another device
     * from then on. The file is made in [cache] first: where the user wants it
     * may be slow, and nothing else can use the store meanwhile.
     *
     * @param to where the user wants it
     * @param remove removes what is there, if it did not become a backup
     */
    fun backup(password: String, move: Boolean, cache: File, to: () -> OutputStream?, remove: () -> Unit, saved: () -> Unit) = act(after = saved) {
        saveDraft()
        val before = client.status().movedAway
        val made = File.createTempFile(ClientHost.BACKUP_FILE, null, cache)
        var done = false
        try {
            made.outputStream().buffered().use { out -> wiping(password) { client.backup(it, move, out) } }
            (to() ?: throw IOException("the file cannot be written")).use { out -> made.inputStream().use { it.copyTo(out) } }
            done = true
        } finally {
            made.delete()
            if (!done) {
                runCatching(remove)
                if (move && !before && client.status().movedAway) {
                    client.useHereAgain()
                }
            }
        }
    }

    fun useHereAgain() = act { client.useHereAgain() }

    /** Makes the store of a backup, whose password it has then. */
    fun restore(password: String, from: () -> InputStream?) = act {
        (from() ?: throw IOException("the file cannot be read")).buffered().use { file ->
            wiping(password) { client.restore(it, file) }
        }
        if (client.document(DRAFT) == null) {
            // the web interface keeps several drafts; this app shows one
            client.drafts().firstOrNull()?.let { d ->
                val answers = d.answers()?.let { it.identity() to it.msid() }
                val from = d.from() ?: client.identities().firstOrNull()?.address()?.toString().orEmpty()
                client.setDocument(
                    DRAFT,
                    Draft(from, d.to(), d.subject(), d.text(), d.signed(), cc = d.cc(), bcc = d.bcc(), answers = answers).toDocument(),
                )
                client.deleteDraft(d.id())
            }
        }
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

    fun createIdentity(name: String) = act(after = { go(Place.Inbox) }) {
        current = client.createIdentity(name.trim()).address().toString()
    }

    fun renameAddress(name: String) {
        val address = current ?: return
        act(after = { back() }) { client.renameIdentity(address, name.trim()) }
    }

    /** Deletes the address shown, with its keys and the mail it received. */
    fun deleteAddress(password: String) {
        val address = current ?: return
        act(after = { go(Place.Inbox) }) {
            wiping(password) { client.deleteIdentity(address, it) }
            current = null
        }
    }

    /** Gives up a long mail that did not arrive whole. */
    fun dropIncoming(id: String) {
        val address = current ?: return
        act { client.dropIncoming(address, id) }
    }

    /** What the screen of the reserve key shows; nothing of it outlives that screen. */
    var reserve by mutableStateOf<Reserve?>(null)
        private set

    fun openReserve() {
        reserve = Reserve()
        go(Place.Reserve)
    }

    fun showReserve(password: String) {
        val address = current ?: return
        act {
            wiping(password) {
                val c = client.reserveCopy(address, it)
                try {
                    reserve = reserve?.copy(text = c.toString(), grouped = c.grouped())
                } finally {
                    c.destroy()
                }
            }
        }
    }

    fun typeCopy(text: String) {
        problem = null
        reserve = reserve?.copy(typed = text.take(400), result = Reserve.Result.NONE, address = null)
    }

    /** What the camera read; back on the screen of the reserve key it is checked at once. */
    fun scannedCopy(text: String) {
        if (place != Place.ScanCopy) {
            return // read twice
        }
        back()
        typeCopy(text)
        when (place) {
            Place.Reserve -> checkCopy(false)
            Place.Recover -> whoseCopy()
            else -> {}
        }
    }

    fun openReplace() {
        reserve = Reserve()
        go(Place.Replace)
    }

    /** Replaces the signing key of the address shown; asks then whom to tell. */
    fun replaceKey(password: String) {
        val address = current ?: return
        val typed = reserve?.typed?.takeIf { currentIdentity?.reserveHere == false }
        var people = emptyList<TegamiClient.Correspondent>()
        act(after = { way = way - Place.Replace + Place.Tell(people); arrived() }) {
            wiping(password) { client.replaceSigningKey(address, it, typed) }
            people = client.correspondents(address)
        }
    }

    /** Asks again whom to tell: the question that follows the replacing is lost when the app is left or locks meanwhile. */
    fun openTell() {
        val address = current ?: return
        var people = emptyList<TegamiClient.Correspondent>()
        act(after = { go(Place.Tell(people)) }) { people = client.correspondents(address) }
    }

    fun tell(to: Collection<String>, subject: String, text: String) {
        val address = current ?: return
        act(after = { go(Place.Sent) }) { client.tell(address, to.toList(), subject, text) }
    }

    fun openRecover() {
        reserve = Reserve()
        go(Place.Recover)
    }

    fun whoseCopy() {
        val typed = reserve?.typed ?: return
        act {
            val address = client.addressOf(typed)
            reserve = reserve?.copy(address = address)
        }
    }

    fun recover(name: String) {
        val typed = reserve?.typed ?: return
        act(after = { go(Place.Inbox) }) { current = client.recoverIdentity(name.trim(), typed).address().toString() }
    }

    /** Compares what was typed or scanned; with [forget], the reserve key is erased here if it is right. */
    fun checkCopy(forget: Boolean) {
        val address = current ?: return
        val typed = reserve?.typed ?: return
        act {
            client.checkReserveCopy(address, typed, forget)
            reserve = if (forget) Reserve(result = Reserve.Result.FORGOTTEN) else reserve?.copy(result = Reserve.Result.RIGHT)
        }
    }

    fun reserveHintSeen() = act { client.reserveHintSeen() }

    fun show(address: String) {
        current = address
        mails = null
        trash = emptyList()
        act { }
    }

    /** Goes on to a place; to a tab, from the inbox. */
    fun go(to: Place) {
        way = when (to) {
            Place.Inbox -> listOf(Place.Inbox)
            is Place.Tab -> listOf(Place.Inbox, to)
            else -> way + to
        }
        arrived()
    }

    val canGoBack: Boolean get() = way.size > 1

    fun back() {
        if (canGoBack) {
            way = way.dropLast(1)
            arrived()
        }
    }

    private fun arrived() {
        problem = null
        next = null // it was for the place before
        if (way.none { it == Place.Reserve || it == Place.Replace || it == Place.Recover }) {
            reserve = null
        }
        if (way.none { it is Place.Message }) {
            open = null
        }
        if (way.none { it is Place.Attached }) {
            attachment = null
        }
        if (way.none { it is Place.SentMessage }) {
            openSent = null
        }
        when (val to = place) {
            is Place.Message -> if (open == null) read(to.id)
            is Place.SentMessage -> if (openSent == null) readSent(to.id)
            is Place.Attached -> readAttachment(to.index)
            Place.Sent, Place.Settings, Place.Privacy -> load { } // read what they show
            else -> {}
        }
    }

    private fun read(id: String) {
        val mail = (mails.orEmpty() + trash).find { it.summary.id() == id } ?: return
        val address = current ?: return
        load {
            val received = client.message(address, id)
            val p = Mime.parse(received.message())
            val unproven = if (received.signer() == null) HeaderFilter.unproven(received.message()) else null
            client.setSeen(address, id, true)
            val to = Mime.addresses(p.to())
            val cc = Mime.addresses(p.cc())
            val mine = currentIdentity
            open = OpenMail(mail, p.text().orEmpty(), p.attachments(), to, cc, blind = (to + cc).none { mine?.has(it) == true }, unproven)
        }
    }

    private fun readSent(id: String) = load {
        val p = client.sentContent(id)?.let { Mime.parse(it) }
        openSent = OpenSent(id, p?.text(), p?.attachments().orEmpty())
    }

    /** Whether the open mail is in the trash: then it can be put back, or deleted for good. */
    val openIsTrash: Boolean get() = open?.mail?.summary?.place()?.let { it != MessageSummary.Place.INBOX } == true

    /** Puts the open mail in the trash, or deletes it for good if it is there; goes back to the list. */
    fun deleteOpen(done: () -> Unit = {}) {
        val id = open?.mail?.summary?.id() ?: return
        val address = current ?: return
        val forGood = openIsTrash
        act(after = { back(); done() }) {
            if (forGood) client.deleteMessage(address, id) else client.setPlace(address, id, MessageSummary.Place.TRASH)
        }
    }

    fun putBackOpen(done: () -> Unit = {}) {
        val id = open?.mail?.summary?.id() ?: return
        val address = current ?: return
        act(after = { back(); done() }) { client.setPlace(address, id, MessageSummary.Place.INBOX) }
    }

    fun emptyTrash() {
        val address = current ?: return
        act { client.emptyTrash(address) }
    }

    /** Adds or renames a contact, and goes back. */
    fun saveContact(name: String, address: String) = act(
        after = {
            back()
            open = open?.let { o ->
                (mails.orEmpty() + trash).find { it.summary.id() == o.mail.summary.id() }?.let { o.of(it) } ?: o
            }
        },
    ) { client.putContact(name, address) }

    /** An address was read from a QR code. */
    fun scanned(address: String) {
        val at = place as? Place.Scan ?: return // read twice
        if (at.forDraft) {
            draft = draft?.plus(at.kind, address)
            back()
        } else {
            val name = contacts.find { it.address == address }?.name ?: at.name
            way = way.dropLastWhile { it is Place.Scan || it is Place.Contact } + Place.Contact(address, name)
            arrived()
        }
    }

    /** Drops mail from an address from now on, or takes it again. */
    fun block(address: String, block: Boolean) = act { client.setBlocked(address, block) }

    fun setAnonymous(take: Boolean) {
        val address = current ?: return
        act { client.setTakesAnonymous(address, take) }
    }

    fun setWork(bits: Int) {
        val address = current ?: return
        act { client.setWork(address, bits) }
    }

    fun deleteContact(address: String) = act { client.deleteContact(address) }

    // ---- writing

    /** Opens what is being written, or something new. */
    fun write() {
        if (draft == null) {
            draft = Draft(current ?: return)
        }
        go(Place.Compose)
    }

    fun writeTo(address: String) {
        start(Draft(current ?: return, to = "$address@tegami"))
    }

    /** Writes to the address that answers by itself. */
    fun tryOut(subject: String, text: String) {
        start(Draft(current ?: return, to = TegamiClient.TEST_ADDRESS + "@tegami", subject = subject, text = text))
    }

    /** The others that the open mail names under To and Cc. */
    fun others(o: OpenMail): List<String> {
        val sender = o.mail.summary.signer()
        return (o.to + o.cc).distinct().filter { currentIdentity?.has(it) != true && it != sender }
    }

    /** The names of addresses, as far as the contacts and the user's own say. */
    fun names(addresses: List<String>) = names(addresses, contacts + entries(identities.orEmpty()))

    private fun entries(ids: List<Mine>) =
        ids.flatMap { i -> listOfNotNull(i.address, i.oldAddress).map { ContactEntry(i.name, it) } }

    private fun names(addresses: List<String>, known: List<ContactEntry>) =
        addresses.mapNotNull { a -> known.find { it.address == a }?.let { a to it.name } }.toMap()

    /**
     * Answers the open mail, if it says who wrote it; [quote] introduces its
     * text. With [all], also those that it names.
     */
    fun reply(quote: String, all: Boolean = false) {
        val o = open ?: return
        val others = if (all) others(o) else emptyList()
        val to = when (val s = o.mail.sender) {
            is Sender.Known -> s.address
            is Sender.Unknown -> s.address
            Sender.Anonymous -> return
        }
        val subject = o.mail.summary.subject().orEmpty()
        start(
            Draft(
                current ?: return,
                to = (listOf(to) + others.filter { it in o.to }).joinToString(",") { "$it@tegami" },
                cc = others.filter { it !in o.to }.joinToString(",") { "$it@tegami" },
                answers = current?.let { it to o.mail.summary.id() },
                subject = if (subject.startsWith("re:", ignoreCase = true)) subject else "Re: $subject",
                text = "\n\n" + quote + "\n" + LongText.beginning(o.text).trimEnd().lines().joinToString("\n") { "> $it" },
            ),
        )
    }

    private fun start(d: Draft) {
        if (draft?.isBlank != false) {
            draft = d
            go(Place.Compose)
        } else {
            waitingDraft = d
        }
    }

    /** What to do with a draft that a new one would replace: drop it, or go on with it. */
    fun replaceDraft(replace: Boolean) {
        if (replace) {
            draft = waitingDraft
        }
        waitingDraft = null
        go(Place.Compose)
    }

    fun keepReading() {
        waitingDraft = null
    }

    fun edit(d: Draft) {
        problem = null
        draft = d
        touch() // the keyboard is another window, so its keys are not seen as activity
    }

    fun discardDraft() {
        draft = null
        back()
    }

    /** Reads files into the draft: the user may delete them before the mail is sent. */
    fun attach(files: List<Uri>, resolver: ContentResolver) {
        var added = emptyList<Mime.Attachment>()
        var found = emptyMap<Mime.Attachment, PictureData.Found>()
        act(after = { draft = draft?.let { it.copy(attachments = it.attachments + added, lost = emptyList(), found = it.found + found) } }) {
            var room = MAX_ATTACHMENTS - (draft?.attachments.orEmpty().sumOf { it.data.size })
            added = files.map { uri ->
                val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                } ?: uri.lastPathSegment ?: "file"
                val data = (resolver.openInputStream(uri) ?: throw IOException("cannot read $name")).use { readUpTo(it, room) }
                room -= data.size
                Mime.Attachment(name, resolver.getType(uri) ?: "application/octet-stream", data)
            }
            found = added.associateWith { PictureData.look(it.data) }.filterValues { it.any() }
        }
    }

    private class TooLarge : IOException()

    private fun readUpTo(from: InputStream, room: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = from.read(buffer)
            if (n < 0) {
                return out.toByteArray()
            }
            if (out.size() + n > room) {
                throw TooLarge()
            }
            out.write(buffer, 0, n)
        }
    }

    fun send() {
        val d = draft ?: return
        act(
            after = {
                draft = null
                go(Place.Sent)
            },
        ) {
            client.send(
                if (d.signed) d.from else null,
                Recipients(d.addresses(SentMail.Kind.TO), d.addresses(SentMail.Kind.CC), d.addresses(SentMail.Kind.BCC)),
                d.subject.trim(), d.text, if (d.clean) d.attachments.map { PictureData.clean(it) } else d.attachments, d.signed,
                d.answers?.let { TegamiClient.Answered(it.first, it.second) },
            )
        }
    }

    fun sendAgain(id: String) = act { client.retry(id) }

    fun cancelSending(id: String) = act { client.cancel(id) }

    fun deleteSent(id: String) = act(after = { go(Place.Sent) }) { client.deleteSent(id) }

    // ---- settings

    fun setCheckMinutes(minutes: Int) = act { host.checkMinutes = minutes }

    fun setStay(stay: Boolean) = act { host.stay = stay }

    fun setAutoLock(minutes: Int) = act { client.setAutoLockMinutes(minutes) }

    fun setKeepSent(keep: Boolean, forgetOld: Boolean) = act { client.setKeepSentContent(keep, forgetOld) }

    fun setRelays(mode: RelayMode) = act { client.setRelays(mode) }

    fun setDelayDeletions(delay: Boolean) = act { client.setDelayDeletions(delay) }

    fun setConfirmDelivery(confirm: Boolean) = act { client.setConfirmDelivery(confirm) }

    fun lockNow() = act {
        saveDraft()
        client.lockScreen()
    }

    fun addressesSeen() = act { client.newAddressesSeen() }

    fun askedForNotices() = act { host.askedForNotices = true }

    /** Reads an attachment of the open mail from the store. */
    private fun attached(index: Int): ByteArray {
        val id = open?.mail?.summary?.id() ?: throw IOException("no mail is open")
        return Mime.attachment(client.message(current ?: throw IOException("no address"), id).message(), index)
    }

    private fun readAttachment(index: Int) {
        if (index == Place.WHOLE_TEXT) {
            attachment = open?.let { Attachment.PlainText("", it.text) }
            return
        }
        val name = open?.attachments?.find { it.index == index }?.name.orEmpty()
        var read: Attachment? = null
        load(after = { if (place == Place.Attached(index)) attachment = read }) { read = Attachment.of(name, attached(index)) }
    }

    /** Hands an attachment of the open mail to another app: [start] gets the intent that opens it. */
    fun lendAttachment(index: Int, context: Context, start: (Intent) -> Unit) {
        val name = open?.attachments?.find { it.index == index }?.name ?: return
        val app = context.applicationContext
        var intent: Intent? = null
        act(after = { intent?.let(start) }) { intent = AttachmentProvider.lend(app, name, attached(index)) }
    }

    /** Writes an attachment of the open mail to where the user said. */
    fun saveAttachment(index: Int, to: Uri, stream: (Uri) -> OutputStream?, saved: () -> Unit) {
        act(after = saved) {
            val data = attached(index)
            (stream(to) ?: throw IOException("cannot write to $to")).use { it.write(data) }
        }
    }

    companion object {
        private val LOG = Logger.getLogger(MainViewModel::class.java.name)
        private const val REFRESH_MS = 2_000L
        private const val SHOWN_CHECK_MS = 120_000L
        private const val DRAFT = "draft"

        /** More than a mail holds; the client says exactly how much fits. */
        private const val MAX_ATTACHMENTS = 24 * 1024 * 1024
    }
}

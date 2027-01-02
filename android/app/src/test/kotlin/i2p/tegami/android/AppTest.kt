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

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.app.job.JobScheduler
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import i2p.tegami.android.ui.App
import i2p.tegami.android.ui.TegamiTheme
import i2p.tegami.client.ClientConfig
import i2p.tegami.client.Mime
import i2p.tegami.client.PictureData
import i2p.tegami.client.TegamiClient
import i2p.tegami.transport.VirtualScheduler
import i2p.tegami.transport.sim.NetworkConditions
import i2p.tegami.transport.sim.SimNetwork
import java.io.File
import java.nio.file.Files
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * The whole app without a device: the real screens on the real client, whose
 * node runs on the simulated network. On the oldest Android supported and on
 * the one the app is made for. The screens are kept in build/screens.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [26, 36], qualifiers = "ja-w390dp-h844dp-xhdpi", application = Application::class)
class AppTest {
    @get:Rule
    val ui = createAndroidComposeRule<ComponentActivity>()

    private val scheduler = VirtualScheduler(System.currentTimeMillis())
    private val net = SimNetwork(scheduler, NetworkConditions.PERFECT, 3)
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val dir = File(context.noBackupFilesDir, "tegami")
    private lateinit var app: TegamiClient
    private var friend: TegamiClient? = null

    private fun host() = ClientHost(
        context,
        { f -> DeviceKey(f) { SecretKeySpec(ByteArray(32), "AES") } }, // the Android Keystore exists on a device only
    ) { config, _ -> TegamiClient(config, scheduler).also { app = it } }

    private fun show(host: ClientHost): MainViewModel {
        val model = MainViewModel({ host }, Notices(context), Dispatchers.Unconfined)
        ui.setContent { TegamiTheme { App(model) } }
        return model
    }

    @After
    fun close() {
        app.close()
        friend?.close()
    }

    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)

    /** Not the title that says the same. */
    private fun button(id: Int) = ui.onNode(hasText(text(id)) and hasClickAction())

    private fun tap(id: Int) {
        button(id).let { runCatching { it.performScrollTo() }; it.performClick() }
        settle()
    }

    /** Lets the app ask the client again. */
    private fun settle() {
        ui.mainClock.advanceTimeBy(2_500)
        ui.waitForIdle()
    }

    private fun see(text: String) {
        ui.waitUntil(20_000) {
            ui.mainClock.advanceTimeBy(500)
            ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** Draws the window that is on top: the dialog, if there is one. */
    private fun picture(name: String) {
        ui.waitForIdle()
        val out = File("build/screens").apply { mkdirs() }
        ui.runOnUiThread {
            val dialog = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }
            val view = (dialog?.window ?: ui.activity.window).decorView
            val b = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(b))
            File(out, "${Build.VERSION.SDK_INT}-$name.png").outputStream().use {
                b.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }

    /** Somebody else on the network. */
    private fun makeFriend(): TegamiClient {
        val nodes = Files.createTempFile("nodes", ".txt")
        Files.copy(File(dir, "node/destination.txt").toPath(), nodes, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        val f = TegamiClient(
            ClientConfig(Files.createTempDirectory("friend"), nodes, 0, null, ClientConfig.AutoLock.SCREEN), scheduler,
        )
        friend = f
        f.startNode(net.addNode())
        f.setup("battery staple".toByteArray())
        f.setAutoLockMinutes(0)
        return f
    }

    /** The app past the first start, with an address, and a friend it can write to. */
    private fun ready(password: Boolean = true, mine: String = "個人用", theirs: String = "林 拓也"): Ready {
        val host = host()
        app.startNode(net.addNode())
        if (password) {
            app.setup("correct horse".toByteArray())
        } else {
            val key = host.deviceKey.create()
            app.setupWithKey(key)
        }
        app.setAutoLockMinutes(0)
        host.askedForNotices = true
        val f = makeFriend()
        val me = app.createIdentity(mine).address().toString()
        val hayashi = f.createIdentity(theirs).address().toString()
        assertTrue(scheduler.runUntil({ app.identity(me).published() > 0 && f.identity(hayashi).published() > 0 }, 7_200_000))
        return Ready(host, f, me, hayashi)
    }

    private class Ready(val host: ClientHost, val friend: TegamiClient, val me: String, val hayashi: String)

    private fun tab(id: Int) {
        ui.onNode(hasText(text(id)) and isSelectable()).performClick()
        settle()
    }

    private fun typeInto(label: Int, value: String) {
        ui.onNode(hasSetTextAction() and hasText(text(label))).performTextReplacement(value)
        ui.waitForIdle()
    }

    @Test
    fun writingAndAnswering() {
        val r = ready()
        val f = r.friend
        f.send(r.hayashi, r.me, "原稿の締め切り", "金曜でどうでしょう。\n無理なら言ってください。", listOf(), true)
        assertTrue(scheduler.runUntil({ f.sent().none { it.state().name == "SENDING" } }, 7_200_000))
        app.check()
        assertTrue(scheduler.runUntil({ !app.checking() }, 7_200_000))
        val model = show(r.host)
        see("原稿の締め切り")

        app.setConfirmDelivery(true)

        // a contact, by an address typed in
        tab(R.string.contacts)
        see(text(R.string.contacts_empty))
        tap(R.string.contact_new)
        typeInto(R.string.identity_name, "林 拓也")
        typeInto(R.string.address, "tg1nonsense")
        tap(R.string.contact_save)
        see(text(R.string.error_address))
        typeInto(R.string.address, r.hayashi + "@tegami")
        picture("30-contact")
        tap(R.string.contact_save)
        see("林 拓也")
        assertEquals(1, app.contacts().size)
        picture("31-contacts")

        // answer
        tab(R.string.inbox)
        ui.onNodeWithText("原稿の締め切り").performClick()
        see("金曜でどうでしょう")
        picture("32-reply-button")
        tap(R.string.reply)
        see("Re: 原稿の締め切り")
        assertEquals("\n\n林 拓也さん：\n> 金曜でどうでしょう。\n> 無理なら言ってください。", model.draft!!.text)
        assertEquals("${r.hayashi}@tegami", model.draft!!.to)
        typeInto(R.string.text, "了解です。")
        picture("33-compose")

        // what is being written survives the lock, but nothing of it is in memory meanwhile
        settle()
        app.lockScreen()
        see(text(R.string.unlock_title))
        assertEquals(null, model.draft)
        ui.onNodeWithText(text(R.string.password)).performTextInput("correct horse")
        tap(R.string.unlock)
        see(text(R.string.write_on))
        tap(R.string.write_on)
        see("了解です。")

        // another answer does not silently replace it
        model.back()
        settle()
        ui.onNodeWithText("原稿の締め切り").performClick()
        see("金曜でどうでしょう")
        tap(R.string.reply)
        see(text(R.string.draft_title))
        tap(R.string.write_on)
        see("了解です。")

        tap(R.string.send)
        see(text(R.string.state_sending))
        assertTrue(app.sending())
        assertEquals(StayService::class.java.name, shadowOf(context).nextStartedService?.component?.className)
        assertTrue(scheduler.runUntil({ !app.sending() }, 7_200_000))
        settle()
        see(text(R.string.state_waiting))
        picture("34-sent")
        assertEquals(null, model.draft)
        assertEquals(null, app.document("draft"))
        f.check()
        assertTrue(scheduler.runUntil({ !f.checking() }, 7_200_000))
        val got = f.messages(r.hayashi).single()
        assertEquals("Re: 原稿の締め切り", got.subject())
        assertEquals(r.me, got.signer())
        assertEquals("了解です。", Mime.parse(f.message(r.hayashi, got.id()).message()).text().trim())

        // once it is gone from the nodes, it is known to have arrived
        assertTrue(scheduler.runUntil({ app.sent().single().delivered() != null }, 172_800_000))
        settle()
        see(text(R.string.state_delivered))
        ui.onNodeWithText("Re: 原稿の締め切り").performClick()
        see("了解です。")
        picture("35-sent-mail")
        ui.onNodeWithContentDescription(text(R.string.delete)).performClick()
        settle()
        tap(R.string.delete)
        see(text(R.string.sent_empty))

        // anonymous mail, with a file, and one that is too large
        tab(R.string.contacts)
        ui.onNodeWithText("林 拓也").performClick()
        settle()
        tap(R.string.write)
        ui.onNodeWithText(text(R.string.signed)).performClick()
        typeInto(R.string.subject, "匿名の件")
        model.edit(model.draft!!.copy(attachments = listOf(Mime.Attachment("大.bin", "image/png", ByteArray(23 * 1024 * 1024)))))
        tap(R.string.send)
        ui.waitUntil(20_000) { model.problem is Problem.AnonymousTooLarge }
        picture("36-too-large")
        model.edit(model.draft!!.copy(attachments = listOf(Mime.Attachment("小.txt", "text/plain", ByteArray(2000)))))
        settle()
        // what a picture says is shown; a place that cannot be taken out is asked about
        fun found(removable: Boolean) = model.draft!!.let { it.copy(found = it.attachments.associateWith { PictureData.Found(true, true, removable) }) }
        model.edit(found(false))
        see(text(R.string.picture_place, "小.txt") + " " + text(R.string.picture_stays))
        tap(R.string.send)
        see(text(R.string.picture_ask))
        tap(R.string.cancel)
        model.edit(found(true))
        see(text(R.string.picture_clean))
        picture("37-picture-says")
        tap(R.string.send)
        assertTrue(scheduler.runUntil({ !app.sending() }, 7_200_000))
        assertEquals("SENT", app.sent().single().state().name)
        assertEquals(null, app.sent().single().from())
    }

    @Test
    fun unwantedMail() {
        val r = ready()
        val f = r.friend
        fun deliver() {
            assertTrue(scheduler.runUntil({ !f.sending() }, 7_200_000))
            app.check()
            assertTrue(scheduler.runUntil({ !app.checking() }, 7_200_000))
        }
        f.send(r.hayashi, r.me, "一通目", "x", listOf(), true)
        deliver()
        val model = show(r.host)
        see("一通目")
        ui.onNodeWithText("一通目").performClick()
        settle()
        tap(R.string.block)
        see(text(R.string.block_title))
        picture("45-block")
        ui.onAllNodesWithText(text(R.string.block)).onLast().performClick()
        settle()
        see(text(R.string.blocked_note))
        assertEquals(listOf(r.hayashi), app.blocked())
        f.send(r.hayashi, r.me, "二通目", "x", listOf(), true)
        deliver()
        assertEquals(1, app.messages(r.me).size)

        model.back()
        settle()
        tab(R.string.settings)
        ui.onNodeWithText(text(R.string.blocked)).performScrollTo().performClick()
        settle()
        see(text(R.string.blocked_text))
        picture("46-blocked")
        tap(R.string.unblock)
        see(text(R.string.blocked_none))
        assertTrue(app.blocked().isEmpty())
    }

    @Test
    fun searchingAndMovingAway() {
        val r = ready()
        val f = r.friend
        f.send(r.hayashi, r.me, "一通目", "金曜でどうでしょう。", listOf(), true)
        f.send(r.hayashi, r.me, "二通目", "図書館で会いましょう。", listOf(), true)
        assertTrue(scheduler.runUntil({ !f.sending() }, 7_200_000))
        app.check()
        assertTrue(scheduler.runUntil({ !app.checking() }, 7_200_000))
        val model = show(r.host)
        see("一通目")
        ui.onNodeWithContentDescription(text(R.string.search)).performClick()
        settle()
        typeInto(R.string.search, "図書館")
        ui.waitUntil(20_000) {
            ui.mainClock.advanceTimeBy(500)
            model.mails?.map { it.summary.subject() } == listOf("二通目")
        }
        picture("47-search")
        ui.onNodeWithContentDescription(text(R.string.search_close)).performClick()
        see("一通目")

        tab(R.string.settings)
        ui.onNodeWithText(text(R.string.backup)).performScrollTo().performClick()
        settle()
        see(text(R.string.backup_text))
        picture("48-backup")
        // the picker belongs to the system; what it leads to is this
        val out = java.io.ByteArrayOutputStream()
        model.backup("correct horse", true, context.cacheDir, { out }, {}, { model.back() })
        settle()
        assertTrue(app.status().movedAway)
        assertEquals("TGbk", String(out.toByteArray(), 0, 4))
        tab(R.string.inbox)
        see(text(R.string.moved_title))
        see("一通目")
        picture("49-moved")
        tap(R.string.moved_undo)
        ui.onAllNodesWithText(text(R.string.moved_undo)).onLast().performClick()
        settle()
        assertFalse(app.status().movedAway)
    }

    @Test
    fun startingFromABackup() {
        val host = host()
        app.startNode(net.addNode())
        host.routerDone = true
        val f = makeFriend()
        val address = f.createIdentity("林 拓也").address().toString()
        f.saveDraft(i2p.tegami.client.Draft(null, 0, address, true, "", "", "", "書きかけ", "x", null))
        val out = java.io.ByteArrayOutputStream()
        f.backup("battery staple".toByteArray(), true, out)
        val model = show(host)
        see(text(R.string.password_title))
        tap(R.string.restore)
        see(text(R.string.restore_text))
        picture("50-restore")
        model.restore("not this one") { out.toByteArray().inputStream() }
        settle()
        see(text(R.string.error_password_wrong))
        model.restore("battery staple") { out.toByteArray().inputStream() }
        see(text(R.string.write_on))
        assertEquals(address, model.current)
        assertEquals("書きかけ", model.draft!!.subject)
    }

    @Test
    fun whatStrangersHaveToDo() {
        val r = ready()
        val model = show(r.host)
        see(text(R.string.inbox_empty))
        model.go(Place.Address)
        settle()
        tap(R.string.unwanted)
        see(text(R.string.work))
        picture("47-unwanted")
        ui.onNodeWithText(text(R.string.take_anonymous)).performClick()
        settle()
        assertFalse(app.takesAnonymous(r.me))
        ui.onNodeWithText(text(R.string.work_more)).performScrollTo().performClick()
        settle()
        assertEquals(18, app.identity(r.me).pow())
    }

    @Test
    fun settings() {
        val r = ready()
        val model = show(r.host)
        see(text(R.string.inbox_empty))
        val jobs = context.getSystemService(JobScheduler::class.java)
        assertEquals(3_600_000L, jobs.allPendingJobs.single().intervalMillis)
        assertEquals(StayService::class.java.name, shadowOf(context).nextStartedService?.component?.className)

        tab(R.string.settings)
        see(text(R.string.set_check))
        picture("40-settings")
        ui.onNodeWithText(text(R.string.set_check_15)).performClick()
        settle()
        assertEquals(900_000L, jobs.allPendingJobs.single().intervalMillis)
        ui.onNodeWithText(text(R.string.set_stay)).performScrollTo().performClick()
        settle()
        assertFalse(StayService.needed(r.host))
        ui.onNodeWithText(text(R.string.set_check_manual)).performScrollTo().performClick()
        settle()
        assertTrue(jobs.allPendingJobs.isEmpty())
        ui.onNodeWithText(text(R.string.set_keep_sent)).performScrollTo()
        picture("41-settings-more")
        ui.onNodeWithText(text(R.string.set_keep_sent)).performClick()
        settle()
        tap(R.string.forget_yes)
        assertFalse(app.settings().keepSentContent())

        ui.onNodeWithText(text(R.string.privacy)).performScrollTo().performClick()
        see(text(R.string.relays))
        picture("42-privacy")
        ui.onNodeWithText(text(R.string.relays_always)).performClick()
        settle()
        see("送受信を止めています")
        assertEquals("always", app.settings().relays().key())
        ui.onNodeWithText(text(R.string.delay_deletions)).performScrollTo().performClick()
        settle()
        assertFalse(app.settings().delayDeletions())

        model.back()
        settle()
        ui.onNodeWithText(text(R.string.licences)).performScrollTo().performClick()
        see("Bouncy Castle")
        picture("43-licences")
        model.back()
        settle()
        ui.onNodeWithText(text(R.string.set_lock_now)).performScrollTo().performClick()
        see(text(R.string.unlock_title))
    }

    @Test
    fun renamingAndDeletingAnAddress() {
        val r = ready()
        r.friend.send(r.hayashi, r.me, "件名", "本文", listOf(), true)
        assertTrue(scheduler.runUntil({ !r.friend.sending() }, 7_200_000))
        app.check()
        assertTrue(scheduler.runUntil({ !app.checking() }, 7_200_000))
        val other = app.createIdentity("仕事用").address().toString()
        val model = show(r.host)
        see("件名")
        assertEquals(r.me, model.current)
        model.write()
        model.edit(model.draft!!.copy(text = "書きかけ"))
        model.back()

        model.go(Place.Address)
        see(text(R.string.address_text))
        tap(R.string.contact_rename)
        see(text(R.string.address_rename_note))
        typeInto(R.string.identity_name, "　家族用 ")
        picture("50-rename")
        tap(R.string.contact_save)
        see("家族用")
        assertEquals("家族用", app.identity(r.me).name())

        tap(R.string.address_delete)
        see(text(R.string.address_delete_title, "家族用"))
        button(R.string.address_delete).assertIsNotEnabled()
        typeInto(R.string.password, "wrong horse")
        picture("51-delete-address")
        tap(R.string.address_delete)
        see(text(R.string.error_password_wrong))
        assertEquals(2, app.identities().size)
        typeInto(R.string.password, "correct horse")
        tap(R.string.address_delete)
        see(text(R.string.inbox_empty))
        assertEquals(listOf(other), app.identities().map { it.address().toString() })
        assertEquals(other, model.current)
        assertEquals("what is being written goes out from one that is there", other, model.draft!!.from)

        // the last one: a new one has to be made
        model.go(Place.DeleteAddress)
        typeInto(R.string.password, "correct horse")
        tap(R.string.address_delete)
        see(text(R.string.identity_title))
        ui.onNodeWithText(text(R.string.identity_name)).performTextInput("また")
        tap(R.string.identity_make)
        see(text(R.string.inbox_empty))
        assertEquals("また", app.identities().single().name())
        assertEquals(app.identities().single().address().toString(), model.draft!!.from)
    }

    @Test
    fun changingThePassword() {
        val r = ready()
        val model = show(r.host)
        see(text(R.string.inbox_empty))
        tab(R.string.settings)
        see(text(R.string.set_check))
        ui.onNodeWithText(text(R.string.set_password_change)).performScrollTo().performClick()
        see(text(R.string.password_change_note))
        typeInto(R.string.password_old, "wrong horse")
        typeInto(R.string.password_new, "battery staple")
        typeInto(R.string.password_again, "battery staples")
        tap(R.string.password_set)
        see(text(R.string.password_differs))
        typeInto(R.string.password_again, "battery staple")
        tap(R.string.password_set)
        see(text(R.string.error_password_wrong))
        picture("52-password")
        typeInto(R.string.password_old, "correct horse")
        tap(R.string.password_set)
        see(text(R.string.set_check))
        app.lock()
        app.unlock("battery staple".toByteArray())

        // none
        ui.onNodeWithText(text(R.string.set_password_change)).performScrollTo().performClick()
        see(text(R.string.password_change_note))
        typeInto(R.string.password_old, "battery staple")
        tap(R.string.password_none)
        see(text(R.string.password_none_text))
        tap(R.string.password_none_go)
        see(text(R.string.set_check))
        assertFalse(app.status().password)
        ui.onNodeWithText(text(R.string.set_lock_now)).assertDoesNotExist()
        app.lock() // the app opens it by itself
        ui.waitUntil(20_000) {
            ui.mainClock.advanceTimeBy(500)
            app.status().unlocked
        }
        settle()
        assertTrue(File(dir, "device.key").exists())

        // one again
        tab(R.string.settings)
        ui.onNodeWithText(text(R.string.set_password_first)).performScrollTo().performClick()
        see(text(R.string.password_change_note))
        ui.onNodeWithText(text(R.string.password_old)).assertDoesNotExist()
        typeInto(R.string.password_new, "correct horse")
        typeInto(R.string.password_again, "correct horse")
        tap(R.string.password_set)
        see(text(R.string.set_check))
        assertTrue(app.status().password)
        assertEquals(TegamiClient.AUTO_LOCK_DEFAULT_MINUTES, app.settings().autoLockMinutes())
        assertFalse("it would open nothing", File(dir, "device.key").exists())
    }

    @Test
    fun readingAnAddressFromACode() {
        val r = ready()
        val model = show(r.host)
        see(text(R.string.inbox_empty))
        tab(R.string.contacts)
        tap(R.string.contact_new)
        typeInto(R.string.identity_name, "林 拓也")
        tap(R.string.scan)
        see(text(R.string.scan_allow_text)) // no permission yet
        picture("53-scan")
        model.scanned(r.hayashi)
        model.scanned(r.hayashi) // the camera sees it more than once
        see(r.hayashi)
        ui.onNodeWithText("林 拓也").assertExists()
        picture("54-scanned")
        tap(R.string.contact_save)
        see("林 拓也")
        assertEquals(r.hayashi, app.contacts().single().address)
        assertEquals(Place.Contacts, model.place)

        // known already: the name is there
        tap(R.string.contact_new)
        tap(R.string.scan)
        model.scanned(r.hayashi)
        see(text(R.string.contact_rename))
        ui.onNodeWithText("林 拓也").assertExists()

        // the recipient
        model.go(Place.Inbox)
        model.write()
        model.edit(model.draft!!.copy(text = "本文"))
        settle()
        ui.onNodeWithContentDescription(text(R.string.scan)).performClick()
        see(text(R.string.scan_picture))
        model.scanned(r.hayashi)
        see("林 拓也")
        assertEquals("${r.hayashi}@tegami", model.draft!!.to)
        assertEquals("本文", model.draft!!.text)
        picture("55-to")
    }

    /** What [CheckJob] does while nobody looks. */
    @Test
    fun mailArrivesWhileNobodyLooks() {
        val r = ready()
        val notices = Notices(context)
        val shown = shadowOf(context.getSystemService(NotificationManager::class.java))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        }
        fun check() = Checker(r.host, notices) { scheduler.advance(it) }.run()
        assertEquals(Checker.Outcome.DONE, check())
        assertEquals("nothing came", 0, shown.size())
        r.friend.send(r.hayashi, r.me, "秘密の件名", "本文", listOf(), true)
        assertTrue(scheduler.runUntil({ !r.friend.sending() }, 7_200_000))
        app.lockScreen()
        assertEquals(Checker.Outcome.DONE, check())
        val n = shown.allNotifications.single()
        assertEquals(context.resources.getQuantityString(R.plurals.notice_mail, 1, 1), n.extras.getString("android.title"))
        assertFalse(n.toString() + n.extras, (n.extras.toString()).contains("秘密"))
        assertEquals("not again for the same mail", Checker.Outcome.DONE, check())
        assertTrue(app.status().screenLocked)

        // the process ended: the password is needed, and that is said once
        context.getSystemService(NotificationManager::class.java).cancelAll()
        app.lock()
        assertEquals(Checker.Outcome.LOCKED, check())
        assertEquals(text(R.string.notice_locked), shown.allNotifications.single().extras.getString("android.title"))
        context.getSystemService(NotificationManager::class.java).cancelAll()
        assertEquals(Checker.Outcome.LOCKED, check())
        assertEquals(0, shown.size())
    }

    @Test
    fun withoutAPasswordTheCheckOpensTheStore() {
        val r = ready(password = false)
        assertFalse(StayService.needed(r.host))
        app.lock()
        assertEquals(Checker.Outcome.DONE, Checker(r.host, Notices(context)) { scheduler.advance(it) }.run())
        assertTrue(app.status().unlocked)
    }

    @Test
    fun fromTheFirstStartToAMail() {
        val model = show(host())
        see(text(R.string.router_title))
        ui.onNodeWithText(text(R.string.router_i2p_how)).assertExists()
        picture("01-router")
        tap(R.string.router_i2pd)
        ui.onNodeWithText(text(R.string.router_i2pd_how)).assertExists()
        ui.onNodeWithText(text(R.string.next)).assertDoesNotExist()

        app.startNode(net.addNode())
        see("ルータにつながりました")
        picture("02-connected")
        tap(R.string.next)

        see(text(R.string.password_title))
        ui.onNodeWithText(text(R.string.password)).performTextInput("correct horse")
        ui.onNodeWithText(text(R.string.password_again)).performTextInput("correct hose")
        tap(R.string.password_set)
        ui.onNodeWithText(text(R.string.password_differs)).assertExists()
        picture("03-password")
        assertFalse(app.status().initialized)
        ui.onNodeWithText(text(R.string.password_again)).performTextReplacement("correct horse")
        tap(R.string.password_set)

        see(text(R.string.identity_title))
        button(R.string.identity_make).assertIsNotEnabled()
        ui.onNodeWithText(text(R.string.identity_name)).performTextInput("個人用")
        picture("04-identity")
        tap(R.string.identity_make)
        see(text(R.string.inbox_empty))
        picture("05-empty")

        val f = makeFriend()
        app.setAutoLockMinutes(0)
        val sato = f.createIdentity("佐藤 恵").address().toString()
        val hayashi = f.createIdentity("林 拓也").address().toString()
        val me = app.identities()[0].address().toString()
        assertTrue(
            scheduler.runUntil(
                { app.identity(me).published() > 0 && f.identity(sato).published() > 0 && f.identity(hayashi).published() > 0 },
                7_200_000,
            ),
        )
        app.putContact("佐藤 恵", hayashi) // so the real one, by address, is not the one that says so
        app.putContact("林 拓也", hayashi) // the same address again: renamed
        f.send(hayashi, "$me@tegami", "Re: 原稿の締め切り", "了解です。金曜の夜までに送ります。", listOf(), true)
        f.send(sato, me, "はじめまして", "紹介を受けて連絡しました。\n\n返信は急ぎません。", listOf(Mime.Attachment("概要.pdf", "application/pdf", ByteArray(84_000))), true)
        f.send(null, me, "資料について", "署名なしで送ります。", listOf(), false)
        assertTrue(scheduler.runUntil({ f.sent().none { it.state().name == "SENDING" } }, 7_200_000))
        assertTrue(f.sent().toString(), f.sent().all { it.state().name == "SENT" })
        settle()
        ui.onNodeWithContentDescription(text(R.string.check_now)).performClick()
        ui.waitForIdle()
        assertTrue(scheduler.runUntil({ !app.checking() }, 7_200_000))
        see("はじめまして")
        ui.onNodeWithText("林 拓也").assertIsDisplayed()
        ui.onNodeWithText(text(R.string.anonymous)).assertIsDisplayed()
        picture("06-inbox")

        ui.onNodeWithText("はじめまして").performClick()
        see("紹介を受けて連絡しました")
        ui.onNodeWithText(text(R.string.claims_text, "佐藤 恵")).assertExists()
        picture("07-stranger")
        assertEquals(2, app.unseen())
        // a text field in a dialog keeps Robolectric busy for ever, so the dialog is not opened here
        ui.onNodeWithText(text(R.string.add_contact)).assertExists()

        // the same mail once a contact goes by that name
        app.putContact("佐藤　恵", app.identities()[0].address().toString())
        ui.onNodeWithContentDescription(text(R.string.back)).performClick()
        settle()
        ui.onNodeWithText("はじめまして").performClick()
        see(text(R.string.poses_title, "佐藤 恵"))
        picture("09-impostor")

        // to the trash, back, there again, and gone
        ui.onNodeWithContentDescription(text(R.string.delete)).performClick()
        settle()
        see("資料について")
        ui.onNodeWithText("はじめまして").assertDoesNotExist()
        ui.onNodeWithContentDescription(text(R.string.trash)).performClick()
        settle()
        picture("09-trash")
        ui.onNodeWithText("はじめまして").performClick()
        settle()
        tap(R.string.trash_put_back)
        see(text(R.string.trash_none))
        ui.onNodeWithContentDescription(text(R.string.back)).performClick()
        settle()
        ui.onNodeWithText("はじめまして").performClick()
        settle()
        ui.onNodeWithContentDescription(text(R.string.delete)).performClick()
        settle()
        ui.onNodeWithContentDescription(text(R.string.trash)).performClick()
        settle()
        tap(R.string.trash_empty)
        ui.onAllNodesWithText(text(R.string.trash_empty)).onLast().performClick()
        see(text(R.string.trash_none))
        assertTrue(app.allMessages(model.current!!).none { it.subject() == "はじめまして" })
        ui.onNodeWithContentDescription(text(R.string.back)).performClick()
        see("資料について")

        model.go(Place.Address)
        see(text(R.string.address_text))
        picture("10-address")
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        see("資料について")

        // the lock shows nothing, and a wrong password does not open it
        app.lockScreen()
        see(text(R.string.unlock_title))
        assertEquals(null, model.mails)
        ui.onNodeWithText(text(R.string.password)).performTextInput("wrong horse")
        tap(R.string.unlock)
        see(text(R.string.error_password_wrong))
        picture("11-unlock")
        ui.onNodeWithText(text(R.string.password)).performTextInput("correct horse")
        tap(R.string.unlock)
        see("資料について")
        assertTrue(app.status().unlocked)
    }

    @Test
    @Config(qualifiers = "en-night")
    fun inEnglishAndDark() {
        show(host())
        see("Tegami needs an I2P router")
        tap(R.string.router_later)
        see("Protect the mail on this device")
        ui.onNodeWithText("Password").performTextInput("short")
        ui.onNodeWithText("Once more").performTextInput("short")
        tap(R.string.password_set)
        see("At least 8 characters, please")
        picture("20-english-dark")
    }

    /** The English pictures in fastlane/metadata/android are these. */
    @Test
    @Config(qualifiers = "en-w390dp-h844dp-xhdpi")
    fun picturesInEnglish() {
        val r = ready(mine = "Personal", theirs = "Anna Berg")
        val f = r.friend
        val stranger = f.createIdentity("Tom Reed").address().toString()
        assertTrue(scheduler.runUntil({ f.identity(stranger).published() > 0 }, 7_200_000))
        app.putContact("Anna Berg", r.hayashi)
        f.send(stranger, r.me, "Hello from the meetup", "We spoke on Tuesday.", listOf(Mime.Attachment("slides.pdf", "application/pdf", ByteArray(84_000))), true)
        f.send(null, r.me, "About the documents", "Not signed.", listOf(), false)
        f.send(r.hayashi, r.me, "Draft for Friday", "Does Friday work for you?", listOf(), true)
        assertTrue(scheduler.runUntil({ !f.sending() }, 7_200_000))
        app.check()
        assertTrue(scheduler.runUntil({ !app.checking() }, 7_200_000))
        val model = show(r.host)
        see("Draft for Friday")
        see("Hello from the meetup")
        picture("en-1-inbox")

        ui.onNodeWithText("Draft for Friday").performClick()
        see("Does Friday work")
        tap(R.string.reply)
        see("Re: Draft for Friday")
        typeInto(R.string.text, "Friday is fine. I will send the rest tonight.")
        picture("en-2-write")

        model.go(Place.Contacts)
        tap(R.string.contact_new)
        tap(R.string.scan)
        see(text(R.string.scan_picture))
        model.scanned(stranger)
        see(stranger)
        typeInto(R.string.identity_name, "Tom Reed")
        picture("en-3-contact")

        model.go(Place.Address)
        see(text(R.string.address_text))
        picture("en-4-address")

        model.go(Place.Privacy)
        see(text(R.string.relays))
        picture("en-5-privacy")
    }

    /** What the first page says fits the smallest phones, with large text. */
    @Test
    @Config(qualifiers = "ja-w320dp-h480dp-mdpi", fontScale = 1.5f)
    fun smallScreenLargeText() {
        show(host())
        see(text(R.string.router_title))
        ui.onNodeWithText(text(R.string.router_later)).performScrollTo().assertIsDisplayed()
        picture("21-small")
    }

    /** Mail at an address that is not shown is pointed at, and there is somebody to write to. */
    @Test
    fun mailAtAnotherAddress() {
        val r = ready()
        val work = app.createIdentity("仕事用").address().toString()
        assertTrue(scheduler.runUntil({ app.identity(work).published() > 0 }, 7_200_000))
        val model = show(r.host)
        see(text(R.string.not_checked))
        see(text(R.string.try_out))
        picture("38-empty")
        r.friend.send(r.hayashi, work, "会議", "十時からです。", listOf(), true)
        assertTrue(scheduler.runUntil({ r.friend.sent().none { it.state().name == "SENDING" } }, 7_200_000))
        app.check()
        assertTrue(scheduler.runUntil({ !app.checking() }, 7_200_000))
        settle()
        val hint = context.resources.getQuantityString(R.plurals.unread_at, 1, "仕事用", 1)
        see(hint)
        picture("39-elsewhere")
        ui.onNodeWithText(hint).performClick()
        see("会議")
        assertEquals(work, model.current)
        ui.onNodeWithText("会議").performClick()
        see("十時からです")
        model.back()
        settle()
        assertEquals(0, app.unseen())

        model.show(r.me)
        settle()
        tap(R.string.try_out)
        see(text(R.string.try_note))
        assertEquals(TegamiClient.TEST_ADDRESS + "@tegami", model.draft!!.to)
        assertEquals(r.me, model.draft!!.from)
        assertTrue(model.draft!!.signed)
        picture("40-try")
    }
}

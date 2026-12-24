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

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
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
import i2p.tegami.client.TegamiClient
import i2p.tegami.transport.VirtualScheduler
import i2p.tegami.transport.sim.NetworkConditions
import i2p.tegami.transport.sim.SimNetwork
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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

    private fun host() = ClientHost(context) { config, _ -> TegamiClient(config, scheduler).also { app = it } }

    private fun show(host: ClientHost): MainViewModel {
        val model = MainViewModel({ host }, Dispatchers.Unconfined)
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

        // somebody else on the network, whose name is that of a contact
        val nodes = Files.createTempFile("nodes", ".txt")
        Files.copy(File(dir, "node/destination.txt").toPath(), nodes, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        val f = TegamiClient(
            ClientConfig(Files.createTempDirectory("friend"), nodes, 0, null, ClientConfig.AutoLock.SCREEN), scheduler,
        )
        friend = f
        f.startNode(net.addNode())
        f.setup("battery staple".toByteArray())
        f.setAutoLockMinutes(0)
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
        assertTrue(scheduler.runUntil({ f.sent().none { it.state.name == "SENDING" } }, 7_200_000))
        assertTrue(f.sent().toString(), f.sent().all { it.state.name == "SENT" })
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

        ui.onNodeWithContentDescription(text(R.string.delete)).performClick()
        settle()
        button(R.string.delete).performClick()
        settle()
        see("資料について")
        ui.onNodeWithText("はじめまして").assertDoesNotExist()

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

    /** What the first page says fits the smallest phones, with large text. */
    @Test
    @Config(qualifiers = "ja-w320dp-h480dp-mdpi", fontScale = 1.5f)
    fun smallScreenLargeText() {
        show(host())
        see(text(R.string.router_title))
        ui.onNodeWithText(text(R.string.router_later)).performScrollTo().assertIsDisplayed()
        picture("21-small")
    }
}

package com.ubergeek42.WeechatAndroid.relay

import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.ubergeek42.WeechatAndroid.notifications.HotlistBuffer
import com.ubergeek42.WeechatAndroid.notifications.hotlistBuffers
import com.ubergeek42.WeechatAndroid.notifications.notificationHandler
import com.ubergeek42.WeechatAndroid.Weechat
import com.ubergeek42.WeechatAndroid.service.Events.SendMessageEvent
import com.ubergeek42.WeechatAndroid.service.P
import com.ubergeek42.WeechatAndroid.utils.applicationContext
import com.ubergeek42.WeechatAndroid.views.startTrackingResumedActivities
import com.ubergeek42.weechat.BufferLine
import com.ubergeek42.weechat.relay.connection.Handshake
import com.ubergeek42.weechat.relay.protocol.ApiError
import com.ubergeek42.weechat.relay.protocol.BufferBody
import com.ubergeek42.weechat.relay.protocol.LineBody
import com.ubergeek42.weechat.relay.protocol.LineList
import com.ubergeek42.weechat.relay.protocol.Noop
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import com.ubergeek42.weechat.relay.protocol.BufferList as ApiBufferList

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class BufferSyncTest {
    private val sent = mutableListOf<String>()

    @Subscribe fun onMessage(event: SendMessageEvent) {
        sent.add(event.message)
    }

    @Before fun setUp() {
        applicationContext = ApplicationProvider.getApplicationContext()
        P.init(applicationContext)
        P.loadConnectionPreferences()
        Handshake.weechatVersion = 0x5000000
        BufferList.onServiceStopped()
        BufferList.onAppVisibilityChanged(false)
        BufferList.buffers = CopyOnWriteArrayList()
        EventBus.getDefault().register(this)
    }

    @After fun tearDown() {
        BufferList.onServiceStopped()
        EventBus.getDefault().unregister(this)
    }

    private fun syncBody(message: String) =
        Json.parseToJsonElement(message).let {
            if (it is kotlinx.serialization.json.JsonArray) it.jsonArray.last().jsonObject
            else it.jsonObject
        }

    private fun requestId(message: String) =
        Json.parseToJsonElement(message).jsonObject["request_id"]!!.jsonPrimitive.content

    private fun entry(id: Long, name: String = "alice", notify: String = "none") =
        com.ubergeek42.weechat.Buffer(BufferBody(
            id = id, name = "irc.server.$name", shortName = name, number = 2,
            hidden = false, title = "", notify = notify,
            localVariables = mapOf("type" to "private"), lastReadLineId = -1,
        ))

    private fun line(bufferId: Long, id: Long) =
        LineList(listOf(BufferLine(LineBody(
            id = id, date = "2024-01-07T08:54:00Z", displayed = true, highlight = true,
            notifyLevel = 2, prefix = "alice", message = "$id", tags = listOf("notify_private"),
        ), bufferId)))

    @Test fun `select sync mode at authentication and visibility transitions`() {
        BufferList.onServiceAuthenticated()
        val background = syncBody(sent.last())
        assertEquals("true", background["body"]!!.jsonObject["notify_only"]!!.jsonPrimitive.content)

        BufferList.onAppVisibilityChanged(true)
        val foreground = syncBody(sent.last())
        assertEquals("false", foreground["body"]!!.jsonObject["notify_only"]!!.jsonPrimitive.content)
        assertTrue(sent.last().contains("GET /api/buffers?colors=weechat"))
        assertTrue(sent.last().contains("weechat.look.day_change"))

        BufferList.onServiceStopped()
        BufferList.onServiceAuthenticated()
        assertEquals("false", syncBody(sent.last())["body"]!!.jsonObject["notify_only"]!!.jsonPrimitive.content)
    }

    @Test fun `retry pending lines after failed lookup and disconnect`() {
        BufferList.onServiceAuthenticated()
        BufferList.handleMessage(line(123, 1), "_buffer_line_added")
        val firstRequest = sent.last()
        BufferList.handleMessage(line(123, 2), "_buffer_line_added")
        BufferList.handleMessage(line(123, 2), "_buffer_line_added")
        assertEquals(firstRequest, sent.last())

        BufferList.handleMessage(ApiError(404, "Not Found"), requestId(firstRequest))
        val count = sent.size
        BufferList.handleMessage(line(123, 3), "_buffer_line_added")
        assertEquals(count, sent.size)

        BufferList.onServiceStopped()
        BufferList.onServiceAuthenticated()
        assertFalse(sent.last().contains("GET /api/buffers/123?"))
        BufferList.handleMessage(ApiBufferList(listOf(entry(123))), "listbuffers")

        val buffer = BufferList.findByPointer(123)!!
        assertEquals(BufferSpec.Type.Private, buffer.type)
        assertEquals(3, buffer.readHighlights)
        assertEquals(listOf(1L, 2L, 3L), buffer.getLinesCopy().filter { it.pointer in 1L..3L }.map { it.pointer })
    }

    @Test fun `failed lookup shows cached placeholder and retry replaces it with details`() {
        shadowOf(notificationHandler.looper).idle()
        hotlistBuffers = emptyMap()
        BufferList.onServiceAuthenticated()
        BufferList.handleMessage(ApiBufferList(listOf(entry(124, "old", "all"))), "listbuffers")
        BufferList.handleMessage(line(124, 1), "_buffer_line_added")
        val lookup = sent.last()
        shadowOf(notificationHandler.looper).idle()
        assertEquals(null, hotlistBuffers[124])

        BufferList.handleMessage(ApiError(404, "Not Found"), requestId(lookup))
        BufferList.handleMessage(line(124, 1), "_buffer_line_added")
        BufferList.handleMessage(line(124, 2), "_buffer_line_added")
        shadowOf(notificationHandler.looper).idle()
        assertEquals(2, hotlistBuffers[124]!!.hotCount)
        assertEquals(emptyList<String>(), hotlistBuffers[124]!!.messages.map { it.message.toString() })
        assertEquals("old", hotlistBuffers[124]!!.shortName)

        BufferList.onServiceStopped()
        BufferList.onServiceAuthenticated()
        BufferList.handleMessage(ApiBufferList(listOf(entry(124, "new", "all"))), "listbuffers")
        shadowOf(notificationHandler.looper).idle()
        assertEquals(2, hotlistBuffers[124]!!.hotCount)
        assertEquals(listOf("1", "2"), hotlistBuffers[124]!!.messages.map { it.message.toString() })
        assertEquals("new", hotlistBuffers[124]!!.shortName)
    }

    @Test fun `disconnected lookup shows cached placeholder and muted retry removes it`() {
        shadowOf(notificationHandler.looper).idle()
        hotlistBuffers = emptyMap()
        BufferList.onServiceAuthenticated()
        BufferList.handleMessage(ApiBufferList(listOf(entry(125, notify = "all"))), "listbuffers")
        BufferList.handleMessage(line(125, 1), "_buffer_line_added")
        BufferList.onServiceStopped()
        shadowOf(notificationHandler.looper).idle()
        assertEquals(1, hotlistBuffers[125]!!.hotCount)
        assertTrue(hotlistBuffers[125]!!.messages.isEmpty())

        BufferList.onServiceAuthenticated()
        BufferList.handleMessage(ApiBufferList(listOf(entry(125, notify = "none"))), "listbuffers")
        shadowOf(notificationHandler.looper).idle()
        assertEquals(null, hotlistBuffers[125])
    }

    @Test fun `failed lookup without cached buffer has no placeholder`() {
        shadowOf(notificationHandler.looper).idle()
        hotlistBuffers = emptyMap()
        BufferList.onServiceAuthenticated()
        BufferList.handleMessage(line(126, 1), "_buffer_line_added")
        BufferList.handleMessage(ApiError(404, "Not Found"), requestId(sent.last()))
        shadowOf(notificationHandler.looper).idle()
        assertEquals(null, hotlistBuffers[126])

        BufferList.onServiceStopped()
        BufferList.onServiceAuthenticated()
        BufferList.handleMessage(ApiBufferList(listOf(entry(126, notify = "all"))), "listbuffers")
        shadowOf(notificationHandler.looper).idle()
        assertEquals(1, hotlistBuffers[126]!!.hotCount)
        assertEquals(listOf("1"), hotlistBuffers[126]!!.messages.map { it.message.toString() })
    }

    @Test fun `failed lookup respects cached notification settings`() {
        shadowOf(notificationHandler.looper).idle()
        hotlistBuffers = emptyMap()
        BufferList.onServiceAuthenticated()
        BufferList.handleMessage(ApiBufferList(listOf(entry(127, notify = "none"))), "listbuffers")
        BufferList.handleMessage(line(127, 1), "_buffer_line_added")
        BufferList.handleMessage(ApiError(404, "Not Found"), requestId(sent.last()))
        shadowOf(notificationHandler.looper).idle()
        assertEquals(null, hotlistBuffers[127])

        BufferList.onServiceStopped()
        BufferList.onServiceAuthenticated()
        BufferList.handleMessage(ApiBufferList(listOf(entry(127, notify = "none"))), "listbuffers")
        shadowOf(notificationHandler.looper).idle()
        assertEquals(null, hotlistBuffers[127])
    }

    @Test fun `placeholder retains earlier messages while waiting for retry`() {
        shadowOf(notificationHandler.looper).idle()
        hotlistBuffers = emptyMap()
        BufferList.onServiceAuthenticated()
        BufferList.handleMessage(ApiBufferList(listOf(entry(128, notify = "all"))), "listbuffers")
        BufferList.handleMessage(line(128, 1), "_buffer_line_added")
        BufferList.handleMessage(ApiBufferList(listOf(entry(128, notify = "all"))), requestId(sent.last()))
        BufferList.handleMessage(line(128, 2), "_buffer_line_added")
        BufferList.handleMessage(ApiError(404, "Not Found"), requestId(sent.last()))
        shadowOf(notificationHandler.looper).idle()
        assertEquals(2, hotlistBuffers[128]!!.hotCount)
        assertEquals(listOf("1"), hotlistBuffers[128]!!.messages.map { it.message.toString() })

        BufferList.onServiceStopped()
        BufferList.onServiceAuthenticated()
        BufferList.handleMessage(ApiBufferList(listOf(entry(128, notify = "all"))), "listbuffers")
        shadowOf(notificationHandler.looper).idle()
        assertEquals(2, hotlistBuffers[128]!!.hotCount)
        assertEquals(listOf("1", "2"), hotlistBuffers[128]!!.messages.map { it.message.toString() })
    }

    @Test fun `placeholder is silent and detailed retry uses normal notification`() {
        val notificationsEnabled = P.notificationEnable
        P.notificationEnable = true
        try {
            shadowOf(notificationHandler.looper).idle()
            hotlistBuffers = emptyMap()
            BufferList.onServiceAuthenticated()
            BufferList.handleMessage(ApiBufferList(listOf(entry(129, notify = "all"))), "listbuffers")
            BufferList.handleMessage(line(129, 1), "_buffer_line_added")
            BufferList.handleMessage(ApiError(404, "Not Found"), requestId(sent.last()))
            shadowOf(notificationHandler.looper).idle()
            val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            fun bufferNotification() = manager.activeNotifications.single { it.tag == 129L.as0x }.notification
            assertTrue(bufferNotification().flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)

            BufferList.onServiceStopped()
            BufferList.onServiceAuthenticated()
            BufferList.handleMessage(ApiBufferList(listOf(entry(129, notify = "all"))), "listbuffers")
            shadowOf(notificationHandler.looper).idle()
            assertEquals(0, bufferNotification().flags and Notification.FLAG_ONLY_ALERT_ONCE)
        } finally {
            P.notificationEnable = notificationsEnabled
        }
    }

    @Test fun `foreground buffer listing flushes lines after failed lookup`() {
        shadowOf(notificationHandler.looper).idle()
        hotlistBuffers = emptyMap()
        BufferList.onServiceAuthenticated()
        BufferList.handleMessage(ApiBufferList(listOf(entry(130, notify = "all"))), "listbuffers")
        BufferList.handleMessage(line(130, 1), "_buffer_line_added")
        BufferList.handleMessage(ApiError(404, "Not Found"), requestId(sent.last()))
        BufferList.handleMessage(line(130, 2), "_buffer_line_added")
        shadowOf(notificationHandler.looper).idle()
        assertEquals(2, hotlistBuffers[130]!!.hotCount)

        BufferList.onAppVisibilityChanged(true)
        val id = syncBody(sent.last())["request_id"]!!.jsonPrimitive.content
        BufferList.handleMessage(ApiBufferList(listOf(entry(130, notify = "all"))), "listbuffers")
        BufferList.handleMessage(Noop(204, id).toRelayObject(), id)
        shadowOf(notificationHandler.looper).idle()
        val buffer = BufferList.findByPointer(130)!!
        assertEquals(listOf(1L, 2L), buffer.getLinesCopy().filter { it.pointer in 1L..2L }.map { it.pointer })
        assertEquals(2, hotlistBuffers[130]!!.hotCount)
        assertEquals(listOf("1", "2"), hotlistBuffers[130]!!.messages.map { it.message.toString() })

        val count = sent.size
        BufferList.handleMessage(line(130, 3), "_buffer_line_added")
        assertEquals(count, sent.size)
        assertTrue(buffer.getLinesCopy().any { it.pointer == 3L })
    }

    @Test fun `buffer missing from listing drops pending lines and placeholder`() {
        shadowOf(notificationHandler.looper).idle()
        hotlistBuffers = emptyMap()
        BufferList.onServiceAuthenticated()
        BufferList.handleMessage(ApiBufferList(listOf(entry(131, notify = "all"))), "listbuffers")
        BufferList.handleMessage(line(131, 1), "_buffer_line_added")
        BufferList.handleMessage(ApiError(404, "Not Found"), requestId(sent.last()))
        shadowOf(notificationHandler.looper).idle()
        assertEquals(1, hotlistBuffers[131]!!.hotCount)

        BufferList.onServiceStopped()
        BufferList.onServiceAuthenticated()
        BufferList.handleMessage(ApiBufferList(emptyList()), "listbuffers")
        shadowOf(notificationHandler.looper).idle()
        assertEquals(null, BufferList.findByPointer(131))
        assertEquals(null, hotlistBuffers[131])

        BufferList.onServiceStopped()
        BufferList.onServiceAuthenticated()
        assertFalse(sent.last().contains("GET /api/buffers/131?"))
    }

    @Test fun `refresh cached metadata and keep buffer instance`() {
        BufferList.onServiceAuthenticated()
        BufferList.handleMessage(ApiBufferList(listOf(entry(456, "old"))), "listbuffers")
        val buffer = BufferList.findByPointer(456)!!

        BufferList.handleMessage(line(456, 1), "_buffer_line_added")
        val lookup = sent.last()
        BufferList.handleMessage(ApiBufferList(listOf(entry(456, "new"))), requestId(lookup))
        assertSame(buffer, BufferList.findByPointer(456))
        assertEquals("new", buffer.shortName)

        BufferList.onAppVisibilityChanged(true)
        val sync = syncBody(sent.last())
        val id = sync["request_id"]!!.jsonPrimitive.content
        BufferList.handleMessage(Noop(204, id).toRelayObject(), id)
        val count = sent.size
        BufferList.handleMessage(line(456, 2), "_buffer_line_added")
        assertEquals(count, sent.size)
        assertFalse(sent.last().contains("GET /api/buffers/456?"))
        assertEquals(2, buffer.readHighlights)
    }

    @Test fun `resolve in-flight lookup on reconnect and process private message`() {
        BufferList.onServiceAuthenticated()
        BufferList.handleMessage(line(789, 1), "_buffer_line_added")
        val firstRequest = sent.last()
        BufferList.onServiceStopped()
        BufferList.onServiceAuthenticated()

        val privateLine = LineList(listOf(BufferLine(LineBody(
            id = 2, date = "2024-01-07T08:54:00Z", displayed = true, highlight = false,
            notifyLevel = 2, prefix = "alice", message = "private", tags = listOf("notify_private"),
        ), 789)))
        BufferList.handleMessage(privateLine, "_buffer_line_added")
        BufferList.handleMessage(ApiBufferList(listOf(entry(789, notify = "all"))), "listbuffers")
        // a stale response for the detached lookup is ignored
        BufferList.handleMessage(ApiBufferList(listOf(entry(789, notify = "all"))), requestId(firstRequest))
        val buffer = BufferList.findByPointer(789)!!
        assertEquals(1, buffer.highlights)
        assertEquals(1, buffer.unreads)
        assertEquals(2, buffer.hotCount)
        shadowOf(notificationHandler.looper).idle()
        assertEquals(2, hotlistBuffers[789]?.messages?.size)
    }

    @Test fun `buffer refresh does not post a missing message before the actual line`() {
        shadowOf(notificationHandler.looper).idle()
        hotlistBuffers = emptyMap()
        val buffer = BufferSpec(entry(987, "old", "all")).toBuffer(openWhileRunning = true)
        val observed = AtomicReference<HotlistBuffer?>()
        withBlockedNotifications {
            BufferSpec(entry(987, notify = "all")).updateBuffer(buffer)
            notificationHandler.post { observed.set(hotlistBuffers[987]) }
            buffer.addLineBottom(LineSpec(line(987, 1).single()).toLine())
        }
        assertEquals(null, observed.get())
        val hotBuffer = hotlistBuffers[987]!!
        assertEquals(1, hotBuffer.hotCount)
        assertEquals(listOf("1"), hotBuffer.messages.map { it.message.toString() })
        assertEquals("alice", hotBuffer.shortName)
    }

    @Test fun `buffer refresh updates an existing hotlist entry before its next line`() {
        shadowOf(notificationHandler.looper).idle()
        hotlistBuffers = emptyMap()
        val buffer = BufferSpec(entry(988, "old", "all")).toBuffer(openWhileRunning = true)
        buffer.addLineBottom(LineSpec(line(988, 1).single()).toLine())
        shadowOf(notificationHandler.looper).idle()

        val observed = AtomicReference<HotlistBuffer?>()
        withBlockedNotifications {
            BufferSpec(entry(988, "new", "all")).updateBuffer(buffer)
            notificationHandler.post { observed.set(hotlistBuffers[988]) }
            buffer.addLineBottom(LineSpec(line(988, 2).single()).toLine())
        }
        val renamed = observed.get()!!
        assertEquals("new", renamed.shortName)
        assertEquals(1, renamed.hotCount)
        assertEquals(listOf("1"), renamed.messages.map { it.message.toString() })
        val updated = hotlistBuffers[988]!!
        assertEquals(2, updated.hotCount)
        assertEquals(listOf("1", "2"), updated.messages.map { it.message.toString() })
    }

    @Test fun `clearing hotlist before a new line preserves the new notification`() {
        shadowOf(notificationHandler.looper).idle()
        hotlistBuffers = emptyMap()
        val buffer = BufferSpec(entry(989, notify = "all")).toBuffer(openWhileRunning = true)
        buffer.addLineBottom(LineSpec(line(989, 1).single()).toLine())
        shadowOf(notificationHandler.looper).idle()

        val observed = AtomicReference<HotlistBuffer?>()
        withBlockedNotifications {
            buffer.addWatchedKey("test")
            buffer.removeWatchedKey("test")
            notificationHandler.post { observed.set(hotlistBuffers[989]) }
            buffer.addLineBottom(LineSpec(line(989, 2).single()).toLine())
        }
        assertEquals(null, observed.get())
        assertEquals(1, hotlistBuffers[989]!!.hotCount)
        assertEquals(listOf("2"), hotlistBuffers[989]!!.messages.map { it.message.toString() })
    }

    private fun withBlockedNotifications(block: () -> Unit) {
        val blocked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        notificationHandler.post {
            blocked.countDown()
            check(release.await(5, TimeUnit.SECONDS))
        }
        assertTrue(blocked.await(5, TimeUnit.SECONDS))
        try {
            block()
            notificationHandler.post { finished.countDown() }
        } finally {
            release.countDown()
        }
        assertTrue(finished.await(5, TimeUnit.SECONDS))
    }

    @Test fun `old sync acknowledgement cannot disable background lookups`() {
        BufferList.onAppVisibilityChanged(true)
        BufferList.onServiceAuthenticated()
        val oldSync = syncBody(sent.last())["request_id"]!!.jsonPrimitive.content
        BufferList.onAppVisibilityChanged(false)
        BufferList.handleMessage(Noop(204, oldSync).toRelayObject(), oldSync)

        BufferList.handleMessage(line(999, 1), "_buffer_line_added")
        val lookup = sent.last()
        assertTrue(lookup.contains("GET /api/buffers/999?"))
        BufferList.handleMessage(ApiBufferList(listOf(entry(999))), requestId(lookup))
    }

    @Test fun `foreground refresh reloads lines for an attached buffer`() {
        BufferList.onAppVisibilityChanged(true)
        BufferList.onServiceAuthenticated()
        BufferList.handleMessage(ApiBufferList(listOf(entry(321))), "listbuffers")
        val buffer = BufferList.findByPointer(321)!!
        val eye = object : BufferEye {
            override fun onLinesListed() {}
            override fun onLineAdded() {}
            override fun onTitleChanged() {}
            override fun onBufferClosed() {}
            override fun onGlobalPreferencesChanged(numberChanged: Boolean) {}
        }
        buffer.addBufferEye(eye)
        val initial = requestId(sent.last())
        BufferList.handleMessage(LineList(emptyList()), initial)
        assertTrue(buffer.linesAreReady())

        BufferList.onAppVisibilityChanged(false)
        BufferList.onAppVisibilityChanged(true)
        BufferList.handleMessage(ApiBufferList(listOf(entry(321))), "listbuffers")
        shadowOf(Looper.getMainLooper()).idle()
        val refreshed = sent.last()
        assertTrue(refreshed.contains("GET /api/buffers/321/lines"))
        assertFalse(initial == requestId(refreshed))
        BufferList.handleMessage(LineList(emptyList()), requestId(refreshed))
        assertTrue(buffer.linesAreReady())
        buffer.removeBufferEye(eye)
    }

    @Test fun `activity lifecycle switches modes after last activity stops`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Weechat.application = app
        Weechat.applicationContext = app
        startTrackingResumedActivities()
        BufferList.onServiceAuthenticated()

        val first = Robolectric.buildActivity(Activity::class.java).create().start()
        assertEquals("false", syncBody(sent.last())["body"]!!.jsonObject["notify_only"]!!.jsonPrimitive.content)
        val second = Robolectric.buildActivity(Activity::class.java).create().start()
        val count = sent.size
        first.stop()
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        assertEquals(count, sent.size)

        second.stop()
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        assertEquals("true", syncBody(sent.last())["body"]!!.jsonObject["notify_only"]!!.jsonPrimitive.content)
        first.destroy()
        second.destroy()
    }
}

// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
package com.ubergeek42.WeechatAndroid.relay

import android.util.LongSparseArray
import androidx.annotation.AnyThread
import androidx.annotation.MainThread
import androidx.annotation.WorkerThread
import cats.warn
import com.ubergeek42.WeechatAndroid.Weechat
import com.ubergeek42.WeechatAndroid.notifications.Hotlist
import com.ubergeek42.WeechatAndroid.service.Events.SendMessageEvent
import com.ubergeek42.WeechatAndroid.service.P
import com.ubergeek42.weechat.relay.protocol.ApiError
import com.ubergeek42.weechat.relay.protocol.Infolist
import com.ubergeek42.weechat.relay.protocol.BufferList
import com.ubergeek42.weechat.relay.protocol.LineList
import com.ubergeek42.weechat.relay.protocol.RelayObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger


const val LINE_MISSING = -1L


object BufferList {

    ////////////////////////////////////////////////////////////////////////////////////// lifecycle

    private var foreground = false
    private var authenticated = false
    private var refreshingEvents = true
    private var syncGeneration = 0

    @JvmStatic @WorkerThread @Synchronized fun onServiceAuthenticated() {
        setupDefaultMessageHandlers()
        authenticated = true

        SendMessageEvent.fire(
            listOf(
                OptionsSpec.dayChangeRequest,
                BufferSpec.listBuffersRequest,
                //LastLinesSpec.request,          // see Lines.shouldAddSquiggleOnNewLastLine
                //LastReadLineSpec.request,
                HotlistSpec.request,
                makeSyncRequest(!foreground)
            ).joinToString(",", prefix = "[", postfix = "]")
        )
    }

    @JvmStatic @AnyThread @Synchronized fun onServiceStopped() {
        authenticated = false
        refreshingEvents = true
        syncGeneration++
        handlers.clear()
        lineRequests.clear()
        buffers.forEach { it.onDisconnected() }
        pendingBuffers.forEach { (pointer, pending) ->
            showPendingPlaceholder(pointer, pending)
            pending.inFlight = 0
            pending.failed = true
        }
    }

    @JvmStatic @AnyThread @Synchronized fun onAppVisibilityChanged(isForeground: Boolean) {
        if (foreground == isForeground) return
        foreground = isForeground
        if (!authenticated) return
        val sync = makeSyncRequest(!foreground)
        SendMessageEvent.fire(if (foreground) {
            listOf(OptionsSpec.dayChangeRequest, BufferSpec.listBuffersRequest, sync)
                .joinToString(",", prefix = "[", postfix = "]")
        } else sync)
    }

    private fun makeSyncRequest(notifyOnly: Boolean): String {
        refreshingEvents = true
        val generation = ++syncGeneration
        val id = addOneOffMessageHandler<RelayObject> { obj, _ ->
            if (obj is ApiError) {
                warn { "sync failed: ${obj.code} ${obj.message}" }
            } else if (generation == syncGeneration && !notifyOnly) {
                refreshingEvents = false
            }
        }
        return buildJsonObject {
            put("request", "POST /api/sync")
            put("request_id", id)
            putJsonObject("body") {
                put("colors", "weechat")
                put("notify_only", notifyOnly)
                putJsonArray("options") { add("weechat.look.day_change") }
            }
        }.toString()
    }

    //////////////////////////////////////////////////////////////////////////////////////// buffers

    @JvmField @Volatile var buffers = CopyOnWriteArrayList<Buffer>()

    @JvmStatic @AnyThread fun findByPointer(pointer: Long): Buffer? {
        return buffers.firstOrNull { it.pointer == pointer }.also {
            it ?: warn { "did not find buffer pointer: ${pointer.as0x}" }
        }
    }

    @JvmStatic @AnyThread fun findByFullName(fullName: String): Buffer? {
        return buffers.firstOrNull { it.fullName == fullName }.also {
            it ?: warn { "did not find buffer pointer: $fullName" }
        }
    }

    @JvmStatic @AnyThread private fun findByPointerNoWarn(pointer: Long): Buffer? {
        return buffers.firstOrNull { it.pointer == pointer }
    }

    /////////////////////////////////////////////////////////////////////////////////////// handlers

    private val handlers = ConcurrentHashMap<String, RelayObjectHandler<RelayObject>>()
    private val handlerIdCounter = AtomicInteger()

    @AnyThread private fun <T : RelayObject> addMessageHandler(
        type: Class<T>,
        vararg ids: String,
        handler: RelayObjectHandler<T>,
    ) {
        val relayObjectHandler = RelayObjectHandler<RelayObject> { obj, id ->
            if (type.isInstance(obj)) handler.handleMessage(type.cast(obj)!!, id)
            else warn { "id $id: expected ${type.simpleName}, got ${obj.javaClass.simpleName}" }
        }
        ids.forEach { handlers[it] = relayObjectHandler }
    }

    @AnyThread private inline fun <reified T : RelayObject> addMessageHandler(
        vararg ids: String,
        handler: RelayObjectHandler<T>,
    ) = addMessageHandler(T::class.java, *ids, handler = handler)

    @AnyThread fun <T : RelayObject> addOneOffMessageHandler(type: Class<T>, handler: RelayObjectHandler<T>): String {
        val id = handlerIdCounter.getAndIncrement().toString()
        addMessageHandler(type, id) { obj, _ ->
            handlers.remove(id)
            handler.handleMessage(obj, id)
        }
        return id
    }

    @AnyThread inline fun <reified T : RelayObject> addOneOffMessageHandler(handler: RelayObjectHandler<T>): String =
        addOneOffMessageHandler(T::class.java, handler)

    @JvmStatic @WorkerThread @Synchronized fun handleMessage(obj: RelayObject?, id: String) {
        if (obj != null) {
            handlers[id]?.handleMessage(obj, id) ?: warn { "no handler for message id: $id" }
        }
    }

    //////////////////////////////////////////////////////////////////////////////////////////// eye

    @Volatile var bufferListEye: BufferListEye? = null

    @AnyThread fun notifyBuffersChanged() {
        bufferListEye?.onBuffersChanged()
    }

    // process all open buffers and, if specified, notify them of the change
    // todo make sense of this
    @JvmStatic @MainThread fun onGlobalPreferencesChanged(numberChanged: Boolean) {
        buffers.filter { it.isOpen }.forEach { it.onGlobalPreferencesChanged(numberChanged) }
    }

    /////////////////////////////////////////////////////////////////////////////////////////// misc

    @JvmStatic @AnyThread fun sortOpenBuffersByBuffers(pointers: ArrayList<Long>?) {
        val bufferToNumber = LongSparseArray<Int>()
        buffers.forEach { bufferToNumber.put(it.pointer, it.number) }
        pointers?.sortWith { l, r -> bufferToNumber[l, -1] - bufferToNumber[r, -1] }
    }

    @JvmStatic @MainThread fun hasData() = buffers.size > 0

    @MainThread fun getNextHotBuffer() = buffers.firstOrNull { it.hotCount > 0 }

    val hotBufferCount: Int @MainThread get() = buffers.count { it.hotCount > 0 }

    ////////////////////////////////////////////////////////////////////////////////////////////////
    /////////////////////////////////////////////////////////////////////////////////////// requests
    ////////////////////////////////////////////////////////////////////////////////////////////////

    @JvmStatic @AnyThread fun syncHotlist() {
        //SendMessageEvent.fire(LastReadLineSpec.request + "\n" + HotlistSpec.request)
        SendMessageEvent.fire(HotlistSpec.request)
    }

    // if optimizing traffic, sync hotlist to make sure the number of unread messages is correct
    // syncHotlist parameter is used to avoid synchronizing hotlist several times in a row when
    // restoring open buffers.
    // todo simplify
    @AnyThread fun syncBuffer(buffer: Buffer, syncHotlist: Boolean) {
        if (!P.optimizeTraffic) return
        SendMessageEvent.fire("sync ${buffer.pointer.as0x}")
        if (syncHotlist) syncHotlist()
    }

    @AnyThread fun desyncBuffer(buffer: Buffer) {
        if (!P.optimizeTraffic) return
        SendMessageEvent.fire("desync ${buffer.pointer.as0x}")
    }

    @MainThread fun requestLinesForBuffer(pointer: Long, numberOfLines: Int) {
        val id = addOneOffMessageHandler(LineListingHandler(pointer))
        lineRequests[pointer] = id
        SendMessageEvent.fire(LineSpec.makeLastLinesRequest(id, pointer, numberOfLines))
    }

    @MainThread fun requestNicklistForBuffer(pointer: Long) {
        //SendMessageEvent.fire(NickSpec.makeNicklistRequest(pointer))
    }

    ////////////////////////////////////////////////////////////////////////////////////////////////
    ////////////////////////////////////////////////////////////////////////////////////////////////
    /////////////////////////////////////////////////////////////////////// default message handlers
    ////////////////////////////////////////////////////////////////////////////////////////////////
    ////////////////////////////////////////////////////////////////////////////////////////////////

    fun interface RelayObjectHandler<T : RelayObject> {
        fun handleMessage(obj: T, id: String)
    }

    private class PendingBuffer {
        val lines = mutableListOf<Line>()
        var inFlight = 0
        var failed = false
    }

    private val pendingBuffers = mutableMapOf<Long, PendingBuffer>()
    private val lineRequests = ConcurrentHashMap<Long, String>()

    private fun queueLine(pointer: Long, line: Line) {
        val pending = pendingBuffers.getOrPut(pointer) { PendingBuffer() }
        if (pending.lines.none { it.pointer == line.pointer }) pending.lines.add(line)
        if (pending.failed) showPendingPlaceholder(pointer, pending)
        requestPendingBuffer(pointer, pending)
    }

    private fun showPendingPlaceholder(pointer: Long, pending: PendingBuffer) {
        findByPointerNoWarn(pointer)?.let { Hotlist.reportMissingHotLines(it, pending.lines) }
    }

    private fun requestPendingBuffer(pointer: Long, pending: PendingBuffer) {
        if (!authenticated || pending.inFlight != 0 || pending.failed || pending.lines.isEmpty()) return
        pending.inFlight = pending.lines.size
        val id = addOneOffMessageHandler<RelayObject> { obj, _ ->
            // resolved meanwhile by a buffer listing
            if (pendingBuffers[pointer] !== pending) return@addOneOffMessageHandler
            val entry = (obj as? BufferList)?.singleOrNull()
            if (entry == null || entry.pointer != pointer) {
                val detail = if (obj is ApiError) "${obj.code} ${obj.message}" else "invalid response"
                warn { "could not retrieve buffer $pointer: $detail; will retry on next buffer listing" }
                pending.inFlight = 0
                pending.failed = true
                showPendingPlaceholder(pointer, pending)
            } else {
                val buffer = findByPointerNoWarn(pointer) ?: BufferSpec(entry)
                    .toBuffer(openWhileRunning = true).also { buffers.add(it) }
                BufferSpec(entry).updateBuffer(buffer)
                val count = pending.inFlight
                val ready = pending.lines.take(count)
                pending.lines.subList(0, count).clear()
                pending.inFlight = 0
                addPendingLines(buffer, ready)
                notifyBuffersChanged()
                if (pending.lines.isEmpty()) pendingBuffers.remove(pointer)
                else requestPendingBuffer(pointer, pending)
            }
        }
        SendMessageEvent.fire(buildJsonObject {
            put("request", "GET /api/buffers/$pointer?colors=weechat")
            put("request_id", id)
        }.toString())
    }

    private fun addPendingLines(buffer: Buffer, lines: List<Line>) {
        lines.forEach {
            buffer.addLineBottom(it, avoidDuplicateLine = true)
            buffer.onLineAdded()
        }
        Hotlist.discardMissingHotLines(buffer.pointer, lines)
    }

    // a buffer listing has fresh metadata for every buffer, so it resolves all pending lines
    private fun resolvePendingBuffers(listed: List<Buffer>) {
        pendingBuffers.forEach { (pointer, pending) ->
            val buffer = listed.firstOrNull { it.pointer == pointer }
            if (buffer != null) addPendingLines(buffer, pending.lines)
            else Hotlist.discardMissingHotLines(pointer, pending.lines)
        }
        pendingBuffers.clear()
    }

    private fun setupDefaultMessageHandlers() {
        ////////////////////////////////////////////////////////////////////////////////////////////
        //////////////////////////////////////////////////////////////////////////////// buffer list
        ////////////////////////////////////////////////////////////////////////////////////////////

        addMessageHandler<BufferList>("listbuffers") { obj, _ ->
            val oldBuffers = this.buffers
            val buffers = CopyOnWriteArrayList<Buffer>()

            obj.forEach { entry ->
                val spec = BufferSpec(entry)
                val buffer = findByPointerNoWarn(spec.pointer)?.also { spec.updateBuffer(it) }
                    ?: spec.toBuffer(openWhileRunning = false)
                buffers.add(buffer)
            }

            this.buffers = buffers
            resolvePendingBuffers(buffers)
            oldBuffers.filterNot { old -> buffers.any { it.pointer == old.pointer } }
                .forEach { it.onBufferClosed() }

            if (foreground) {
                buffers.filter { it in oldBuffers }.forEach { buffer ->
                    Weechat.runOnMainThread {
                        if (shouldRefreshLines(buffer)) buffer.refreshAfterSync()
                    }
                }
            }

            notifyBuffersChanged()
            Hotlist.makeSureHotlistDoesNotContainInvalidBuffers()
        }

        addMessageHandler<BufferList>("_buffer_opened") { obj, _ ->
            obj.forEach { entry ->
                val buffer = BufferSpec(entry).toBuffer(openWhileRunning = true)
                buffers.add(buffer)
            }

            notifyBuffersChanged()  // todo this wasn't present before -- why?
        }

        addMessageHandler<BufferList>("renumber") { obj, _ ->
            obj.forEachExistingBuffer { spec, buffer ->
                val number = spec.number

                if (buffer.number != number) {
                    buffer.update { this.number = number }
                }
            }

            notifyBuffersChanged()
            Hotlist.makeSureHotlistDoesNotContainInvalidBuffers()   // todo needed?
        }


        addMessageHandler<BufferList>("_buffer_renamed") { obj, _ ->
            obj.forEachExistingBuffer { spec, buffer ->
                buffer.update { fullName = spec.fullName; shortName = spec.shortName }
            }

            notifyBuffersChanged()
        }


        addMessageHandler<BufferList>("_buffer_title_changed") { obj, _ ->
            obj.forEachExistingBuffer { spec, buffer ->
                buffer.update { title = spec.title }
            }

            notifyBuffersChanged()
        }


        addMessageHandler<BufferList>("_buffer_localvar_added", "_buffer_localvar_changed", "_buffer_localvar_removed") {
                obj, _ ->
            obj.forEachExistingBuffer { spec, buffer ->
                buffer.update { type = spec.type }
            }

            notifyBuffersChanged()
        }


        addMessageHandler<BufferList>("_buffer_moved", "_buffer_merged") { _, _ ->
            SendMessageEvent.fire(BufferSpec.renumberRequest)
        }


        addMessageHandler<BufferList>("_buffer_hidden", "_buffer_unhidden") { obj, id ->
            val hidden = id == "_buffer_hidden"

            obj.forEachExistingBuffer { _, buffer ->
                buffer.update { this.hidden = hidden  }
            }

            notifyBuffersChanged()
        }


        addMessageHandler<BufferList>("_buffer_closing") { obj, _ ->
            obj.forEachExistingBuffer { _, buffer ->
                buffers.remove(buffer)
                buffer.onBufferClosed()
            }

            notifyBuffersChanged()
        }


        addMessageHandler<Infolist>("options") { obj, _ ->
            OptionsSpec.init(obj)
        }

        addMessageHandler<Infolist>("_option_changed") { obj, _ ->
            OptionsSpec.init(obj)
        }

        ////////////////////////////////////////////////////////////////////////////////////////////
        //////////////////////////////////////////////////////////////////////////////////// hotlist
        ////////////////////////////////////////////////////////////////////////////////////////////

        var lastHotlistUpdateTime = 0L

        /*
        addMessageHandler<Hdata>("last_read_lines") { obj, _ ->
            val bufferToLastReadLine = LongSparseArray<Long>().apply {
                obj.forEach { entry ->
                    val spec = LastReadLineSpec(entry)
                    put(spec.bufferPointer, spec.linePointer)
                }
            }
            buffers.forEach { buffer ->
                buffer.updateServerReadMarker(bufferToLastReadLine[buffer.pointer, LINE_MISSING])
            }
        }

        addMessageHandler<Hdata>("last_lines") { obj, _ ->
            class PointerPair(var lastPointer: Long? = null, var lastVisiblePointer: Long? = null)

            val bufferToPointers = mutableMapOf<Long, PointerPair>()

            obj.forEach { entry ->      // last lines com first
                val spec = LastLinesSpec(entry)
                val pair = bufferToPointers.getOrPut(spec.bufferPointer) { PointerPair() }
                val linePointer = spec.linePointer
                if (pair.lastPointer == null) pair.lastPointer = linePointer
                if (pair.lastVisiblePointer == null && spec.visible) pair.lastVisiblePointer = linePointer
            }

            bufferToPointers.forEach { (bufferPointer, pair) ->
                findByPointer(bufferPointer)?.updateLastLineInfo(
                        pair.lastPointer, pair.lastVisiblePointer)
            }
        }
        */

        addMessageHandler<com.ubergeek42.weechat.Hotlists>("hotlist") { obj, _ ->
            val bufferToHotlistSpec = LongSparseArray<HotlistSpec>()

            obj.forEach { entry ->
                val spec = HotlistSpec(entry)
                bufferToHotlistSpec.put(spec.bufferPointer, spec)
            }

            val now = System.currentTimeMillis()
            val timeSinceLastHotlistUpdate = now - lastHotlistUpdateTime
            lastHotlistUpdateTime = now

            buffers.forEach { buffer ->
                val spec: HotlistSpec? = bufferToHotlistSpec[buffer.pointer]
                val hotMessagesInvalid = buffer.updateHotlist(
                        newHighlights = spec?.highlights ?: 0,
                        newUnreads = spec?.unreads ?: 0,
                        timeSinceLastHotlistUpdate = timeSinceLastHotlistUpdate)
                Hotlist.adjustHotListForBuffer(buffer, hotMessagesInvalid)
            }

            notifyBuffersChanged()
        }

        ////////////////////////////////////////////////////////////////////////////////////////////
        ////////////////////////////////////////////////////////////////////////////////////// nicks
        ////////////////////////////////////////////////////////////////////////////////////////////

        /*
        addMessageHandler<Hdata>("nicklist", "_nicklist") { obj, _ ->
            val updates = mutableMapOf<Long, MutableList<Nick>>()

            obj.forEach { entry ->
                val spec = NickSpec(entry)
                val nicks = updates.getOrPut(spec.bufferPointer) { mutableListOf() }

                if (spec.visible && !spec.group) {
                    nicks.add(spec.toNick())
                }
            }

            // before, onNicksListed() was only called on id == nicklist
            updates.forEach { (bufferPointer, nicks) ->
                findByPointer(bufferPointer)?.onNicksListed(nicks)
            }
        }

        addMessageHandler<Hdata>("_nicklist_diff") { obj, _ ->
            var buffer: Buffer? = null

            obj.forEach { entry ->
                val spec = NickSpec(entry)
                val bufferPointer = spec.bufferPointer

                if (buffer?.pointer != bufferPointer) {
                    buffer = findByPointer(bufferPointer)
                }

                buffer?.run {
                    when (NickDiffSpec(entry).command) {
                        ADD -> addNick(spec.toNick())
                        UPDATE -> updateNick(spec.toNick())
                        REMOVE -> removeNick(spec.pointer)
                    }
                }
            }
        }

         */

        ////////////////////////////////////////////////////////////////////////////////////////////
        ////////////////////////////////////////////////////////////////////////////////////// lines
        ////////////////////////////////////////////////////////////////////////////////////////////

        addMessageHandler<LineList>("_buffer_line_added") { obj, _ ->
            obj.forEach { entry ->
                val spec = LineSpec(entry)
                val buffer = findByPointerNoWarn(spec.bufferPointer)
                val line = spec.toLine()
                if (refreshingEvents || buffer == null || pendingBuffers.containsKey(spec.bufferPointer)) {
                    queueLine(spec.bufferPointer, line)
                } else {
                    buffer.addLineBottom(line)
                    buffer.onLineAdded()
                }
            }
        }

        addMessageHandler<BufferList>("_buffer_cleared") { obj, _ ->
            obj.forEachExistingBuffer { _, buffer ->
                buffer.onLinesCleared()
            }
        }

        addMessageHandler<LineList>("_buffer_line_data_changed") { obj, _ ->
            if (!P.handleBufferLineDataChanged) return@addMessageHandler

            obj.forEach { entry ->
                val spec = LineSpec(entry)
                findByPointer(spec.bufferPointer)?.let { buffer ->
                    buffer.replaceLine(spec.toLine())
                    buffer.onLinesListed()
                }
            }
        }
    }

    @JvmStatic fun clearPrecomputedLayoutsEtcForAllBuffers() {
        buffers.forEach { it.clearPrecomputedLayoutsEtc() }
    }
    @Synchronized private fun shouldRefreshLines(buffer: Buffer): Boolean =
        authenticated && foreground && buffers.any { it === buffer }

    private class LineListingHandler(private val bufferPointer: Long) : RelayObjectHandler<LineList> {
        override fun handleMessage(obj: LineList, id: String) {
            if (!lineRequests.remove(bufferPointer, id)) return
            findByPointer(bufferPointer)?.let { buffer ->
                val newLines = ArrayList<Line>(obj.count())

                obj.forEach { entry ->
                    newLines.add(LineSpec(entry).toLine())
                }

                buffer.replaceLines(newLines)
                buffer.onLinesListed()
            }
        }
    }
}

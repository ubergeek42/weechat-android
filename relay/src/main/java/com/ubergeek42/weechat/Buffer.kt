package com.ubergeek42.weechat

import com.ubergeek42.weechat.relay.protocol.BufferBody
import com.ubergeek42.weechat.relay.protocol.HdataEntry

class Buffer {
    val pointer: Long
    val number: Int
    val fullName: String
    val shortName: String?
    val title: String?
    val notify: Int?
    val localVariables: Map<String, String>?
    val hidden: Boolean
    val dayChange: Boolean
    val lastReadLineId: Long?

    constructor(entry: HdataEntry) {
        pointer = entry.pointerLong
        number = entry.getInt("number")!!
        fullName = entry.getString("full_name")!!
        shortName = entry.getStringOrNull("short_name")
        title = entry.getStringOrNull("title")
        notify = entry.getIntOrNull("notify")
        localVariables = null
        hidden = entry.getIntOrNull("hidden") == 1
        dayChange = entry.getStringOrNull("day_change") == "on"
        lastReadLineId = null
    }

    constructor(entry: BufferBody) {
        pointer = entry.id
        number = entry.number
        fullName = entry.name
        shortName = entry.shortName
        title = entry.title
        notify = when (entry.notify) {
            "none" -> 0
            "highlight" -> 1
            "message" -> 2
            "all" -> 3
            else -> null
        }
        localVariables = entry.localVariables
        hidden = entry.hidden
        dayChange = entry.dayChange
        lastReadLineId = entry.lastReadLineId
    }
}

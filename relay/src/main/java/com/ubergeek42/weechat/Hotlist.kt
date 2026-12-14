package com.ubergeek42.weechat

import com.ubergeek42.weechat.relay.protocol.HdataEntry
import com.ubergeek42.weechat.relay.protocol.HotlistBody
import com.ubergeek42.weechat.relay.protocol.RelayObject

class Hotlist : RelayObject {
    val bufferId: Long
    val unreads: Int        // chat messages & private messages
    val highlights: Int     // highlights

    constructor(entry: HdataEntry) {
        bufferId = 0
        unreads = 0
        highlights = 0
    }

    constructor(entry: HotlistBody) {
        bufferId = entry.bufferId
        unreads = entry.count[1] + entry.count[2]
        highlights = entry.count[3]
    }
}

class Hotlists(hotlists: List<Hotlist>) : RelayObject(), List<Hotlist> by hotlists {
}

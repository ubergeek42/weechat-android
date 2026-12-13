package com.ubergeek42.weechat.relay.protocol

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class ApiDataTest {
    @Test fun `decode a single private buffer`() {
        val data = Json.decodeFromString(PayloadSerializer, """
            {
              "code": 200, "request_id": "42", "body_type": "buffer",
              "body": {
                "id": 1709932823649069, "name": "irc.server.alice", "short_name": "alice",
                "number": 2, "hidden": false, "title": "", "notify": "message",
                "local_variables": {"type": "private"}, "last_read_line_id": -1
              }
            }
        """.trimIndent())

        assertEquals("42", data.requestIdOrEventName())
        val buffer = (data.toRelayObject() as BufferList).single()
        assertEquals(1709932823649069L, buffer.pointer)
        assertEquals(2, buffer.notify)
        assertEquals("private", buffer.localVariables?.get("type"))
    }

    @Test fun `unknown buffer notify level falls back to default`() {
        val data = Json.decodeFromString(PayloadSerializer, """
            {"code": 200, "request_id": "42", "body_type": "buffer",
             "body": {"id": 1, "name": "core.weechat", "short_name": "weechat", "number": 1,
                      "hidden": false, "title": "", "notify": "future", "local_variables": {},
                      "last_read_line_id": -1}}
        """.trimIndent())
        assertEquals(null, (data.toRelayObject() as BufferList).single().notify)
    }

    @Test fun `preserve lookup errors and sync acknowledgements`() {
        val error = Json.decodeFromString(PayloadSerializer, """
            {"code": 404, "message": "Not Found", "request_id": "lookup",
             "body_type": null, "body": {"error": "Buffer not found"}}
        """.trimIndent())
        assertEquals("lookup", error.requestIdOrEventName())
        assertEquals(404, assertInstanceOf(ApiError::class.java, error.toRelayObject()).code)

        val sync = Json.decodeFromString(PayloadSerializer, """
            {"code": 204, "message": "No Content", "request_id": "sync",
             "body_type": null, "body": null}
        """.trimIndent())
        assertEquals("sync", sync.requestIdOrEventName())
    }

    @Test fun `decode a notified line event`() {
        val data = Json.decodeFromString(PayloadSerializer, """
            {"code": 0, "event_name": "buffer_line_added", "buffer_id": 123,
             "body_type": "line", "body": {
               "id": 456, "date": "2024-01-07T08:54:00Z", "displayed": true,
               "highlight": true, "notify_level": 2, "prefix": "alice",
               "message": "hello", "tags": ["notify_private"]
             }}
        """.trimIndent())
        assertEquals("_buffer_line_added", data.requestIdOrEventName())
        val line = (data.toRelayObject() as LineList).single()
        assertEquals(123L, line.bufferPointer)
        assertEquals(456L, line.id)
    }
}

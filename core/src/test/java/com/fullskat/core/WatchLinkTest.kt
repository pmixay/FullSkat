package com.fullskat.core

import com.fullskat.core.link.WatchLink
import com.fullskat.core.net.Device
import com.fullskat.core.net.ModelInfo
import com.fullskat.core.net.Session
import com.fullskat.core.net.User
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The phone-to-watch link messages survive the trip and refuse what they cannot use. */
class WatchLinkTest {
    @Test fun grantRoundTrip() {
        val session = Session(
            token = "wtok", serverName = "FullSkat", user = User("u_1", "u-1"), device = Device("w", "watch", "Galaxy Watch7"),
            info = ModelInfo(model = "gpt-6.1-terra", models = listOf("gpt-6.1-terra", "gpt-6-luna")),
        )
        val grant = WatchLink.Grant(ServerEndpoint("https://1.2.3.4:8443", "ab".repeat(32)), session)
        val back = WatchLink.grant(WatchLink.grantBytes(grant))!!
        assertEquals(grant.endpoint, back.endpoint)
        assertEquals("wtok", back.session.token)
        assertEquals(session.device, back.session.device)
        assertEquals(session.info.models, back.session.info.models)
        val noPin = WatchLink.Grant(ServerEndpoint("https://skat.example.com"), session)
        assertNull(WatchLink.grant(WatchLink.grantBytes(noPin))!!.endpoint.pin)
    }

    @Test fun brokenMessagesAreRefused() {
        assertNull(WatchLink.grant("{}".toByteArray()))
        assertNull(WatchLink.grant("""{"url":"http://x","token":"t","user":{},"device":{}}""".toByteArray())) // HTTPS only
        assertNull(WatchLink.request("""{"device_id":""}""".toByteArray()))
        assertEquals(WatchLink.Request("w1", "Watch"), WatchLink.request(WatchLink.requestBytes(WatchLink.Request("w1", "Watch"))))
        assertEquals(WatchLink.Request("w1", "Watch", false), WatchLink.request(WatchLink.requestBytes(WatchLink.Request("w1", "Watch", false))))
        // older watches send no signed_in at all
        assertEquals(null, WatchLink.request("""{"device_id":"w1","device_name":"Watch"}""".toByteArray())!!.signedIn)
        assertEquals(WatchLink.Errors.SERVER, WatchLink.error("nope".toByteArray()))
        assertEquals(WatchLink.Errors.SIGNED_OUT, WatchLink.error(WatchLink.errorBytes(WatchLink.Errors.SIGNED_OUT)))
    }
}

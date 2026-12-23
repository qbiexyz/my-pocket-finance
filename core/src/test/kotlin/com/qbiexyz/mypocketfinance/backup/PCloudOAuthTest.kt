package com.qbiexyz.mypocketfinance.backup

import okhttp3.HttpUrl.Companion.toHttpUrl
import kotlin.test.*

class PCloudOAuthTest {
    private val redirect = "pcloud-oauth://com.example.test"
    private val challenge = PCloudOAuth.newState()
    private val data = "state=$challenge&access_token=synthetic%2Btoken&uid=99&hostname=api.pcloud.com&locationid=1&token_type=bearer"

    private fun parse(value: String) = PCloudOAuth.parseCallback(value, redirect, challenge)

    @Test fun onlyPublicParametersAreSentToAuthorizeAndCallbackIsRegionBound() {
        val next = PCloudOAuth.newState()
        assertNotEquals(challenge, next)
        assertTrue(Regex("[a-zA-Z0-9_-]{43}").matches(next))
        val url = PCloudOAuth.authorizeUrl("client-123", redirect, challenge).toHttpUrl()
        assertEquals("https", url.scheme)
        assertEquals("my.pcloud.com", url.host)
        assertEquals("/oauth2/authorize", url.encodedPath)
        assertEquals(setOf("client_id", "response_type", "redirect_uri", "state"), url.queryParameterNames)
        assertEquals("token", url.queryParameter("response_type"))
        assertEquals(redirect, url.queryParameter("redirect_uri"))
        assertEquals(challenge, url.queryParameter("state"))
        val us = parse("$redirect#$data")
        assertEquals(99L, us.userId)
        assertEquals("synthetic+token", us.token)
        assertFalse(us.toString().contains(us.token))
        val eu = parse("$redirect/#$data".replace("locationid=1", "locationid=2")
            .replace("api.pcloud.com", "eapi.pcloud.com").replace("&uid=", "&userid="))
        assertEquals("eapi.pcloud.com", eu.host)
    }

    @Test fun callbackMustMatchExactlyAndFailuresNeverIncludeRawSecrets() {
        val actual = "$redirect#$data"
        for (bad in listOf(
            "$redirect?$data", "$redirect?error=1#$data", "$redirect/any#$data",
            "$redirect.evil#$data", "$redirect@com.example.test#$data", "$redirect:123#$data",
            "$actual&state=$challenge", "$actual&user%69d=33", "$actual&error=access_denied",
            actual.replace(challenge, "other"), actual.replace("token=synthetic", "token=%0asynthetic"),
            actual.replace("uid=99", "uid=-1"), actual.replace("locationid=1", "locationid=2"),
            actual.replace("api.pcloud.com", "api.pcloud.com.other"), actual.replace("bearer", "code"),
            actual.replace("%2B", "%xx"), actual.replace("&uid=99", ""), actual + "x".repeat(8192)
        )) {
            val error = assertFailsWith<CloudException> { parse(bad) }
            assertFalse(error.toString().contains("synthetic"))
            assertNull(error.cause)
        }
        assertFailsWith<CloudException> { PCloudOAuth.authorizeUrl("client", "https://other.test", challenge) }
        assertFailsWith<CloudException> { PCloudOAuth.authorizeUrl("", redirect, challenge) }
        assertFailsWith<CloudException> { PCloudOAuth.authorizeUrl("client", redirect, "") }
        assertFailsWith<CloudException> { PCloudSession(1L, 4, "bad") }
    }
}

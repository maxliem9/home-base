package com.homebase

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** #654: per-user token version — password change and "Überall abmelden" revoke existing sessions. */
class TokenRevocationRouteTest {

    private suspend fun ApplicationTestBuilder.tokenFor(username: String, password: String): String =
        Json.parseToJsonElement(
            client.post("/api/v1/auth/login") {
                contentType(ContentType.Application.Json)
                setBody("""{"username":"$username","password":"$password"}""")
            }.bodyAsText(),
        ).jsonObject["token"]!!.jsonPrimitive.content

    private suspend fun ApplicationTestBuilder.me(token: String): HttpStatusCode =
        client.get("/api/v1/users") { bearerAuth(token) }.status

    @Test
    fun `password change revokes old tokens and returns a working new one`() = testApplication {
        configureTestApplication()
        val deviceA = tokenFor("alice", "password123")
        val deviceB = tokenFor("alice", "password123")
        val bob = tokenFor("bob", "password456")

        val res = client.put("/api/v1/users/me/password") {
            bearerAuth(deviceA); contentType(ContentType.Application.Json)
            setBody("""{"currentPassword":"password123","newPassword":"brandneu-99"}""")
        }
        assertEquals(HttpStatusCode.OK, res.status)
        val fresh = Json.parseToJsonElement(res.bodyAsText()).jsonObject["token"]!!.jsonPrimitive.content
        assertNotEquals(deviceA, fresh)

        assertEquals(HttpStatusCode.Unauthorized, me(deviceA), "the changing device's old token is revoked")
        assertEquals(HttpStatusCode.Unauthorized, me(deviceB), "other devices are signed out")
        assertEquals(HttpStatusCode.OK, me(fresh), "the returned token keeps this device signed in")
        assertEquals(HttpStatusCode.OK, me(bob), "the other user is untouched")
    }

    @Test
    fun `logout-all revokes every session of the user, a new login works`() = testApplication {
        configureTestApplication()
        val deviceA = tokenFor("alice", "password123")
        val deviceB = tokenFor("alice", "password123")

        assertEquals(HttpStatusCode.NoContent, client.post("/api/v1/users/me/logout-all") { bearerAuth(deviceA) }.status)

        assertEquals(HttpStatusCode.Unauthorized, me(deviceA))
        assertEquals(HttpStatusCode.Unauthorized, me(deviceB))
        assertEquals(HttpStatusCode.OK, me(tokenFor("alice", "password123")))
    }

    @Test
    fun `logout-all without a token returns 401`() = testApplication {
        configureTestApplication()
        assertEquals(HttpStatusCode.Unauthorized, client.post("/api/v1/users/me/logout-all").status)
    }

    /** A token minted like before #654 (no "tv" claim) with the test config's secret/issuer/audience. */
    private fun legacyToken(username: String) = JWT.create()
        .withAudience("homebase-users").withIssuer("homebase")
        .withClaim("username", username)
        .sign(Algorithm.HMAC256("test-secret-key-for-testing-only"))

    @Test
    fun `a legacy token without the version claim counts as version 0 — until the first revocation`() = testApplication {
        configureTestApplication()
        val legacy = legacyToken("alice")
        assertEquals(HttpStatusCode.OK, me(legacy), "rollout must not log anyone out")

        client.post("/api/v1/users/me/logout-all") { bearerAuth(legacy) }
        assertEquals(HttpStatusCode.Unauthorized, me(legacy))
    }

    @Test
    fun `a token for an unknown user is rejected`() = testApplication {
        configureTestApplication()
        assertEquals(HttpStatusCode.Unauthorized, me(legacyToken("mallory")))
    }
}

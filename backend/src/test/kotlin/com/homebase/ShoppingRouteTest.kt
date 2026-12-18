package com.homebase

import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShoppingRouteTest {

    private suspend fun ApplicationTestBuilder.loginAndGetToken(
        username: String = "alice",
        password: String = "password123",
    ): String {
        val response = client.post("/api/v1/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"username":"$username","password":"$password"}""")
        }
        return Json.parseToJsonElement(response.bodyAsText())
            .jsonObject["token"]!!.jsonPrimitive.content
    }

    @Test
    fun `GET shopping without token returns 401`() = testApplication {
        configureTestApplication()

        val response = client.get("/api/v1/shopping")
        assertEquals(HttpStatusCode.Unauthorized, response.status)
    }

    @Test
    fun `GET shopping with token returns empty list initially`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()

        val response = client.get("/api/v1/shopping") { bearerAuth(token) }

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(Json.parseToJsonElement(response.bodyAsText()).jsonArray.isEmpty())
    }

    @Test
    fun `POST shopping creates unchecked item`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()

        val response = client.post("/api/v1/shopping") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Milch"}""")
        }

        assertEquals(HttpStatusCode.Created, response.status)
        val body = Json.parseToJsonElement(response.bodyAsText()).jsonObject
        assertEquals("Milch", body["name"]?.jsonPrimitive?.content)
        assertFalse(body["checked"]!!.jsonPrimitive.boolean)
        assertEquals("alice", body["createdBy"]?.jsonPrimitive?.content)
    }

    @Test
    fun `POST shopping with a client id is idempotent - a replay returns the stored item, no duplicate`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()
        val clientId = "7f1c2e9a-5b8d-4c3e-9a10-2b6f4d8e1c55"

        val first = client.post("/api/v1/shopping") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Milch","id":"$clientId"}""")
        }
        assertEquals(HttpStatusCode.Created, first.status)
        assertEquals(clientId, Json.parseToJsonElement(first.bodyAsText()).jsonObject["id"]?.jsonPrimitive?.content)

        // Offline queue retry whose first response was lost: same id again → 200 with the stored row.
        val replay = client.post("/api/v1/shopping") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Milch","id":"$clientId"}""")
        }
        assertEquals(HttpStatusCode.OK, replay.status)
        assertEquals(clientId, Json.parseToJsonElement(replay.bodyAsText()).jsonObject["id"]?.jsonPrimitive?.content)

        val all = Json.parseToJsonElement(client.get("/api/v1/shopping") { bearerAuth(token) }.bodyAsText()).jsonArray
        assertEquals(1, all.size)
    }

    @Test
    fun `POST shopping with a malformed client id returns 400`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()

        val response = client.post("/api/v1/shopping") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Milch","id":"not-a-uuid"}""")
        }

        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    @Test
    fun `POST shopping with blank name returns 400`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()

        val response = client.post("/api/v1/shopping") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"   "}""")
        }

        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    @Test
    fun `POST shopping stores a free-text quantity`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()

        val response = client.post("/api/v1/shopping") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Mehl","quantity":"500 g"}""")
        }

        assertEquals(HttpStatusCode.Created, response.status)
        val body = Json.parseToJsonElement(response.bodyAsText()).jsonObject
        assertEquals("Mehl", body["name"]?.jsonPrimitive?.content)
        assertEquals("500 g", body["quantity"]?.jsonPrimitive?.content)
    }

    @Test
    fun `PUT shopping sets quantity and note, then clears them with empty strings`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()

        val id = client.post("/api/v1/shopping") {
            bearerAuth(token); contentType(ContentType.Application.Json); setBody("""{"name":"Eier"}""")
        }.let { Json.parseToJsonElement(it.bodyAsText()).jsonObject["id"]!!.jsonPrimitive.content }

        val set = client.put("/api/v1/shopping/$id") {
            bearerAuth(token); contentType(ContentType.Application.Json)
            setBody("""{"quantity":"10er","note":"im roten Glas"}""")
        }
        assertEquals(HttpStatusCode.OK, set.status)
        val setBody = Json.parseToJsonElement(set.bodyAsText()).jsonObject
        assertEquals("10er", setBody["quantity"]?.jsonPrimitive?.content)
        assertEquals("im roten Glas", setBody["note"]?.jsonPrimitive?.content)

        // empty string clears; omitted field (name only) leaves them as-is would be null after clear
        val cleared = client.put("/api/v1/shopping/$id") {
            bearerAuth(token); contentType(ContentType.Application.Json)
            setBody("""{"quantity":"","note":""}""")
        }
        assertEquals(HttpStatusCode.OK, cleared.status)
        val clearedBody = Json.parseToJsonElement(cleared.bodyAsText()).jsonObject
        // encodeDefaults=false: a null quantity/note is omitted from the payload
        assertNull(clearedBody["quantity"])
        assertNull(clearedBody["note"])
    }

    @Test
    fun `PUT shopping sets an icon override, then clears it with an empty string`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()

        val id = client.post("/api/v1/shopping") {
            bearerAuth(token); contentType(ContentType.Application.Json); setBody("""{"name":"Feta"}""")
        }.let { Json.parseToJsonElement(it.bodyAsText()).jsonObject["id"]!!.jsonPrimitive.content }

        // Set a manual svg-basename override (#508).
        val set = client.put("/api/v1/shopping/$id") {
            bearerAuth(token); contentType(ContentType.Application.Json); setBody("""{"icon":"meatloaf"}""")
        }
        assertEquals(HttpStatusCode.OK, set.status)
        assertEquals("meatloaf", Json.parseToJsonElement(set.bodyAsText()).jsonObject["icon"]?.jsonPrimitive?.content)

        // Empty string clears the override (#511): icon becomes null → omitted by encodeDefaults=false.
        val cleared = client.put("/api/v1/shopping/$id") {
            bearerAuth(token); contentType(ContentType.Application.Json); setBody("""{"icon":""}""")
        }
        assertEquals(HttpStatusCode.OK, cleared.status)
        assertNull(Json.parseToJsonElement(cleared.bodyAsText()).jsonObject["icon"])
    }

    @Test
    fun `PUT shopping omitting icon leaves the existing override unchanged`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()

        val id = client.post("/api/v1/shopping") {
            bearerAuth(token); contentType(ContentType.Application.Json); setBody("""{"name":"Gouda"}""")
        }.let { Json.parseToJsonElement(it.bodyAsText()).jsonObject["id"]!!.jsonPrimitive.content }

        client.put("/api/v1/shopping/$id") {
            bearerAuth(token); contentType(ContentType.Application.Json); setBody("""{"icon":"cheese"}""")
        }
        // A PUT that touches only the name must not wipe the override (null = unchanged).
        val updated = client.put("/api/v1/shopping/$id") {
            bearerAuth(token); contentType(ContentType.Application.Json); setBody("""{"name":"Junger Gouda"}""")
        }
        assertEquals(HttpStatusCode.OK, updated.status)
        assertEquals("cheese", Json.parseToJsonElement(updated.bodyAsText()).jsonObject["icon"]?.jsonPrimitive?.content)
    }

    @Test
    fun `PUT shopping omitting quantity leaves the existing value unchanged`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()

        val id = client.post("/api/v1/shopping") {
            bearerAuth(token); contentType(ContentType.Application.Json); setBody("""{"name":"Mehl","quantity":"500 g"}""")
        }.let { Json.parseToJsonElement(it.bodyAsText()).jsonObject["id"]!!.jsonPrimitive.content }

        // PUT that touches only the name must not wipe the quantity (null = unchanged)
        val updated = client.put("/api/v1/shopping/$id") {
            bearerAuth(token); contentType(ContentType.Application.Json); setBody("""{"name":"Weizenmehl"}""")
        }
        assertEquals(HttpStatusCode.OK, updated.status)
        val body = Json.parseToJsonElement(updated.bodyAsText()).jsonObject
        assertEquals("Weizenmehl", body["name"]?.jsonPrimitive?.content)
        assertEquals("500 g", body["quantity"]?.jsonPrimitive?.content)
    }

    private suspend fun ApplicationTestBuilder.createList(token: String, name: String): String {
        val res = client.post("/api/v1/shopping/lists") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"$name"}""")
        }
        return Json.parseToJsonElement(res.bodyAsText()).jsonObject["id"]!!.jsonPrimitive.content
    }

    @Test
    fun `POST shopping with listId stores it`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()
        val listId = createList(token, "Wocheneinkauf")

        val response = client.post("/api/v1/shopping") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Äpfel","listId":"$listId"}""")
        }

        assertEquals(HttpStatusCode.Created, response.status)
        val body = Json.parseToJsonElement(response.bodyAsText()).jsonObject
        assertEquals("Äpfel", body["name"]?.jsonPrimitive?.content)
        assertEquals(listId, body["listId"]?.jsonPrimitive?.content)
    }

    @Test
    fun `POST shopping with unknown listId returns 400`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()

        val response = client.post("/api/v1/shopping") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"X","listId":"00000000-0000-0000-0000-999999999999"}""")
        }

        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    @Test
    fun `PUT shopping moves item between lists and can clear`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()
        val listId = createList(token, "Drogerie")

        val created = client.post("/api/v1/shopping") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Brot"}""")
        }
        val id = Json.parseToJsonElement(created.bodyAsText()).jsonObject["id"]!!.jsonPrimitive.content

        val assigned = client.put("/api/v1/shopping/$id") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Vollkornbrot","listId":"$listId"}""")
        }
        assertEquals(HttpStatusCode.OK, assigned.status)
        val body = Json.parseToJsonElement(assigned.bodyAsText()).jsonObject
        assertEquals("Vollkornbrot", body["name"]?.jsonPrimitive?.content)
        assertEquals(listId, body["listId"]?.jsonPrimitive?.content)

        val cleared = client.put("/api/v1/shopping/$id") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody("""{"listId":""}""")
        }
        val clearedList = Json.parseToJsonElement(cleared.bodyAsText()).jsonObject["listId"]
        assertTrue(clearedList == null || clearedList is JsonNull)
    }

    @Test
    fun `DELETE list removes its items`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()
        val listId = createList(token, "Baumarkt")
        client.post("/api/v1/shopping") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Schrauben","listId":"$listId"}""")
        }

        assertEquals(
            HttpStatusCode.NoContent,
            client.delete("/api/v1/shopping/lists/$listId") { bearerAuth(token) }.status,
        )
        assertTrue(
            Json.parseToJsonElement(
                client.get("/api/v1/shopping") { bearerAuth(token) }.bodyAsText()
            ).jsonArray.isEmpty()
        )
        assertTrue(
            Json.parseToJsonElement(
                client.get("/api/v1/shopping/lists") { bearerAuth(token) }.bodyAsText()
            ).jsonArray.isEmpty()
        )
    }

    @Test
    fun `PUT shopping checking item sets checkedAt`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()

        val created = client.post("/api/v1/shopping") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Butter"}""")
        }
        val id = Json.parseToJsonElement(created.bodyAsText()).jsonObject["id"]!!.jsonPrimitive.content

        val updated = client.put("/api/v1/shopping/$id") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody("""{"checked":true}""")
        }

        assertEquals(HttpStatusCode.OK, updated.status)
        val body = Json.parseToJsonElement(updated.bodyAsText()).jsonObject
        assertTrue(body["checked"]!!.jsonPrimitive.boolean)
        assertTrue(body["checkedAt"]?.jsonPrimitive?.content?.isNotBlank() == true)
    }

    @Test
    fun `PUT shopping unchecking item clears checkedAt`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()

        val created = client.post("/api/v1/shopping") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Käse"}""")
        }
        val id = Json.parseToJsonElement(created.bodyAsText()).jsonObject["id"]!!.jsonPrimitive.content

        client.put("/api/v1/shopping/$id") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody("""{"checked":true}""")
        }
        val unchecked = client.put("/api/v1/shopping/$id") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody("""{"checked":false}""")
        }

        val body = Json.parseToJsonElement(unchecked.bodyAsText()).jsonObject
        assertFalse(body["checked"]!!.jsonPrimitive.boolean)
        // checkedAt cleared: absent or explicit null, but never a leftover timestamp
        val checkedAt = body["checkedAt"]
        assertTrue(checkedAt == null || checkedAt is JsonNull)
    }

    @Test
    fun `PUT unknown shopping item returns 404`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()

        val response = client.put("/api/v1/shopping/00000000-0000-0000-0000-999999999999") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Ghost"}""")
        }

        assertEquals(HttpStatusCode.NotFound, response.status)
    }

    @Test
    fun `DELETE shopping removes item from list`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()

        val created = client.post("/api/v1/shopping") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Eier"}""")
        }
        val id = Json.parseToJsonElement(created.bodyAsText()).jsonObject["id"]!!.jsonPrimitive.content

        assertEquals(HttpStatusCode.NoContent, client.delete("/api/v1/shopping/$id") { bearerAuth(token) }.status)
        assertTrue(
            Json.parseToJsonElement(
                client.get("/api/v1/shopping") { bearerAuth(token) }.bodyAsText()
            ).jsonArray.isEmpty()
        )
    }

    @Test
    fun `DELETE unknown shopping item returns 404`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()

        val response = client.delete("/api/v1/shopping/00000000-0000-0000-0000-999999999999") {
            bearerAuth(token)
        }

        assertEquals(HttpStatusCode.NotFound, response.status)
    }

    @Test
    fun `GET shopping returns items from both users`() = testApplication {
        configureTestApplication()
        val aliceToken = loginAndGetToken("alice", "password123")
        val bobToken = loginAndGetToken("bob", "password456")

        client.post("/api/v1/shopping") {
            bearerAuth(aliceToken)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Alice's item"}""")
        }
        client.post("/api/v1/shopping") {
            bearerAuth(bobToken)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Bob's item"}""")
        }

        val items = Json.parseToJsonElement(
            client.get("/api/v1/shopping") { bearerAuth(aliceToken) }.bodyAsText()
        ).jsonArray
        assertEquals(2, items.size)
    }

    // ---- Batch add (recipe ingredients → list) ----

    private suspend fun ApplicationTestBuilder.batchAdd(token: String, body: String) =
        client.post("/api/v1/shopping/batch") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    private suspend fun ApplicationTestBuilder.itemNames(token: String): List<String> =
        Json.parseToJsonElement(client.get("/api/v1/shopping") { bearerAuth(token) }.bodyAsText())
            .jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }

    // #554: recipe ingredients are stored as bare name + quantity field, so batch tests assert the
    // (name, quantity) pair. encodeDefaults=false omits a null quantity, hence the null coalesce.
    private suspend fun ApplicationTestBuilder.itemNameQty(token: String): List<Pair<String, String?>> =
        Json.parseToJsonElement(client.get("/api/v1/shopping") { bearerAuth(token) }.bodyAsText())
            .jsonArray.map {
                it.jsonObject["name"]!!.jsonPrimitive.content to it.jsonObject["quantity"]?.jsonPrimitive?.content
            }

    @Test
    fun `POST shopping batch stores a bare name plus quantity field`() = testApplication {
        // #554: the batch path writes like the web quick-add — bare name + a separate quantity field —
        // instead of the old composite "200 g Mehl" label. Display stays identical on the clients.
        configureTestApplication()
        val token = loginAndGetToken()
        val listId = createList(token, "Wocheneinkauf")

        val res = batchAdd(token, """{"listId":"$listId","items":[{"name":"Mehl","amount":200,"unit":"g"},{"name":"Eier","amount":2}]}""")

        assertEquals(HttpStatusCode.OK, res.status)
        val body = Json.parseToJsonElement(res.bodyAsText()).jsonObject
        assertEquals(2, body["added"]!!.jsonPrimitive.int)
        assertEquals(0, body["merged"]!!.jsonPrimitive.int)
        val items = itemNameQty(token)
        assertTrue("Mehl" to "200 g" in items)
        assertTrue("Eier" to "2" in items)
    }

    @Test
    fun `POST shopping batch merges same name and unit by summing`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()
        val listId = createList(token, "Wocheneinkauf")
        batchAdd(token, """{"listId":"$listId","items":[{"name":"Mehl","amount":500,"unit":"g"}]}""")

        val res = batchAdd(token, """{"listId":"$listId","items":[{"name":"Mehl","amount":200,"unit":"g"}]}""")

        val body = Json.parseToJsonElement(res.bodyAsText()).jsonObject
        assertEquals(0, body["added"]!!.jsonPrimitive.int)
        assertEquals(1, body["merged"]!!.jsonPrimitive.int)
        val items = itemNameQty(token)
        assertEquals(1, items.size)
        assertEquals("Mehl" to "700 g", items[0])
    }

    @Test
    fun `POST shopping batch keeps differing units separate`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()
        val listId = createList(token, "Wocheneinkauf")

        batchAdd(token, """{"listId":"$listId","items":[{"name":"Zucker","amount":100,"unit":"g"},{"name":"Zucker","amount":1,"unit":"kg"}]}""")

        val items = itemNameQty(token)
        assertEquals(2, items.size)
        assertTrue("Zucker" to "100 g" in items)
        assertTrue("Zucker" to "1 kg" in items)
    }

    @Test
    fun `POST shopping batch merges duplicate lines within one request`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()
        val listId = createList(token, "Wocheneinkauf")

        val res = batchAdd(token, """{"listId":"$listId","items":[{"name":"Mehl","amount":200,"unit":"g"},{"name":"Mehl","amount":300,"unit":"g"}]}""")

        val body = Json.parseToJsonElement(res.bodyAsText()).jsonObject
        assertEquals(1, body["added"]!!.jsonPrimitive.int)
        assertEquals(1, body["merged"]!!.jsonPrimitive.int)
        val items = itemNameQty(token)
        assertEquals(1, items.size)
        assertEquals("Mehl" to "500 g", items[0])
    }

    @Test
    fun `POST shopping batch merges multi-word names whose first word is short`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()
        val listId = createList(token, "Wocheneinkauf")
        batchAdd(token, """{"listId":"$listId","items":[{"name":"rote Paprika","amount":2}]}""")

        val res = batchAdd(token, """{"listId":"$listId","items":[{"name":"rote Paprika","amount":3}]}""")

        val body = Json.parseToJsonElement(res.bodyAsText()).jsonObject
        assertEquals(0, body["added"]!!.jsonPrimitive.int)
        assertEquals(1, body["merged"]!!.jsonPrimitive.int)
        val items = itemNameQty(token)
        assertEquals(1, items.size)
        assertEquals("rote Paprika" to "5", items[0])
    }

    @Test
    fun `POST shopping batch merges multi-word name with unit`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()
        val listId = createList(token, "Wocheneinkauf")
        batchAdd(token, """{"listId":"$listId","items":[{"name":"Bio Eier","amount":6,"unit":"stk"}]}""")

        val res = batchAdd(token, """{"listId":"$listId","items":[{"name":"Bio Eier","amount":4,"unit":"stk"}]}""")

        val body = Json.parseToJsonElement(res.bodyAsText()).jsonObject
        assertEquals(0, body["added"]!!.jsonPrimitive.int)
        assertEquals(1, body["merged"]!!.jsonPrimitive.int)
        val items = itemNameQty(token)
        assertEquals(1, items.size)
        assertEquals("Bio Eier" to "10 stk", items[0])
    }

    @Test
    fun `POST shopping batch keeps a short unknown unit as a separate line`() = testApplication {
        // Only KNOWN_UNITS are recognised when reading a unit back out of the quantity label; an unknown
        // short unit ("Glas") is not treated as a mergeable unit, so the same ingredient lands on its own
        // line instead of merging. Accepted fallback from issue #47 (priority:low) — pinned intentional.
        configureTestApplication()
        val token = loginAndGetToken()
        val listId = createList(token, "Wocheneinkauf")
        batchAdd(token, """{"listId":"$listId","items":[{"name":"Milch","amount":2,"unit":"Glas"}]}""")

        val res = batchAdd(token, """{"listId":"$listId","items":[{"name":"Milch","amount":1,"unit":"Glas"}]}""")

        val body = Json.parseToJsonElement(res.bodyAsText()).jsonObject
        assertEquals(1, body["added"]!!.jsonPrimitive.int)
        assertEquals(0, body["merged"]!!.jsonPrimitive.int)
        val items = itemNameQty(token)
        assertEquals(2, items.size)
        assertTrue("Milch" to "2 Glas" in items)
        assertTrue("Milch" to "1 Glas" in items)
    }

    @Test
    fun `POST shopping batch skips an exact duplicate name`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()
        val listId = createList(token, "Wocheneinkauf")
        batchAdd(token, """{"listId":"$listId","items":[{"name":"Salz"}]}""")

        val res = batchAdd(token, """{"listId":"$listId","items":[{"name":"Salz"}]}""")

        val body = Json.parseToJsonElement(res.bodyAsText()).jsonObject
        assertEquals(0, body["added"]!!.jsonPrimitive.int)
        assertEquals(1, body["skipped"]!!.jsonPrimitive.int)
        assertEquals(listOf("Salz"), itemNames(token))
    }

    @Test
    fun `POST shopping batch with malformed listId returns 400`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()

        val res = batchAdd(token, """{"listId":"not-a-uuid","items":[{"name":"Mehl"}]}""")

        assertEquals(HttpStatusCode.BadRequest, res.status)
    }

    @Test
    fun `POST shopping batch with unknown listId returns 404`() = testApplication {
        configureTestApplication()
        val token = loginAndGetToken()

        val res = batchAdd(token, """{"listId":"00000000-0000-0000-0000-999999999999","items":[{"name":"Mehl"}]}""")

        assertEquals(HttpStatusCode.NotFound, res.status)
    }
}

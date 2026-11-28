package com.homebase

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Guard für #650 (Folge von #649): Der Web-Client schickt das JWT als WS-Subprotokoll
 * (`['bearer', token]`); der Server muss `Sec-WebSocket-Protocol: bearer` echoen, sonst bricht der
 * Browser den Handshake ab → Reconnect-Loop alle ~3 s pro Kanal. Nur `syncChannel`/`listenerWebSocket`
 * in `ws/SyncChannel.kt` registrieren jeden Endpunkt doppelt (mit/ohne `protocol = "bearer"`).
 * Ein roher `webSocket(` anderswo in `backend/src/main` bringt den Loop zurück — der Ktor-Testclient
 * erzwingt das Echo nicht, deshalb dieser Quelltext-Scan.
 */
class RawWebSocketConventionTest {

    /** `webSocket(` als Aufruf, auch qualifiziert (`route.webSocket(`) — nicht `listenerWebSocket(`/`webSocketSession`/`WebSockets`, nicht in Kommentaren. */
    private val rawCall = Regex("""(?<!\w)webSocket\s*\(""")
    /** Zeilenkommentar-Start — nicht das `//` in `http://…`-Literalen. */
    private val lineComment = Regex("""(?<!:)//""")

    private fun offendingLines(source: String): List<Int> =
        source.lines().mapIndexedNotNull { i, line ->
            val code = line.split(lineComment, limit = 2).first().trimStart()
            if (code.startsWith("*") || code.startsWith("/*")) null
            else if (rawCall.containsMatchIn(code)) i + 1 else null
        }

    private fun backendMain(): File {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        while (d != null) {
            File(d, "backend/src/main/kotlin").takeIf { it.isDirectory }?.let { return it }
            File(d, "src/main/kotlin/com/homebase").takeIf { it.isDirectory }?.let { return File(d, "src/main/kotlin") }
            d = d.parentFile
        }
        error("backend/src/main/kotlin nicht gefunden (user.dir=${System.getProperty("user.dir")})")
    }

    @Test
    fun `kein roher webSocket(-Aufruf ausserhalb von ws-SyncChannel_kt`() {
        val root = backendMain()
        val files = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue(files.size > 20, "Scan fand zu wenige Kotlin-Dateien (${files.size}) — Pfad falsch?")
        val allowed = files.filter { it.invariantSeparatorsPath.endsWith("com/homebase/ws/SyncChannel.kt") }
        assertEquals(1, allowed.size, "ws/SyncChannel.kt nicht gefunden — Ausnahme im Guard anpassen")
        // Positiv-Kontrolle: der erlaubte Ort enthält die Aufrufe wirklich (sonst prüft das Muster nichts)
        assertTrue(offendingLines(allowed.single().readText()).isNotEmpty(), "Muster findet die webSocket(-Aufrufe in SyncChannel.kt nicht mehr")

        val violations = (files - allowed.toSet()).flatMap { f ->
            offendingLines(f.readText()).map { "${f.relativeTo(root).invariantSeparatorsPath}:$it" }
        }
        assertTrue(
            violations.isEmpty(),
            "Roher webSocket(...) außerhalb von ws/SyncChannel.kt — nutze syncChannel(\"<kanal>\") bzw. " +
                "listenerWebSocket(path), damit das bearer-Subprotokoll geechot wird (#649/#650):\n" +
                violations.joinToString("\n"),
        )
    }

    @Test
    fun `Selbsttest - Muster trifft rohe Aufrufe, nicht Wrapper oder Kommentare`() {
        val src = """
            webSocket("/ws/x") { }
                webSocket(path, protocol = "bearer") { }
            route("/a") { webSocket ("/ws/y") { } }
            listenerWebSocket("/ws/time") { }
            install(WebSockets)
            // webSocket("/ws/commented")
            /** `webSocket("/ws/X"){ … }` in KDoc */
             * webSocket("/ws/inside-block-comment")
            val s = webSocketSession()
            routing { route.webSocket("/ws/qualified") { } }
            val u = "http://x"; webSocket("/ws/after-url") { }
        """.trimIndent()
        assertEquals(listOf(1, 2, 3, 10, 11), offendingLines(src))
    }
}

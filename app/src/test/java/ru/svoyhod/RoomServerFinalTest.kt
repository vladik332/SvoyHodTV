package ru.svoyhod

import fi.iki.elonen.NanoHTTPD
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

class RoomServerFinalTest {
    private lateinit var server: RoomServer

    @Before fun startServer() {
        server = RoomServer()
        server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
    }

    @After fun stopServer() {
        server.stop()
    }

    private fun post(path: String, body: JSONObject): Pair<Int, JSONObject> {
        val connection = URL("http://127.0.0.1:8080$path").openConnection() as HttpURLConnection
        connection.connectTimeout = 5000
        connection.readTimeout = 5000
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val response = stream.bufferedReader().use { it.readText() }
        connection.disconnect()
        return code to JSONObject(response)
    }

    @Test fun finalistCanLockWagerAndSubmitAnswerOnlyInCorrectPhases() {
        val (joinCode, joined) = post("/api/join", JSONObject().put("name", "Алиса").put("avatar", "🦊"))
        assertEquals(200, joinCode)
        val id = joined.getString("id")

        server.beginFinal(listOf("История", "Наука"), listOf(id), mapOf(id to 700))
        server.eliminateFinalTheme(0)
        server.setFinalQuestion("Наука", "Сколько будет 2+2?", listOf("3", "4", "5", "6"))

        val (tooHighCode, _) = post("/api/final-wager", JSONObject().put("id", id).put("value", 701))
        assertEquals(400, tooHighCode)
        val (wagerCode, wager) = post("/api/final-wager", JSONObject().put("id", id).put("value", 500))
        assertEquals(200, wagerCode)
        assertTrue(wager.getBoolean("ok"))
        server.startFinalAnswer()
        val (answerCode, answer) = post("/api/final-answer", JSONObject().put("id", id).put("choice", 1))
        assertEquals(200, answerCode)
        assertTrue(answer.getBoolean("ok"))

        val (duplicateCode, _) = post("/api/final-answer", JSONObject().put("id", id).put("choice", 0))
        assertEquals(409, duplicateCode)
        assertEquals(1, server.finalAnswerValues()[id])
        assertEquals(500, server.finalWagerValues()[id])
    }

    @Test fun playerOutsideFinalCannotSubmitWagerOrAnswer() {
        val (_, joined) = post("/api/join", JSONObject().put("name", "Борис"))
        val id = joined.getString("id")
        server.beginFinal(listOf("История", "Наука"), emptyList(), emptyMap())
        server.eliminateFinalTheme(0)
        server.setFinalQuestion("Наука", "Вопрос", listOf("А", "Б"))
        val (wagerCode, _) = post("/api/final-wager", JSONObject().put("id", id).put("value", 0))
        assertEquals(403, wagerCode)
    }
}

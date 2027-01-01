package ru.svoyhod

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import com.google.zxing.BarcodeFormat
import fi.iki.elonen.NanoHTTPD
import com.google.zxing.qrcode.QRCodeWriter
import kotlin.concurrent.thread

class Q(val theme: String, val price: Int, val q: String, val a: String, var done: Boolean = false)

class MainActivity : Activity() {
    private lateinit var tts: TextToSpeech
    private var roomServer: RoomServer? = null
    private val prefs by lazy { getSharedPreferences("game", MODE_PRIVATE) }
    private var questions = listOf<Q>()
    private val scores = IntArray(10)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        tts = TextToSpeech(this) { if (it == TextToSpeech.SUCCESS) tts.language = Locale("ru", "RU") }
        roomServer = RoomServer().also { server -> runCatching { server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false) } }
        setup("")
    }

    override fun onDestroy() { runCatching { roomServer?.stop() }; tts.shutdown(); super.onDestroy() }
    private fun say(s: String) { tts.speak(s, TextToSpeech.QUEUE_FLUSH, null, "q") }

    private fun screen() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(48, 32, 48, 32)
        setContentView(ScrollView(this@MainActivity).also { it.addView(this) })
    }

    private fun LinearLayout.text(s: String, size: Float = 24f) =
        TextView(context).also { it.text = s; it.textSize = size; addView(it) }

    private fun LinearLayout.button(s: String, click: (Button) -> Unit) =
        Button(context).also { b -> b.text = s; b.textSize = 20f; b.setOnClickListener { click(b) }; addView(b) }

    private fun setup(message: String): Unit = screen().run {
        text("Свой ход", 40f)
        text("Подключение игроков", 26f)
        val roomUrl = roomServer?.localUrl()
        if (roomUrl != null) {
            text("Отсканируй QR-код телефоном. Все устройства должны быть в одной Wi-Fi сети.", 18f)
            val matrix = QRCodeWriter().encode(roomUrl, BarcodeFormat.QR_CODE, 420, 420)
            val qr = Bitmap.createBitmap(420, 420, Bitmap.Config.RGB_565)
            for (x in 0 until 420) for (y in 0 until 420) qr.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
            addView(ImageView(context).apply { setImageBitmap(qr); adjustViewBounds = true },
                LinearLayout.LayoutParams(320, 320).apply { gravity = Gravity.CENTER })
            text(roomUrl, 22f)
            text("Лимит комнаты: 10 игроков. Подключение с телефона через браузер.", 16f)
        } else {
            text("Подключи телевизор к Wi-Fi, чтобы показать QR-код для телефонов.", 18f)
        }
        text("API-ключ Anthropic")
        val key = EditText(context).apply {
            setSingleLine()
            inputType = 0x81
            setText(prefs.getString("key", ""))
        }
        addView(key)
        button("Начать игру") { b ->
            b.isEnabled = false
            b.text = "Придумываю вопросы…"
            val k = key.text.toString().trim()
            prefs.edit().putString("key", k).apply()
            thread {
                val result = runCatching { generate(k) }
                runOnUiThread {
                    result.onSuccess { questions = it; scores.fill(0); board() }
                        .onFailure { setup("Ошибка: ${it.message}") }
                }
            }
        }.requestFocus()
        text(message, 18f)
    }

    private fun generate(key: String): List<Q> {
        require(key.isNotBlank()) { "Введите API-ключ Anthropic" }
        val past = prefs.getString("past", "")!!
        val prompt = "Составь викторину на русском: 4 темы по 5 вопросов от простого к сложному. " +
            "Только достоверные факты. Не повторяй эти ответы: $past. " +
            "Верни только JSON без пояснений: {\"themes\":[{\"name\":\"\",\"questions\":[{\"q\":\"\",\"a\":\"\"}]}]}"
        val body = JSONObject().put("model", "claude-sonnet-5-6").put("max_tokens", 8000)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
        val c = URL("https://api.anthropic.com/v1/messages").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 20000
        c.readTimeout = 120000
        c.setRequestProperty("x-api-key", key)
        c.setRequestProperty("anthropic-version", "2023-06-01")
        c.setRequestProperty("content-type", "application/json")
        c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val response = if (c.responseCode in 200..299) c.inputStream else c.errorStream
        val responseText = response.bufferedReader().use { it.readText() }
        if (c.responseCode !in 200..299) error("Anthropic API ${c.responseCode}: $responseText")
        val blocks = JSONObject(responseText).getJSONArray("content")
        val generated = (0 until blocks.length()).map { blocks.getJSONObject(it) }
            .filter { it.optString("type") == "text" }.joinToString("") { it.getString("text") }
        val json = generated.substring(generated.indexOf('{'), generated.lastIndexOf('}') + 1)
        val themes = JSONObject(json).getJSONArray("themes")
        val list = mutableListOf<Q>()
        for (i in 0 until themes.length()) {
            val t = themes.getJSONObject(i)
            val qs = t.getJSONArray("questions")
            for (j in 0 until qs.length()) {
                val q = qs.getJSONObject(j)
                list.add(Q(t.getString("name"), (j + 1) * 100, q.getString("q"), q.getString("a")))
            }
        }
        require(list.isNotEmpty()) { "AI не вернул вопросы" }
        prefs.edit().putString("past", (past + ";" + list.joinToString(";") { it.a }).takeLast(3000)).apply()
        return list
    }

    private fun board(): Unit = screen().run {
        text("Табло игроков", 32f)
        scores.forEachIndexed { index, score -> text("Игрок ${index + 1}: $score очков", 20f) }
        questions.groupBy { it.theme }.forEach { (theme, list) ->
            text(theme, 24f)
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            addView(row)
            list.forEach { q ->
                val b = Button(context).apply {
                    text = q.price.toString()
                    isEnabled = !q.done
                    setOnClickListener { ask(q) }
                }
                row.addView(b)
            }
        }
        if (questions.all { it.done }) button("Новая игра") { setup("") }
    }

    private fun ask(q: Q): Unit = screen().run {
        q.done = true
        text("${q.theme}, ${q.price}", 22f)
        text(q.q, 30f)
        val answer = text("", 24f)
        button("Показать ответ") {
            answer.text = q.a
            say("Правильный ответ: ${q.a}")
        }.requestFocus()
        text("Начисление очков", 24f)
        for (p in scores.indices) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            addView(row)
            val player = TextView(context).apply {
                text = "Игрок ${p + 1}: ${scores[p]}"
                textSize = 18f
            }
            row.addView(player, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            lateinit var plus: Button
            lateinit var minus: Button
            plus = Button(context).apply {
                text = "+${q.price}"
                setOnClickListener {
                    scores[p] += q.price
                    player.text = "Игрок ${p + 1}: ${scores[p]}"
                    isEnabled = false
                    minus.isEnabled = false
                }
            }
            minus = Button(context).apply {
                text = "−${q.price}"
                setOnClickListener {
                    scores[p] -= q.price
                    player.text = "Игрок ${p + 1}: ${scores[p]}"
                    isEnabled = false
                    plus.isEnabled = false
                }
            }
            row.addView(plus)
            row.addView(minus)
        }
        button("К табло") { tts.stop(); board() }
        say(q.q)
    }
}

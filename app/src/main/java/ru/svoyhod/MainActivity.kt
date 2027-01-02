package ru.svoyhod

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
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

data class Q(
    val theme: String,
    val price: Int,
    val q: String,
    val a: String,
    val options: List<String>,
    val answerIndex: Int,
    val round: Int = 1,
    var done: Boolean = false
)

class MainActivity : Activity() {
    private val points = 100
    private lateinit var tts: TextToSpeech
    private val showAudio = ShowAudio()
    private var roomServer: RoomServer? = null
    private var roomServerStarted = false
    private val prefs by lazy { getSharedPreferences("game", MODE_PRIVATE) }
    private var questions = listOf<Q>()
    private val scores = linkedMapOf<String, Int>()
    private var currentQuestion: Q? = null
    private var matchController: MatchController? = null
    private var currentRound: Int = 1
    private var finalState: FinalRoundState? = null
    private var finalStandings = linkedMapOf<String, PlayerStanding>()
    private var finalQuestion: Q? = null
    private var finalThemes = mutableListOf<String>()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        tts = TextToSpeech(this) {
            if (it == TextToSpeech.SUCCESS) {
                tts.language = Locale("ru", "RU")
                tts.setPitch(0.90f)
                val voices = russianMaleVoices()
                val saved = prefs.getString("voice", null)
                (voices.firstOrNull { v -> v.name == saved } ?: voices.firstOrNull())
                    ?.let { v -> tts.voice = v }
            }
        }
        showAudio.musicEnabled = prefs.getBoolean("music_enabled", true)
        showAudio.effectsEnabled = prefs.getBoolean("effects_enabled", true)
        showAudio.start()
        roomServer = RoomServer().also { server ->
            roomServerStarted = runCatching {
                server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
                true
            }.getOrDefault(false)
        }
        setup("")
    }

    override fun onDestroy() {
        runCatching { roomServer?.stop() }
        showAudio.release()
        tts.shutdown()
        super.onDestroy()
    }

    private fun russianMaleVoices() = tts.voices.orEmpty()
        .filter { voice ->
            val name = voice.name.lowercase(Locale.ROOT)
            voice.locale.language == "ru" &&
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in voice.features &&
                ((name.contains("male") && !name.contains("female")) || name.contains("-rud-"))
        }
        .sortedBy { it.name }

    private fun nextVoice() {
        val voices = russianMaleVoices()
        if (voices.isEmpty()) {
            Toast.makeText(this, "В системе не найден установленный русский мужской голос", Toast.LENGTH_LONG).show()
            return
        }
        val current = voices.indexOfFirst { it.name == tts.voice?.name }
        val voice = voices[(current + 1).mod(voices.size)]
        tts.voice = voice
        tts.setPitch(0.90f)
        prefs.edit().putString("voice", voice.name).apply()
        say("Привет! Так будет звучать ведущий.")
    }

    private fun say(s: String) { tts.speak(s, TextToSpeech.QUEUE_FLUSH, null, "q") }

    private fun screen() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(48, 32, 48, 32)
        setContentView(ScrollView(this@MainActivity).also {
            it.isFillViewport = true
            it.background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#0B0A1F"), Color.parseColor("#2B1466")))
            it.addView(this)
        })
    }

    private fun shape(color: String, stroke: String) = GradientDrawable().apply {
        setColor(Color.parseColor(color)); cornerRadius = 24f; setStroke(4, Color.parseColor(stroke))
    }

    private fun cell() = LinearLayout.LayoutParams(-1, -2).apply { setMargins(8, 8, 8, 8) }

    private fun style(b: Button) {
        b.isAllCaps = false
        b.stateListAnimator = null
        b.setTextColor(Color.WHITE)
        b.background = StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), shape("#1AFFFFFF", "#1AFFFFFF"))
            addState(intArrayOf(android.R.attr.state_focused), shape("#FF7A3D", "#FFFFFF"))
            addState(intArrayOf(), shape("#4A2FB8", "#7C62E8"))
        }
        b.setPadding(32, 20, 32, 20)
        b.setOnFocusChangeListener { v, focused ->
            val k = if (focused) 1.05f else 1f
            v.animate().scaleX(k).scaleY(k).setDuration(120).start()
        }
    }

    private fun LinearLayout.text(s: String, size: Float = 24f) =
        TextView(context).also { it.text = s; it.textSize = size; it.setTextColor(Color.WHITE); it.setPadding(0, 8, 0, 8); addView(it) }

    private fun LinearLayout.button(s: String, click: (Button) -> Unit) =
        Button(context).also { b -> b.text = s; b.textSize = 20f; b.setOnClickListener { click(b) }; style(b); addView(b, cell()) }

    private fun setup(message: String): Unit = screen().run {
        roomServer?.lobby()
        text("Свой ход", 40f)
        text("Подключение игроков", 26f)
        val roomUrl = if (roomServerStarted) roomServer?.localUrl() else null
        if (roomUrl != null) {
            text("Отсканируй QR-код телефоном. Все устройства должны быть в одной Wi-Fi сети.", 18f)
            val matrix = QRCodeWriter().encode(roomUrl, BarcodeFormat.QR_CODE, 420, 420)
            val qr = Bitmap.createBitmap(420, 420, Bitmap.Config.RGB_565)
            for (x in 0 until 420) for (y in 0 until 420) {
                qr.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
            }
            addView(ImageView(context).apply { setImageBitmap(qr); adjustViewBounds = true },
                LinearLayout.LayoutParams(320, 320).apply { gravity = Gravity.CENTER })
            text(roomUrl, 22f)
            text("До 10 игроков. На телефоне откроется игровая панель.", 16f)
        } else {
            val errorText = if (roomServerStarted) {
                "Не удалось определить IP телевизора. Подключи ТВ к Wi-Fi."
            } else {
                "Не удалось запустить сервер комнаты на порту 8080. Перезапусти приложение."
            }
            text(errorText, 18f)
        }
        button("Сменить голос ведущего") { nextVoice() }
        val musicToggle = CheckBox(this@MainActivity).apply {
            text = "Фоновая музыка шоу"
            setTextColor(Color.WHITE)
            isChecked = showAudio.musicEnabled
            setOnCheckedChangeListener { _, checked ->
                showAudio.musicEnabled = checked
                prefs.edit().putBoolean("music_enabled", checked).apply()
            }
        }
        addView(musicToggle, cell())
        val effectsToggle = CheckBox(this@MainActivity).apply {
            text = "Звуковые эффекты"
            setTextColor(Color.WHITE)
            isChecked = showAudio.effectsEnabled
            setOnCheckedChangeListener { _, checked ->
                showAudio.effectsEnabled = checked
                prefs.edit().putBoolean("effects_enabled", checked).apply()
            }
        }
        addView(effectsToggle, cell())
        text("API-ключ Anthropic")
        val key = EditText(context).apply {
            setSingleLine()
            inputType = 0x81
            setText(prefs.getString("key", ""))
        }
        addView(key)
        button("Создать викторину") { b ->
            b.isEnabled = false
            b.text = "Готовлю вопросы для трёх раундов…"
            val k = key.text.toString().trim()
            prefs.edit().putString("key", k).apply()
            thread {
                val result = runCatching { generate(k) }
                runOnUiThread {
                    result.onSuccess {
                        questions = it.map { q ->
                            val mixed = q.options.shuffled()
                            q.copy(options = mixed, answerIndex = mixed.indexOf(q.options[q.answerIndex]))
                        }
                        scores.clear()
                        currentRound = 1
                        matchController = if (it.size == 75) MatchController(GameMode.CLASSIC).also { controller -> controller.start() } else null
                        board()
                    }.onFailure { setup("Ошибка: ${it.message}") }
                }
            }
        }.requestFocus()
        text(message, 18f)
    }

    private fun generate(key: String): List<Q> {
        if (key.isBlank()) return builtInQuestions()
        val past = prefs.getString("past", "")!!
        val prompt = "Создай викторину на русском языке из ТРЁХ раундов. " +
            "В каждом раунде ровно 5 уникальных тем, в каждой теме ровно 5 вопросов. Итого строго 75 уникальных вопросов. " +
            "Сложность возрастает от первого к пятому вопросу каждой темы. Для каждого вопроса дай ровно 4 неповторяющихся варианта: один правильный и три правдоподобных неправильных. " +
            "Неправильные варианты ОБЯЗАТЕЛЬНО должны быть логичными смысловыми отвлекающими ответами: из той же категории и того же типа, что и правильный ответ (если спрашивается столица — предлагай другие реальные столицы; если учёный — других учёных; если планета — другие планеты; если фильм — другие подходящие фильмы/персонажи). " +
            "Используй близкие по смыслу и часто путаемые варианты, но только один должен быть фактически верным. Все четыре варианта должны выглядеть одинаково правдоподобно и иметь сопоставимую детализацию. " +
            "Запрещены шутливые, абсурдные, случайные и явно неподходящие варианты, подсказки по длине/формулировке, варианты «всё перечисленное», «ничего из перечисленного» и дубли. " +
            "Не используй повторяющиеся темы и вопросы между раундами. Факты должны быть проверяемыми; избегай спорных формулировок. " +
            "Укажи q, a, options и answerIndex (индекс правильного варианта 0..3; a должен точно совпадать с options[answerIndex]). " +
            "Не повторяй эти ответы: $past. Верни только JSON: " +
            """{"rounds":[{"round":1,"themes":[{"name":"Тема","questions":[{"q":"Вопрос","a":"Ответ","options":["A","B","C","D"],"answerIndex":0}]}]}]}"""
        val body = JSONObject().put("model", "claude-sonnet-4-5-20250929").put("max_tokens", 16000)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
        val c = URL("https://api.anthropic.com/v1/messages").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 20000
        c.readTimeout = 180000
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
        val startJson = generated.indexOf('{')
        val endJson = generated.lastIndexOf('}')
        require(startJson >= 0 && endJson > startJson) { "AI вернул ответ не в формате JSON" }
        val rounds = JSONObject(generated.substring(startJson, endJson + 1)).getJSONArray("rounds")
        require(rounds.length() == 3) { "Ожидалось ровно 3 раунда" }
        val list = mutableListOf<Q>()
        val seenQuestions = mutableSetOf<String>()
        val seenThemes = mutableSetOf<String>()
        for (r in 0 until rounds.length()) {
            val roundObject = rounds.getJSONObject(r)
            val round = roundObject.getInt("round")
            require(round == r + 1) { "Раунды должны идти по порядку 1, 2, 3" }
            val themes = roundObject.getJSONArray("themes")
            require(themes.length() == 5) { "В раунде $round должно быть ровно 5 тем" }
            val basePrice = round * 100
            for (i in 0 until themes.length()) {
                val themeObject = themes.getJSONObject(i)
                val theme = themeObject.getString("name").trim()
                require(theme.isNotBlank() && seenThemes.add(theme.lowercase(Locale.ROOT))) { "Название темы пустое или повторяется: $theme" }
                val qs = themeObject.getJSONArray("questions")
                require(qs.length() == 5) { "В теме «$theme» должно быть ровно 5 вопросов" }
                for (j in 0 until qs.length()) {
                    val item = qs.getJSONObject(j)
                    val questionText = item.getString("q").trim()
                    val answer = item.getString("a").trim()
                    val optsJson = item.getJSONArray("options")
                    require(questionText.isNotBlank() && seenQuestions.add(questionText.lowercase(Locale.ROOT))) { "Вопрос пустой или повторяется: $questionText" }
                    require(answer.isNotBlank() && optsJson.length() == 4) { "У каждого вопроса должно быть 4 варианта и правильный ответ" }
                    val opts = (0 until optsJson.length()).map { optsJson.getString(it).trim() }
                    require(opts.all { it.isNotBlank() } && opts.map { it.lowercase(Locale.ROOT) }.toSet().size == 4) { "Варианты ответа пустые или повторяются: $questionText" }
                    val answerIndex = item.getInt("answerIndex")
                    require(answerIndex in 0..3 && opts[answerIndex].equals(answer, ignoreCase = true)) { "Индекс правильного ответа не совпадает с текстом ответа: $questionText" }
                    list.add(Q(theme, basePrice * (j + 1), questionText, answer, opts, answerIndex, round))
                }
            }
        }
        require(list.size == 75) { "Для трёх раундов нужно 75 вопросов, получено ${list.size}" }
        prefs.edit().putString("past", (past + ";" + list.joinToString(";") { it.a }).takeLast(3000)).apply()
        return list
    }
    private fun builtInQuestions(): List<Q> {
        val data = listOf(
            "Кино" to listOf(
                "Кто сыграл Джека в фильме «Титаник»?" to (listOf("Леонардо Ди Каприо","Брэд Питт","Том Круз","Джонни Депп") to 0),
                "Как зовут директора школы магии в книгах о Гарри Поттере?" to (listOf("Гэндальф","Дамблдор","Мерлин","Снейп") to 1),
                "В каком городе живёт Бэтмен?" to (listOf("Метрополис","Готэм","Нью-Йорк","Чикаго") to 1),
                "Кто режиссёр фильма «Аватар» 2009 года?" to (listOf("Кристофер Нолан","Джеймс Кэмерон","Стивен Спилберг","Ридли Скотт") to 1),
                "Как называется школа магии в «Гарри Поттере»?" to (listOf("Хогвартс","Нарния","Шармбатон","Азкабан") to 0)
            ),
            "Наука и природа" to listOf(
                "Какая планета ближе всего к Солнцу?" to (listOf("Венера","Марс","Меркурий","Земля") to 2),
                "Сколько ног у паука?" to (listOf("Шесть","Восемь","Десять","Двенадцать") to 1),
                "Какой газ растения поглощают при фотосинтезе?" to (listOf("Кислород","Азот","Углекислый газ","Водород") to 2),
                "Как называется переход воды из жидкости в пар?" to (listOf("Замерзание","Конденсация","Испарение","Плавление") to 2),
                "Какой химический символ у золота?" to (listOf("Ag","Au","Fe","Cu") to 1)
            ),
            "География" to listOf(
                "Столица Италии?" to (listOf("Мадрид","Рим","Афины","Париж") to 1),
                "Какой океан самый большой?" to (listOf("Атлантический","Индийский","Северный Ледовитый","Тихий") to 3),
                "На каком континенте находится Египет?" to (listOf("Африка","Европа","Азия","Южная Америка") to 0),
                "Какая страна имеет форму сапога?" to (listOf("Греция","Италия","Португалия","Хорватия") to 1),
                "Какая гора самая высокая над уровнем моря?" to (listOf("К2","Эльбрус","Эверест","Монблан") to 2)
            ),
            "История и технологии" to listOf(
                "Кто первым ступил на Луну?" to (listOf("Юрий Гагарин","Нил Армстронг","Базз Олдрин","Джон Гленн") to 1),
                "В каком году закончилась Вторая мировая война?" to (listOf("1943","1944","1945","1946") to 2),
                "Как назывался первый искусственный спутник Земли?" to (listOf("Восток-1","Спутник-1","Луна-1","Салют-1") to 1),
                "Кто считается создателем практического телефона?" to (listOf("Александр Белл","Томас Эдисон","Никола Тесла","Гульельмо Маркони") to 0),
                "Какая компания разработала Android?" to (listOf("Apple","Microsoft","Google","Nokia") to 2)
            )
        )
        return data.flatMap { (theme, items) ->
            items.mapIndexed { index, item ->
                val (options, correct) = item.second
                Q(theme, (index + 1) * 100, item.first, options[correct], options, correct)
            }
        }
    }

    private fun board(): Unit = screen().run {
        roomServer?.closeQuestion()
        text("Табло игроков", 32f)
        val players = roomServer?.playerInfo().orEmpty()
        text("В комнате: ${players.size}/10", 20f)
        if (players.isEmpty()) text("Игроки подключаются по QR-коду на стартовом экране.", 16f)
        players.forEachIndexed { index, player ->
            val (playerId, name) = player
            text("${index + 1}. $name — ${scores[playerId] ?: 0} очков", 18f)
        }
        val roundQuestions = questions.filter { it.round == currentRound }
        text("РАУНД $currentRound · ${roundQuestions.size} вопросов", 24f)
        text("Выберите тему. За верный ответ: $points баллов.", 18f)
        roundQuestions.groupBy { it.theme }.entries.forEachIndexed { themeIndex, entry ->
            val (theme, list) = entry
            val next = list.indexOfFirst { !it.done }
            val b = button("$theme · осталось ${list.count { !it.done }}") {
                ask(list[next], themeIndex, next)
            }
            b.isEnabled = next >= 0
        }
        if (roundQuestions.isNotEmpty() && roundQuestions.all { it.done }) {
            if (matchController == null) {
                text("Демонстрационная партия: доступен один раунд.", 16f)
                button("Новая игра") { setup("") }
            } else {
                button("Завершить раунд") { finishCurrentRound() }
            }
        }
    }

    private fun secretEventInfo(event: SecretEvent, price: Int): Pair<String, String> = when (event) {
        SecretEvent.CAT_IN_BAG -> "КОТ В МЕШКЕ" to "Необычный вопрос-сюрприз. Правильный ответ оценивается по цене клетки; ведущий объявляет условие."
        SecretEvent.AUCTION -> "АУКЦИОН" to "Игроки торгуются за право ответа. В этой версии ведущий проводит торги устно; победитель отвечает первым."
        SecretEvent.NO_RISK -> "ВОПРОС БЕЗ РИСКА" to ("За правильный ответ начисляется двойная стоимость (" + (price * 2) + "); за ошибку очки не снимаются.")
        SecretEvent.WAGER -> "СТАВКА" to "В этой версии ставка равна стоимости клетки (${price}). Ведущий начисляет или снимает эту сумму по результату ответа."
        SecretEvent.ALL_ANSWER -> "ВСЕ ОТВЕЧАЮТ" to "На этот вопрос отвечают все подключённые игроки одновременно."
        SecretEvent.CLOSEST_NUMBER -> "СКОЛЬКО СТОИТ?" to "Побеждает ответ, ближайший к загаданному числу. В текущем формате вопроса используйте устное числовое предположение."
        SecretEvent.SURPRISE -> "СЮРПРИЗ" to "После ответа ведущий объявляет случайный бонус или испытание. Эффект применяется ведущим."
    }

    private fun finishCurrentRound() {
        if (matchController?.phase == MatchPhase.INTERLUDE) showInterlude() else board()
    }

    private fun showInterlude(): Unit = screen().run {
        text("РАУНД $currentRound ЗАВЕРШЁН", 34f)
        text("Таблица перед следующим раундом", 22f)
        roomServer?.playerInfo().orEmpty().forEach { (id, name) ->
            text("$name — ${scores[id] ?: 0} очков", 20f)
        }
        button("Начать раунд ${currentRound + 1}") {
            matchController?.finishInterlude()
            currentRound = matchController?.roundNumber ?: (currentRound + 1)
            board()
        }.requestFocus()
    }

    private fun showMatchFinal() {
        showAudio.cue("final")
        matchController?.beginFinal()
        val activePlayers = roomServer?.playerInfo().orEmpty()
        finalStandings = linkedMapOf()
        activePlayers.forEach { (id, _) -> finalStandings[id] = PlayerStanding(id, scores[id] ?: 0) }
        val eligible = GameRules.eligibleForFinal(finalStandings.values.toList())
        if (eligible.isEmpty()) {
            screen().run {
                text("ФИНАЛ", 36f)
                text("Ни один игрок не набрал положительный счёт. Победитель определяется по итогам трёх раундов.", 24f)
                activePlayers.sortedByDescending { scores[it.first] ?: 0 }.forEach { text("${it.second}: ${scores[it.first] ?: 0}", 22f) }
                button("Новая игра") { resetMatch() }.requestFocus()
            }
            return
        }
        finalThemes = questions.map { it.theme }.distinct().shuffled().take(GameRules.FINAL_THEME_COUNT).toMutableList()
        if (finalThemes.size < 2) finalThemes = questions.map { it.theme }.distinct().toMutableList()
        finalQuestion = null
        finalState = FinalRoundState(finalThemes.toMutableList(), eligible.map { it.id })
        roomServer?.beginFinal(finalThemes, eligible.map { it.id }, eligible.associate { it.id to it.score })
        showFinalThemeElimination()
    }

    private fun showFinalThemeElimination() {
        val state = finalState ?: return
        screen().run {
            text("ФИНАЛ · ВЫБОР ТЕМЫ", 34f)
            text("Игроки, прошедшие в финал:", 22f)
            state.participants.forEach { id ->
                val name = roomServer?.playerInfo()?.firstOrNull { it.first == id }?.second ?: id
                text("$name — ${scores[id] ?: 0} очков", 18f)
            }
            text("Убирайте темы по одной. Последняя оставшаяся станет темой финального вопроса.", 20f)
            state.availableThemes.forEachIndexed { index, theme ->
                button("Убрать тему: $theme") {
                    runCatching {
                        state.eliminateTheme(index)
                        roomServer?.eliminateFinalTheme(index)
                    }.onFailure { say(it.message ?: "Ошибка финала") }
                    if (state.selectedTheme != null) showFinalWagers() else showFinalThemeElimination()
                }
            }
        }
    }

    private fun showFinalWagers() {
        val state = finalState ?: return
        val selectedTheme = state.selectedTheme ?: return
        val selectedQuestion = questions.filter { it.theme == selectedTheme }.randomOrNull()
        if (selectedQuestion == null) { say("Нет вопроса для выбранной темы"); return }
        finalQuestion = selectedQuestion
        roomServer?.setFinalQuestion(selectedQuestion.theme, selectedQuestion.q, selectedQuestion.options)
        screen().run {
            text("ФИНАЛ · СТАВКИ", 36f)
            text("Тема: ${state.selectedTheme}", 28f)
            text("Каждый финалист фиксирует ставку от 0 до своего текущего счёта на телефоне.", 20f)
            val status = text("", 22f)
            val wagers = text("", 18f)
            val start = button("Перейти к финальному вопросу") {
                val submitted = roomServer?.finalWagerValues().orEmpty()
                val missing = state.participants.filter { it !in submitted }
                if (missing.isNotEmpty()) {
                    status.text = "Ожидаем ставки: ${missing.size}"
                } else {
                    runCatching {
                        state.participants.forEach { id ->
                            val player = finalStandings.getValue(id)
                            val wager = submitted.getValue(id)
                            state.setWager(player, wager)
                        }
                        roomServer?.startFinalAnswer()
                        showFinalQuestion()
                    }.onFailure { status.text = it.message ?: "Ошибка ставок" }
                }
            }
            start.isEnabled = false
            val refresh = object : Runnable {
                override fun run() {
                    if (state.selectedTheme == null) return
                    val submitted = roomServer?.finalWagerValues().orEmpty()
                    status.text = "Ставки: ${submitted.size}/${state.participants.size}"
                    wagers.text = roomServer?.finalWagersForHost()?.joinToString("\n").orEmpty()
                    start.isEnabled = submitted.keys.containsAll(state.participants)
                    if (status.isAttachedToWindow) status.postDelayed(this, 1000)
                }
            }
            status.post(refresh)
        }
    }

    private fun showFinalQuestion() {
        val state = finalState ?: return
        val q = finalQuestion ?: return
        screen().run {
            text("ФИНАЛЬНЫЙ ВОПРОС", 36f)
            text("Тема: ${state.selectedTheme}", 24f)
            text(q.q, 28f)
            text("Все финалисты отвечают с телефонов. Время — 60 секунд.", 20f)
            val status = text("", 22f)
            val answers = text("", 18f)
            val reveal = button("Закрыть ответы и раскрыть результат") {
                val received = roomServer?.finalAnswerValues().orEmpty()
                val missing = state.participants.filter { it !in received }
                if (missing.isNotEmpty()) status.text = "Не ответили: ${missing.size}. Можно завершить после ожидания."
                else {
                    runCatching {
                        state.participants.forEach { id -> state.submitAnswer(id, received[id] == q.answerIndex) }
                        state.resolve(finalStandings)
                        roomServer?.revealFinal(q.answerIndex, q.a)
                        finalStandings.forEach { (id, standing) -> scores[id] = standing.score }
                        showFinalResults()
                    }.onFailure { status.text = it.message ?: "Ошибка расчёта финала" }
                }
            }
            val finish = button("Завершить ожидание и считать пропуски ошибкой") {
                runCatching {
                    val received = roomServer?.finalAnswerValues().orEmpty()
                    state.participants.forEach { id -> state.submitAnswer(id, received[id] == q.answerIndex) }
                    state.resolve(finalStandings)
                    roomServer?.revealFinal(q.answerIndex, q.a)
                    finalStandings.forEach { (id, standing) -> scores[id] = standing.score }
                    showFinalResults()
                }.onFailure { status.text = it.message ?: "Ошибка финала" }
            }
            val refresh = object : Runnable {
                override fun run() {
                    val count = roomServer?.finalAnswerValues()?.size ?: 0
                    status.text = "Ответили: $count/${state.participants.size}"
                    answers.text = roomServer?.finalAnswersForHost()?.joinToString("\n").orEmpty()
                    reveal.isEnabled = count == state.participants.size
                    if (status.isAttachedToWindow) status.postDelayed(this, 1000)
                }
            }
            status.post(refresh)
        }
    }

    private fun showFinalResults() {
        screen().run {
            text("ИТОГИ ФИНАЛА", 38f)
            text("Правильный ответ: ${finalQuestion?.a}", 24f)
            finalStandings.values.sortedByDescending { it.score }.forEachIndexed { index, standing ->
                val name = roomServer?.playerInfo()?.firstOrNull { it.first == standing.id }?.second ?: standing.id
                text("${index + 1}. $name — ${standing.score} очков", 24f)
            }
            text("Финальные ставки рассчитаны один раз. Ошибочный ответ или пропуск означает потерю ставки.", 18f)
            button("Новая игра") { resetMatch() }.requestFocus()
        }
    }

    private fun resetMatch() {
        matchController = null
        currentRound = 1
        finalState = null
        finalStandings.clear()
        finalQuestion = null
        finalThemes.clear()
        scores.clear()
        questions.forEach { it.done = false }
        roomServer?.lobby()
        setup("")
    }

    private fun ask(q: Q, themeIndex: Int, questionIndex: Int): Unit = screen().run {
        currentQuestion = q
        showAudio.cue("start")
        var secretEvent: SecretEvent? = null
        if (matchController != null) {
            runCatching {
                matchController?.select(themeIndex, questionIndex)
                secretEvent = matchController?.revealCurrentEvent()
                if (secretEvent != null) matchController?.markEventPhase()
            }.onFailure { currentQuestion = null; board(); return@run }
        }
        q.done = true
        val eventInfo = secretEvent?.let { secretEventInfo(it, q.price) }
        roomServer?.publishQuestion(q.theme, points, q.q, q.options, 60, eventInfo?.first, eventInfo?.second)
        if (eventInfo != null) {
            text("СЕКРЕТНАЯ КЛЕТКА", 26f)
            text(eventInfo.first, 30f)
            text(eventInfo.second, 20f)
        }
        text(q.theme, 22f)
        text(q.q, 30f)
        text("Ответы игроков поступают с телефонов. Время — 60 секунд.", 18f)
        val counter = text("Ожидание ответов…", 20f)
        val eventStatus = text("", 18f)
        val timer = android.os.Handler(mainLooper)
        val answer = text("", 24f)
        var revealed = false
        var revealAnswers: (() -> Unit)? = null
        var autoAdvance: Runnable? = null
        val started = System.currentTimeMillis()
        val tick = object : Runnable {
            override fun run() {
                if (currentQuestion !== q || revealed) return
                val elapsed = ((System.currentTimeMillis() - started) / 1000).toInt()
                val remaining = (60 - elapsed).coerceAtLeast(0)
                val snap = roomServer?.snapshotForHost()
                counter.text = "Осталось: $remaining сек. · Ответили: ${snap?.first ?: 0}/${snap?.second ?: 0}"
                if (secretEvent == SecretEvent.AUCTION || secretEvent == SecretEvent.WAGER) eventStatus.text = roomServer?.eventActionsForHost()?.joinToString("   ·   ").orEmpty()
                if (remaining == 0 || ((snap?.second ?: 0) > 0 && snap?.first == snap?.second)) {
                    revealAnswers?.invoke()
                } else {
                    timer.postDelayed(this, 1000)
                }
            }
        }
        revealAnswers = {
            if (!revealed) {
                revealed = true
                timer.removeCallbacks(tick)
                roomServer?.revealAnswer(q.answerIndex, q.a)
                showAudio.cue("reveal")
                val submittedAnswers = roomServer?.answerValues().orEmpty()
                val right = submittedAnswers.filterValues { it == q.answerIndex }.keys
                if (right.isNotEmpty()) showAudio.cue("correct") else if (submittedAnswers.isNotEmpty()) showAudio.cue("wrong")
                right.forEach { scores[it] = (scores[it] ?: 0) + points }
                answer.text = "ПРАВИЛЬНЫЙ ОТВЕТ\n\n${q.a}"
                answer.textSize = 48f
                answer.gravity = Gravity.CENTER
                answer.setPadding(24, 48, 24, 48)
                answer.setBackgroundColor(Color.parseColor("#173D2B"))
                say("Правильный ответ: ${q.a}")
                counter.text = "Ответы игроков:"
                roomServer?.answersForHost()?.forEach { text(it, 18f) }
                if (secretEvent == SecretEvent.AUCTION || secretEvent == SecretEvent.WAGER) roomServer?.eventActionsForHost()?.forEach { text(it, 18f) }
                text("За верный ответ начислено по $points баллов.", 18f)
                val sameThemeQuestions = questions.filter { it.round == currentRound && it.theme == q.theme }
                val nextQuestion = sameThemeQuestions.firstOrNull { !it.done }
                autoAdvance = Runnable {
                    if (currentQuestion === q) {
                        showAudio.cue("next")
                        currentQuestion = null
                        tts.stop()
                        matchController?.finishQuestion()
                        if (nextQuestion != null && matchController?.phase != MatchPhase.INTERLUDE && matchController?.phase != MatchPhase.FINAL) {
                            ask(nextQuestion, themeIndex, sameThemeQuestions.indexOf(nextQuestion))
                        } else {
                            when (matchController?.phase) {
                                MatchPhase.INTERLUDE -> showInterlude()
                                MatchPhase.FINAL -> showMatchFinal()
                                else -> board()
                            }
                        }
                    }
                }
                timer.postDelayed(autoAdvance!!, 4000)
            }
        }
        timer.post(tick)
        button("Завершить ответы и показать правильный ответ") {
            revealAnswers?.invoke()
        }.requestFocus()
        button("К табло") {
            revealAnswers?.invoke()
            timer.removeCallbacks(tick)
            autoAdvance?.let { timer.removeCallbacks(it) }
            currentQuestion = null
            tts.stop()
            if (matchController != null) {
                matchController?.finishQuestion()
                when (matchController?.phase) {
                    MatchPhase.INTERLUDE -> showInterlude()
                    MatchPhase.FINAL -> showMatchFinal()
                    else -> board()
                }
            } else board()
        }
        say(q.q)
    }
}
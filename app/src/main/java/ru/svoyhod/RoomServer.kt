package ru.svoyhod

import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.UUID

data class RoomPlayer(
    val id: String,
    val name: String,
    val avatar: String,
    var answer: Int? = null,
    var answeredAt: Long? = null,
    var eventValue: Int? = null,
    var finalWager: Int? = null,
    var finalAnswer: Int? = null,
    var lastSeen: Long = System.currentTimeMillis()
)

class RoomServer : NanoHTTPD(8080) {
    private val lock = Any()
    private val players = mutableListOf<RoomPlayer>()
    private var phase = "LOBBY"
    private var question: JSONObject? = null
    private var deadline = 0L
    private var lastResult: JSONObject? = null
    private var eventTitle: String? = null
    private var eventDescription: String? = null
    private var finalThemes = mutableListOf<String>()
    private var finalQuestion: JSONObject? = null
    private var finalParticipantIds = emptySet<String>()
    private var finalMaxWagers = emptyMap<String, Int>()
    private var finalResolved = false

    fun localUrl(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
            ?.let { "http://${it.hostAddress}:8080" }
    } catch (_: Exception) { null }

    fun beginFinal(themes: List<String>, eligibleIds: List<String>, maxWagers: Map<String, Int>) {
        synchronized(lock) {
            finalThemes = themes.distinct().toMutableList()
            require(finalThemes.size >= 2)
            finalParticipantIds = eligibleIds.toSet()
            finalMaxWagers = maxWagers.filterKeys { it in finalParticipantIds }
            players.forEach { it.finalWager = null; it.finalAnswer = null }
            finalQuestion = null
            finalResolved = false
            phase = "FINAL_THEME"
            question = null
        }
    }

    fun eliminateFinalTheme(index: Int): String? = synchronized(lock) {
        if (phase != "FINAL_THEME" || finalThemes.size <= 1 || index !in finalThemes.indices) return@synchronized null
        finalThemes.removeAt(index)
        if (finalThemes.size == 1) phase = "FINAL_WAGER"
        finalThemes.singleOrNull()
    }

    fun setFinalQuestion(theme: String, text: String, options: List<String>) { synchronized(lock) { check(phase == "FINAL_WAGER"); finalQuestion = JSONObject().put("theme", theme).put("text", text).put("options", JSONArray(options)) } }

    fun finalWagersForHost(): List<String> = synchronized(lock) {
        players.filter { it.id in finalParticipantIds }.map { p -> "${p.avatar} ${p.name}: ${p.finalWager?.toString() ?: "ожидается"}" }
    }

    fun finalAnswersForHost(): List<String> = synchronized(lock) {
        players.filter { it.id in finalParticipantIds }.map { p -> "${p.avatar} ${p.name}: ${p.finalAnswer?.let { (finalQuestion?.optJSONArray("options")?.optString(it) ?: "—") } ?: "ожидается"}" }
    }

    fun finalWagerValues(): Map<String, Int> = synchronized(lock) { players.filter { it.id in finalParticipantIds }.mapNotNull { p -> p.finalWager?.let { p.id to it } }.toMap() }
    fun finalAnswerValues(): Map<String, Int> = synchronized(lock) { players.filter { it.id in finalParticipantIds }.mapNotNull { p -> p.finalAnswer?.let { p.id to it } }.toMap() }
    fun finalParticipantIds(): Set<String> = synchronized(lock) { finalParticipantIds.toSet() }

    fun startFinalAnswer() { synchronized(lock) { check(phase == "FINAL_WAGER"); check(players.filter { it.id in finalParticipantIds }.all { it.finalWager != null }); check(finalQuestion != null); phase = "FINAL_ANSWER" } }

    fun revealFinal(correctIndex: Int, correctText: String) {
        synchronized(lock) {
            check(phase == "FINAL_ANSWER")
            finalQuestion?.put("correctIndex", correctIndex)?.put("correctText", correctText)
            finalResolved = true
            phase = "FINAL_REVEAL"
        }
    }

    fun publishQuestion(theme: String, price: Int, text: String, options: List<String>, durationSeconds: Int = 60, eventTitle: String? = null, eventDescription: String? = null) {
        synchronized(lock) {
            this.eventTitle = eventTitle
            this.eventDescription = eventDescription
            question = JSONObject()
                .put("theme", theme)
                .put("price", price)
                .put("text", text)
                .put("options", JSONArray(options))
            players.forEach { it.answer = null; it.answeredAt = null; it.eventValue = null }
            deadline = System.currentTimeMillis() + durationSeconds * 1000L
            lastResult = null
            phase = "QUESTION"
        }
    }

    fun revealAnswer(correctIndex: Int, correctText: String) {
        synchronized(lock) {
            phase = "REVEAL"
            question?.put("correctIndex", correctIndex)?.put("correctText", correctText)
            lastResult = JSONObject().put("correctIndex", correctIndex).put("correctText", correctText)
        }
    }

    fun closeQuestion() {
        synchronized(lock) { phase = "BOARD"; question = null; lastResult = null; eventTitle = null; eventDescription = null; deadline = 0L }
    }

    fun lobby() {
        synchronized(lock) { phase = "LOBBY"; question = null; lastResult = null; eventTitle = null; eventDescription = null; deadline = 0L }
    }

    fun playerNames(): List<String> = synchronized(lock) {
        val now = System.currentTimeMillis()
        players.removeAll { now - it.lastSeen > 30000L }
        players.map { it.name }
    }

    fun playerInfo(): List<Pair<String, String>> = synchronized(lock) {
        val now = System.currentTimeMillis()
        players.removeAll { now - it.lastSeen > 30000L }
        players.map { it.id to it.name }
    }

    fun snapshotForHost(): Pair<Int, Int> = synchronized(lock) {
        players.count { it.answer != null } to players.size
    }

    fun answerValues(): Map<String, Int> = synchronized(lock) {
        players.mapNotNull { p -> p.answer?.let { p.id to it } }.toMap()
    }

    fun eventValue(playerId: String): Int? = synchronized(lock) { players.firstOrNull { it.id == playerId }?.eventValue }

    fun eventActionsForHost(): List<String> = synchronized(lock) {
        players.mapNotNull { p -> p.eventValue?.let { "${p.avatar} ${p.name}: ${it}" } }
    }

    fun answersForHost(): List<String> = synchronized(lock) {
        val options = question?.optJSONArray("options")
        players.map { p ->
            val selected = p.answer?.let { index -> options?.optString(index, "—") } ?: "Нет ответа"
            "${p.avatar} ${p.name}: $selected"
        }
    }

    override fun serve(session: IHTTPSession): Response {
        val path = session.uri
        if (session.method == Method.OPTIONS) return response(Response.Status.OK, "text/plain", "").apply {
            addHeader("Access-Control-Allow-Origin", "*")
            addHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
            addHeader("Access-Control-Allow-Headers", "Content-Type")
        }
        if (path == "/" && session.method == Method.GET) return response(Response.Status.OK, "text/html; charset=utf-8", PAGE)
        if (path == "/api/join" && session.method == Method.POST) return try {
            val data = readBody(session)
            val name = data.optString("name").trim().take(20)
            val avatar = data.optString("avatar", "🙂").take(8)
            if (name.isBlank()) return json(400, JSONObject().put("error", "Введите имя"))
            synchronized(lock) {
                val now = System.currentTimeMillis()
                players.removeAll { now - it.lastSeen > 30000L }
                if (players.size >= 10) return json(409, JSONObject().put("error", "Комната заполнена"))
                if (phase != "LOBBY" && phase != "BOARD") return json(409, JSONObject().put("error", "Игра уже идёт"))
                if (players.any { it.name.equals(name, true) }) return json(409, JSONObject().put("error", "Это имя уже занято"))
                val player = RoomPlayer(UUID.randomUUID().toString(), name, avatar)
                players.add(player)
                json(200, JSONObject().put("id", player.id).put("name", player.name))
            }
        } catch (_: Exception) { json(400, JSONObject().put("error", "Некорректный запрос")) }
        if (path == "/api/leave" && session.method == Method.POST) return try {
            val id = readBody(session).optString("id")
            synchronized(lock) { players.removeAll { it.id == id } }
            json(200, JSONObject().put("ok", true))
        } catch (_: Exception) { json(400, JSONObject().put("error", "Некорректный запрос")) }
        if (path == "/api/answer" && session.method == Method.POST) return try {
            val data = readBody(session)
            val id = data.optString("id")
            val choice = data.optInt("choice", -1)
            synchronized(lock) {
                if (phase != "QUESTION") return json(409, JSONObject().put("error", "Сейчас нельзя отвечать"))
                if (System.currentTimeMillis() > deadline) return json(409, JSONObject().put("error", "Время вышло"))
                val player = players.firstOrNull { it.id == id } ?: return json(404, JSONObject().put("error", "Игрок не найден"))
                val options = question?.optJSONArray("options")
                if (options == null || choice !in 0 until options.length()) return json(400, JSONObject().put("error", "Выбери вариант ответа"))
                if (player.answer != null) return json(409, JSONObject().put("error", "Ответ уже принят"))
                player.answer = choice
                player.answeredAt = System.currentTimeMillis()
                player.lastSeen = System.currentTimeMillis()
                json(200, JSONObject().put("ok", true))
            }
        } catch (_: Exception) { json(400, JSONObject().put("error", "Некорректный запрос")) }
        if (path == "/api/event-action" && session.method == Method.POST) return try {
            val data = readBody(session)
            val id = data.optString("id")
            val value = data.optInt("value", -1)
            synchronized(lock) {
                if (phase != "QUESTION" || eventTitle !in listOf("АУКЦИОН", "СТАВКА")) {
                    return json(409, JSONObject().put("error", "Сейчас нельзя отправить ставку"))
                }
                if (value !in 0..1000000) return json(400, JSONObject().put("error", "Укажи корректное число"))
                val player = players.firstOrNull { it.id == id } ?: return json(404, JSONObject().put("error", "Игрок не найден"))
                if (player.eventValue != null) return json(409, JSONObject().put("error", "Ставка уже принята"))
                player.eventValue = value
                player.lastSeen = System.currentTimeMillis()
                json(200, JSONObject().put("ok", true))
            }
        } catch (_: Exception) { json(400, JSONObject().put("error", "Некорректный запрос")) }
        if (path == "/api/final-wager" && session.method == Method.POST) return try {
            val data = readBody(session); val id = data.optString("id"); val value = data.optInt("value", -1)
            synchronized(lock) {
                if (phase != "FINAL_WAGER") return json(409, JSONObject().put("error", "Сейчас ставки не принимаются"))
                if (id !in finalParticipantIds) return json(403, JSONObject().put("error", "Ты не прошёл в финал"))
                val p = players.firstOrNull { it.id == id } ?: return json(404, JSONObject().put("error", "Игрок не найден"))
                if (p.finalWager != null) return json(409, JSONObject().put("error", "Ставка уже принята"))
                if (value < 0 || value > (finalMaxWagers[id] ?: 0)) return json(400, JSONObject().put("error", "Ставка не может превышать твой счёт"))
                p.finalWager = value; p.lastSeen = System.currentTimeMillis()
                json(200, JSONObject().put("ok", true))
            }
        } catch (_: Exception) { json(400, JSONObject().put("error", "Некорректная ставка")) }
        if (path == "/api/final-answer" && session.method == Method.POST) return try {
            val data = readBody(session); val id = data.optString("id"); val choice = data.optInt("choice", -1)
            synchronized(lock) {
                if (phase != "FINAL_ANSWER") return json(409, JSONObject().put("error", "Финальный ответ сейчас закрыт"))
                if (id !in finalParticipantIds) return json(403, JSONObject().put("error", "Ты не участвуешь в финале"))
                val p = players.firstOrNull { it.id == id } ?: return json(404, JSONObject().put("error", "Игрок не найден"))
                val opts = finalQuestion?.optJSONArray("options") ?: return json(409, JSONObject().put("error", "Вопрос не найден"))
                if (choice !in 0 until opts.length()) return json(400, JSONObject().put("error", "Выбери вариант"))
                if (p.finalAnswer != null) return json(409, JSONObject().put("error", "Ответ уже отправлен"))
                p.finalAnswer = choice; p.lastSeen = System.currentTimeMillis()
                json(200, JSONObject().put("ok", true))
            }
        } catch (_: Exception) { json(400, JSONObject().put("error", "Некорректный ответ")) }
        if (path == "/api/state" && session.method == Method.GET) return json(200, snapshot(session.parameters["id"]?.firstOrNull()))
        return response(Response.Status.NOT_FOUND, "text/plain", "Not found")
    }

    private fun snapshot(playerId: String?): JSONObject = synchronized(lock) {
        val now = System.currentTimeMillis()
        players.removeAll { now - it.lastSeen > 30000L }
        if (!playerId.isNullOrBlank()) players.firstOrNull { it.id == playerId }?.lastSeen = now
        val people = JSONArray()
        players.forEachIndexed { index, p ->
            val item = JSONObject().put("number", index + 1).put("id", p.id)
                .put("name", p.name).put("avatar", p.avatar).put("answered", p.answer != null).put("eventSubmitted", p.eventValue != null)
            if (phase == "REVEAL" && p.answer != null) item.put("answer", p.answer)
            people.put(item)
        }
        val remaining = if (phase == "QUESTION") ((deadline - System.currentTimeMillis()).coerceAtLeast(0L) / 1000L).toInt() else 0
        val q = question?.let { JSONObject(it.toString()).apply {
            if (phase != "REVEAL") { remove("correctIndex"); remove("correctText") }
        } }
        val fq = finalQuestion?.let { JSONObject(it.toString()).apply { if (phase != "FINAL_REVEAL") { remove("correctIndex"); remove("correctText") } } }
        val finalPeople = JSONArray()
        players.filter { it.id in finalParticipantIds }.forEach { p -> finalPeople.put(JSONObject().put("id",p.id).put("name",p.name).put("avatar",p.avatar).put("wagered",p.finalWager != null).put("answered",p.finalAnswer != null)) }
        JSONObject().put("phase", phase).put("players", people).put("finalPlayers", finalPeople).put("finalThemes", JSONArray(finalThemes)).put("finalQuestion", fq).put("finalWagered", players.count { it.id in finalParticipantIds && it.finalWager != null }).put("finalAnswered", players.count { it.id in finalParticipantIds && it.finalAnswer != null }).put("limit", 10)
            .put("eventTitle", eventTitle ?: JSONObject.NULL).put("eventDescription", eventDescription ?: JSONObject.NULL)
            .put("question", q).put("remainingSeconds", remaining)
            .put("answeredCount", players.count { it.answer != null })
    }

    private fun readBody(session: IHTTPSession): JSONObject {
        val files = HashMap<String, String>()
        session.parseBody(files)
        return JSONObject(files["postData"] ?: "{}")
    }

    private fun json(status: Int, body: JSONObject): Response {
        val code = when (status) {
            200 -> Response.Status.OK
            404 -> Response.Status.NOT_FOUND
            403 -> Response.Status.FORBIDDEN
            409 -> Response.Status.CONFLICT
            else -> Response.Status.BAD_REQUEST
        }
        return response(code, "application/json; charset=utf-8", body.toString())
    }

    private fun response(status: Response.Status, mime: String, body: String): Response =
        newFixedLengthResponse(status, mime, body).apply {
            addHeader("Access-Control-Allow-Origin", "*")
            addHeader("Cache-Control", "no-store")
        }

    companion object {
        private val PAGE = """<!doctype html><html lang="ru"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="theme-color" content="#101522"><title>Свой ход</title>
<style>
*{box-sizing:border-box}body{margin:0;background:radial-gradient(circle at top,#253654,#101522 65%);color:#fff;font:17px system-ui,Arial;min-height:100vh;padding:20px;display:grid;place-items:center}.card{width:min(500px,100%);background:#1b2639;border:1px solid #ffffff18;border-radius:26px;padding:24px;box-shadow:0 18px 55px #0007}h1{font-size:30px;margin:0 0 8px}p,.muted{color:#b9c5d8}.muted{font-size:14px}input,button{width:100%;padding:15px;border:0;border-radius:14px;font-size:17px;margin-top:12px}input{background:#fff;color:#111}.primary{background:#91adff;color:#10182a;font-weight:800}.choice{background:#33445f;color:#fff;text-align:left}.choice:disabled{opacity:.6}.avatars{display:flex;gap:8px;flex-wrap:wrap;margin:15px 0}.avatars button{width:48px;padding:10px;margin:0;background:#33425b;color:white}.avatars button.sel{background:#91adff;color:#10182a}.hidden{display:none}.timer{font-size:38px;font-weight:800;color:#a9c1ff}.player{padding:10px 0;border-bottom:1px solid #ffffff18}.good{color:#8ce5b2}.bad{color:#ffb5a8}
</style></head><body><main class="card"><h1>Свой ход</h1><p id="subtitle">Подключение к игровой комнате</p>
<section id="join"><input id="name" maxlength="20" placeholder="Твоё имя"><div class="avatars" id="avatars"></div><button class="primary" id="joinBtn">Войти в игру</button></section>
<section id="game" class="hidden"><div id="status" class="muted">Ожидание начала игры</div><div id="question"></div><div id="choices"></div><div id="feedback"></div><div id="players" class="muted"></div><button id="leaveBtn" class="choice">Выйти из комнаты</button></section>
</main><script>
const $=s=>document.querySelector(s);let avatar='😀',playerId=localStorage.svoyhodPlayer||'',sent=false,lastPhase='';
const choices=['😀','😎','🦊','🐼','🐸','🐱','🐯','🐵','🦄','🤖'];choices.forEach(a=>{let b=document.createElement('button');b.textContent=a;if(a===avatar)b.classList.add('sel');b.onclick=()=>{avatar=a;[...$('#avatars').children].forEach(x=>x.classList.toggle('sel',x.textContent===a))};$('#avatars').append(b)});
$('#joinBtn').onclick=async()=>{let name=$('#name').value.trim();if(!name){$('#subtitle').textContent='Введи имя';return}try{let r=await fetch('/api/join',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({name,avatar})});let d=await r.json();if(!r.ok)throw Error(d.error);playerId=d.id;localStorage.svoyhodPlayer=playerId;$('#join').classList.add('hidden');$('#game').classList.remove('hidden');poll()}catch(e){$('#subtitle').textContent=e.message}};
function render(d){let me=d.players.find(p=>p.id===playerId);if(!me){localStorage.removeItem('svoyhodPlayer');playerId='';sent=false;lastPhase='';$('#join').classList.remove('hidden');$('#game').classList.add('hidden');$('#subtitle').textContent='Сессия истекла. Войди в комнату заново.';return}
$('#players').innerHTML='В комнате: '+d.players.map(p=>p.avatar+' '+esc(p.name)+(p.answered?' ✓':'')).join(' · ');
if(d.phase==='QUESTION'&&d.question){let q=d.question;$('#status').innerHTML=(d.eventTitle?'<div class="muted"><b>'+esc(d.eventTitle)+'</b><br>'+esc(d.eventDescription||'')+'</div>':'')+'<div class="timer">'+d.remainingSeconds+' сек.</div><div class="muted">'+d.answeredCount+'/'+d.players.length+' ответили</div>';$('#question').innerHTML='<h2>'+esc(q.theme)+'</h2><h2>'+esc(q.text)+'</h2>';
if(lastPhase!=='QUESTION')sent=false;$('#choices').innerHTML='';if((d.eventTitle==='АУКЦИОН'||d.eventTitle==='СТАВКА')&&!me.eventSubmitted){let wrap=document.createElement('div');let field=document.createElement('input');field.type='number';field.min='0';field.max='1000000';field.placeholder=d.eventTitle==='АУКЦИОН'?'Твоя ставка в торгах':'Размер ставки';let send=document.createElement('button');send.className='choice';send.textContent='Отправить';send.onclick=()=>eventAction(Number(field.value));wrap.append(field,send);$('#choices').append(wrap);$('#feedback').textContent='Отправь число ведущему.'}else if(me.answered){$('#feedback').textContent='Ответ принят. Ждём остальных игроков.'}else{q.options.forEach((v,i)=>{let b=document.createElement('button');b.className='choice';b.textContent=(i+1)+'. '+v;b.onclick=()=>answer(i);$('#choices').append(b)});$('#feedback').textContent=(d.eventTitle==='АУКЦИОН'||d.eventTitle==='СТАВКА')?'Ставка принята. Теперь выбери ответ.':'Выбери один вариант ответа.'}
}else if(d.phase==='FINAL_THEME'){ $('#status').textContent='Финал: выбор темы'; $('#question').textContent='На телевизоре ведущий убирает темы по одной.'; $('#choices').innerHTML=''; $('#feedback').textContent='Участвуют игроки с положительным счётом.' }
else if(d.phase==='FINAL_WAGER'){ $('#status').textContent='Финал: ставки · '+d.finalWagered+'/'+d.finalPlayers.length; $('#question').innerHTML='<h2>Тема: '+esc(d.finalThemes[0]||'')+'</h2><p>Только участники финала могут сделать ставку в пределах своего счёта.</p>'; $('#choices').innerHTML=''; if(d.finalPlayers.some(p=>p.id===playerId)&&!d.finalPlayers.find(p=>p.id===playerId).wagered){let f=document.createElement('input');f.type='number';f.min='0';f.placeholder='Твоя ставка';let b=document.createElement('button');b.className='choice';b.textContent='Зафиксировать ставку';b.onclick=()=>finalWager(Number(f.value));$('#choices').append(f,b)}else $('#feedback').textContent='Ставка зафиксирована или ты не прошёл в финал.' }
else if(d.phase==='FINAL_ANSWER'){ let q=d.finalQuestion; $('#status').textContent='Финал: ответ · '+d.finalAnswered+'/'+d.finalPlayers.length; $('#question').innerHTML='<h2>'+esc(q.theme)+'</h2><h2>'+esc(q.text)+'</h2>'; $('#choices').innerHTML=''; let mef=d.finalPlayers.find(p=>p.id===playerId); if(mef&&!mef.answered){q.options.forEach((v,i)=>{let b=document.createElement('button');b.className='choice';b.textContent=(i+1)+'. '+v;b.onclick=()=>finalAnswer(i);$('#choices').append(b)})}else $('#feedback').textContent='Ответ принят или ты не участвуешь в финале.' }
else if(d.phase==='FINAL_REVEAL'){ $('#status').textContent='Финал завершён'; $('#question').innerHTML='<h2>Правильный ответ: '+esc(d.finalQuestion.correctText)+'</h2>'; $('#choices').innerHTML=''; $('#feedback').textContent='Результаты финала объявляет ведущий на телевизоре.' }
else if(d.phase==='REVEAL'&&d.question){$('#status').textContent='Ответ раскрыт';$('#question').innerHTML='<h2>'+esc(d.question.text)+'</h2><h2 class="good">Правильный ответ: '+esc(d.question.correctText)+'</h2>';$('#choices').innerHTML='';$('#feedback').textContent=me.answer===d.question.correctIndex?'Твой ответ верный!':'Раунд завершён.'}
else{$('#status').textContent=d.phase==='LOBBY'?'Ожидаем ведущего.':'Ожидание следующего вопроса';$('#question').textContent='';$('#choices').innerHTML='';$('#feedback').textContent='Оставь страницу открытой.'}
lastPhase=d.phase}
async function finalWager(value){try{let r=await fetch('/api/final-wager',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({id:playerId,value})});let d=await r.json();if(!r.ok)throw Error(d.error);$('#feedback').textContent='Финальная ставка принята';await poll()}catch(e){$('#feedback').textContent=e.message}}
async function finalAnswer(choice){try{let r=await fetch('/api/final-answer',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({id:playerId,choice})});let d=await r.json();if(!r.ok)throw Error(d.error);$('#feedback').textContent='Финальный ответ принят';$('#choices').innerHTML=''}catch(e){$('#feedback').textContent=e.message}}
async function eventAction(value){if(!Number.isInteger(value)||value<0){$('#feedback').textContent='Введи неотрицательное число';return}try{let r=await fetch('/api/event-action',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({id:playerId,value})});let d=await r.json();if(!r.ok)throw Error(d.error);$('#feedback').textContent='Ставка принята!';await poll()}catch(e){$('#feedback').textContent=e.message}}
async function answer(choice){if(sent)return;sent=true;try{let r=await fetch('/api/answer',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({id:playerId,choice})});let d=await r.json();if(!r.ok)throw Error(d.error);$('#feedback').textContent='Ответ принят!';$('#choices').innerHTML=''}catch(e){sent=false;$('#feedback').textContent=e.message}}
$('#leaveBtn').onclick=async()=>{try{await fetch('/api/leave',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({id:playerId})})}catch(e){}localStorage.removeItem('svoyhodPlayer');playerId='';$('#join').classList.remove('hidden');$('#game').classList.add('hidden');$('#subtitle').textContent='Ты вышел из комнаты'};
function esc(s){return String(s).replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]))}
async function poll(){try{let r=await fetch('/api/state?id='+encodeURIComponent(playerId),{cache:'no-store'});render(await r.json())}catch(e){$('#status').textContent='Нет связи с телевизором'}setTimeout(poll,1000)}
if(playerId){$('#join').classList.add('hidden');$('#game').classList.remove('hidden');poll()}
</script></body></html>"""
    }
}
package ru.svoyhod

import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.UUID

data class RoomPlayer(val id: String, val name: String, val avatar: String)

class RoomServer : NanoHTTPD(8080) {
    private val lock = Any()
    private val players = mutableListOf<RoomPlayer>()

    fun localUrl(): String? {
        return try {
            NetworkInterface.getNetworkInterfaces().toList()
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
                ?.let { "http://${it.hostAddress}:8080" }
        } catch (_: Exception) { null }
    }

    override fun serve(session: IHTTPSession): Response {
        val path = session.uri
        if (session.method == Method.OPTIONS) {
            return newFixedLengthResponse(Response.Status.OK, "text/plain", "").apply {
                addHeader("Access-Control-Allow-Origin", "*")
                addHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
                addHeader("Access-Control-Allow-Headers", "Content-Type")
            }
        }
        if (path == "/" && session.method == Method.GET) {
            return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", PAGE)
        }
        if (path == "/api/join" && session.method == Method.POST) {
            return try {
                val files = HashMap<String, String>()
                session.parseBody(files)
                val data = JSONObject(files["postData"] ?: "{}")
                val name = data.optString("name").trim().take(20)
                val avatar = data.optString("avatar", "🙂").take(8)
                if (name.isBlank()) return json(400, JSONObject().put("error", "Введите имя"))
                synchronized(lock) {
                    if (players.size >= 10) return json(409, JSONObject().put("error", "Комната заполнена"))
                    val player = RoomPlayer(UUID.randomUUID().toString(), name, avatar)
                    players.add(player)
                    json(200, JSONObject().put("id", player.id).put("name", player.name))
                }
            } catch (_: Exception) { json(400, JSONObject().put("error", "Некорректный запрос")) }
        }
        if (path == "/api/leave" && session.method == Method.POST) {
            val files = HashMap<String, String>()
            return try {
                session.parseBody(files)
                val id = JSONObject(files["postData"] ?: "{}").optString("id")
                synchronized(lock) { players.removeAll { it.id == id } }
                json(200, JSONObject().put("ok", true))
            } catch (_: Exception) { json(400, JSONObject().put("error", "Некорректный запрос")) }
        }
        if (path == "/api/state" && session.method == Method.GET) {
            val array = JSONArray()
            synchronized(lock) { players.forEachIndexed { index, p ->
                array.put(JSONObject().put("number", index + 1).put("id", p.id).put("name", p.name).put("avatar", p.avatar))
            } }
            return json(200, JSONObject().put("players", array).put("limit", 10))
        }
        return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found")
    }

    private fun json(status: Int, body: JSONObject): Response {
        val code = when (status) { 200 -> Response.Status.OK; 409 -> Response.Status.CONFLICT; else -> Response.Status.BAD_REQUEST }
        return newFixedLengthResponse(code, "application/json; charset=utf-8", body.toString()).apply {
            addHeader("Access-Control-Allow-Origin", "*")
        }
    }

    companion object {
        private val PAGE = """<!doctype html><html lang="ru"><meta name="viewport" content="width=device-width,initial-scale=1"><meta charset="utf-8"><title>Свой ход</title>
<style>*{box-sizing:border-box}body{margin:0;background:#101522;color:#fff;font:18px Arial;display:grid;min-height:100vh;place-items:center;padding:22px}.card{width:min(440px,100%);background:#1c2638;border-radius:24px;padding:26px;box-shadow:0 12px 40px #0006}h1{margin:0 0 8px;font-size:32px}p{color:#b9c5d8}input,button{width:100%;padding:16px;border:0;border-radius:13px;font-size:18px;margin-top:12px}input{background:#fff;color:#111}button{background:#7c9cff;color:#081020;font-weight:bold}.avatars{display:flex;gap:8px;flex-wrap:wrap;margin-top:14px}.avatars button{width:52px;padding:10px;margin:0;background:#33425b;color:white}.avatars button.sel{background:#7c9cff}#msg{min-height:26px;color:#ffb6a8}</style>
<div class="card"><h1>Свой ход</h1><p>Подключение к игровой комнате. Придумай имя и выбери аватар.</p><input id="name" maxlength="20" placeholder="Твоё имя"><div class="avatars" id="avatars"></div><button id="join">Войти в игру</button><div id="msg"></div><div id="ok" hidden>Ты в игре! Оставь эту страницу открытой.</div></div>
<script>let avatar='😀';const choices=['😀','😎','🦊','🐼','🐸','🐱','🐯','🐵','🦄','🤖'];const box=document.querySelector('#avatars');choices.forEach(a=>{let b=document.createElement('button');b.textContent=a;if(a===avatar)b.classList.add('sel');b.onclick=()=>{avatar=a;[...box.children].forEach(x=>x.classList.toggle('sel',x.textContent===a))};box.append(b)});document.querySelector('#join').onclick=async()=>{let name=document.querySelector('#name').value.trim();if(!name){document.querySelector('#msg').textContent='Введи имя';return}try{let r=await fetch('/api/join',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({name,avatar})});let d=await r.json();if(!r.ok)throw Error(d.error||'Ошибка');document.querySelector('#msg').textContent='';document.querySelector('#ok').hidden=false;document.querySelector('#join').disabled=true;document.querySelector('#name').disabled=true;localStorage.svoyhodPlayer=d.id}catch(e){document.querySelector('#msg').textContent=e.message}};</script></html>"""
    }
}
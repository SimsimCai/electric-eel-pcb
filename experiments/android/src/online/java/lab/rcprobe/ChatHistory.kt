package lab.rcprobe

import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

internal fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

internal class ChatHistory(private val root: File) {
    private val index = AtomicFile(File(root, "chats.json"))
    val chats = if (index.baseFile.exists()) JSONArray(index.readFully().decodeToString()) else JSONArray()

    init {
        var recovered = false
        for (chat in chats.objects()) for (turn in chat.getJSONArray("turns").objects()) {
            if (turn.optString("status") in listOf("RUNNING", "QUEUED")) {
                turn.put("status", "FAILED").put("message", "上次运行已中断。可以再次发送这条需求。")
                recovered = true
            }
        }
        if (recovered) save()
    }

    fun newChat(title: String): JSONObject = JSONObject().put("id", UUID.randomUUID().toString())
        .put("title", title.take(48)).put("turns", JSONArray()).also { chats.put(it) }

    fun append(chat: JSONObject, wish: String, provider: String, model: String): JSONObject {
        val turn = JSONObject().put("id", UUID.randomUUID().toString()).put("wish", wish)
            .put("provider", provider).put("model", model).put("status", "QUEUED")
        chat.getJSONArray("turns").put(turn)
        chat.put("updated", System.currentTimeMillis())
        save()
        return turn
    }

    fun context(chat: JSONObject, current: JSONObject): String {
        val previous = JSONArray()
        for (turn in chat.getJSONArray("turns").objects()) {
            if (turn === current) break
            val measured = turn.optJSONArray("simulations")?.objects()?.lastOrNull()
            previous.put(JSONObject().put("wish", turn.getString("wish")).put("status", turn.getString("status"))
                .put("plan", turn.optJSONObject("plan")).put("measurement", measured).put("message", turn.optString("message")))
        }
        return previous.toString()
    }

    fun folder(turn: JSONObject) = File(root, "turns/" + turn.getString("id"))

    fun save() {
        val stream = index.startWrite()
        try {
            stream.write(chats.toString().toByteArray())
            index.finishWrite(stream)
        } catch (e: java.io.IOException) {
            index.failWrite(stream)
            throw e
        }
    }
}

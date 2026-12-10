package lab.rcprobe

import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONObject
import java.io.File

class ReplayActivity : ProbeActivity() {
    override val pageQuery = "?replay"

    override fun attachAgent(page: WebView) {
        val input = JSONObject(File(filesDir, "catalog-replay.json").readText())
        val calls = mutableListOf("plan_design" to input.getJSONObject("plan"))
        val searches = input.getJSONArray("searches")
        for (i in 0 until searches.length()) calls += "search_parts" to searches.getJSONObject(i)
        calls += "simulate_design" to input.getJSONObject("design")
        val revision = input.optString("revision")
        calls += "route_and_export" to JSONObject().put("revision",revision)
        calls += "finish" to JSONObject().put("revision",revision).put("mode","offline-replay")
        fun run(index: Int) {
            val (name,args) = calls[index]
            page.evaluateJavascript("window.runEdaTool($index," + JSONObject.quote(name) + "," + args + ")", null)
        }
        page.addJavascriptInterface(object {
            @JavascriptInterface fun ready() = runOnUiThread { run(0) }
            @JavascriptInterface fun complete(id: Int, value: String, error: String) = runOnUiThread {
                if (error.isNotEmpty()) File(cacheDir,"replay-error.txt").writeText(error)
                else {
                    if (calls[id].first=="simulate_design") {
                        val measured=JSONObject(value)
                        File(cacheDir,"replay-measured.json").writeText(value)
                        if (revision.isEmpty())
                            for ((name,args) in calls) if (name in listOf("route_and_export","finish"))
                                args.put("revision",measured.getString("revision"))
                    }
                    if (id + 1 < calls.size) run(id + 1)
                }
            }
        },"KoogBridge")
    }
}

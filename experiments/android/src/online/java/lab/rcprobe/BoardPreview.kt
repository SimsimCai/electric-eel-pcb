package lab.rcprobe

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import org.json.JSONObject

/** All board coordinates are in millimetres, relative to the board centre with Y up. */
internal class BoardPreview(context: Context, private val geometry: JSONObject) : View(context) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)

    init { contentDescription = "本轮实布 PCB，顶层和底层铜线、焊盘及钻孔" }

    override fun onDraw(canvas: Canvas) {
        val w = geometry.getDouble("width").toFloat()
        val h = geometry.getDouble("height").toFloat()
        val scale = minOf(width / (w + 2), height / (h + 2))
        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(scale, -scale)
        ink.color = Color.rgb(15, 65, 61)
        canvas.drawRoundRect(-w/2, -h/2, w/2, h/2, 0.35f, 0.35f, ink)
        val segments = geometry.getJSONArray("segments")
        for (layer in listOf("bottom", "top")) for (i in 0 until segments.length()) {
            val a = segments.getJSONArray(i)
            if (a.getString(5) != layer) continue
            ink.color = if (layer == "top") Color.rgb(247, 192, 116) else Color.rgb(112, 184, 239)
            ink.strokeWidth = a.getDouble(4).toFloat()
            ink.strokeCap = Paint.Cap.ROUND
            canvas.drawLine(a.getDouble(0).toFloat(), a.getDouble(1).toFloat(), a.getDouble(2).toFloat(), a.getDouble(3).toFloat(), ink)
        }
        val pads = geometry.getJSONArray("pads")
        for (i in 0 until pads.length()) {
            val p = pads.getJSONArray(i)
            val x = p.getDouble(0).toFloat(); val y = p.getDouble(1).toFloat()
            val a = p.getDouble(2).toFloat()/2; val b = p.getDouble(3).toFloat()/2
            ink.color = Color.rgb(251, 223, 158)
            if (p.getBoolean(5)) canvas.drawRect(x-a, y-b, x+a, y+b, ink)
            else canvas.drawOval(x-a, y-b, x+a, y+b, ink)
            ink.color = Color.rgb(18, 36, 37)
            canvas.drawCircle(x, y, p.getDouble(4).toFloat()/2, ink)
        }
        canvas.scale(1f, -1f)
        ink.color = Color.WHITE
        ink.typeface = Typeface.MONOSPACE
        ink.textSize = 0.85f
        val labels = geometry.getJSONArray("labels")
        for (i in 0 until labels.length()) {
            val l = labels.getJSONArray(i)
            canvas.drawText(l.getString(0), l.getDouble(1).toFloat(), -l.getDouble(2).toFloat() + 0.8f, ink)
        }
        canvas.restore()
    }
}

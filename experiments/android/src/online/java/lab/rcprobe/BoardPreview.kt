package lab.rcprobe

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import org.json.JSONObject
import kotlin.math.hypot

/** All board coordinates are in millimetres, relative to the board centre with Y up. */
internal class BoardPreview(context: Context, private val geometry: JSONObject) : View(context) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private var guide: BoardGuide? = null
    private var selected: GuidePin? = null
    private var onProbe: ((GuidePin) -> Unit)? = null
    private var scale = 1f

    init { contentDescription = "本轮实布 PCB，顶层和底层铜线、焊盘及钻孔" }

    fun enableProbes(board: BoardGuide, select: (GuidePin) -> Unit) {
        guide = board
        onProbe = select
        isClickable = true
    }

    fun highlight(pin: GuidePin) {
        selected = pin
        contentDescription = "顶视图，已选择 $pin"
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val board = guide ?: return super.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val x = (event.x - width/2f)/scale
            val y = (height/2f - event.y)/scale
            fun distance(p: GuidePin) = hypot(x-p.x, y-p.y)
            val nearest = board.pins.minBy { distance(it) }
            if (distance(nearest)*scale <= 22*resources.displayMetrics.density) {
                val probe = if (nearest in board.probes) nearest else board.probes.first { it.net == nearest.net }
                onProbe?.invoke(probe)
                performClick()
            }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val w = geometry.getDouble("width").toFloat()
        val h = geometry.getDouble("height").toFloat()
        scale = minOf(width / (w + 2), height / (h + 2))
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
        selected?.let { pin ->
            val board = requireNotNull(guide)
            ink.style = Paint.Style.STROKE
            ink.strokeWidth = 0.24f
            ink.color = Color.rgb(80, 250, 201)
            for (p in board.pins) if (p.net == pin.net) canvas.drawCircle(p.x,p.y,0.97f,ink)
            val ground = board.ground(pin)
            ink.color = Color.WHITE
            canvas.drawCircle(ground.x,ground.y,1.15f,ink)
            if (pin.net != "0") {
                ink.color = Color.rgb(255, 98, 87)
                ink.strokeWidth = 0.4f
                canvas.drawCircle(pin.x,pin.y,1.16f,ink)
            }
            ink.style = Paint.Style.FILL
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

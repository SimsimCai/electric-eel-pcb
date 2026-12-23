package lab.rcprobe

import android.app.Activity
import android.app.AlertDialog
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.*

internal fun BoardGuide.show(
    host: Activity, readMeter: (((String) -> Unit) -> Unit)? = null, save: (String) -> Unit
) {
    val builder = AlertDialog.Builder(host)
    val context = builder.context
    fun dp(n: Int) = (n * context.resources.displayMetrics.density + 0.5f).toInt()
    val body = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20),dp(8),dp(20),dp(8))
    }
    fun label(size: Float) = TextView(context).apply {
        textSize = size
        setPadding(0,dp(4),0,dp(4))
        body.addView(this)
    }
    val board = BoardPreview(context, geometry)
    body.addView(board, -1, dp(150))
    val select = Spinner(context).apply {
        contentDescription = "选择测量脚"
        adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, probes)
        body.addView(this, -1, dp(48))
    }
    val leads = label(16f)
    val reading = label(15f)
    label(13f).text = conditions
    val row = LinearLayout(context).apply { body.addView(this) }
    val input = EditText(context).apply {
        hint = "实测 V"
        contentDescription = "实测直流电压（伏）"
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        imeOptions = EditorInfo.IME_ACTION_DONE
        row.addView(this, LinearLayout.LayoutParams(0,-2,1f))
    }
    val result = label(15f).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    input.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) { result.text = "" }
    })
    if (readMeter != null) {
        row.addView(Button(context).apply {
            text = "识别表盘"
            minWidth = 0
            setOnClickListener {
                val point = select.selectedItem
                readMeter { volts ->
                    if (point == select.selectedItem && input.isAttachedToWindow) {
                        input.setText(volts)
                        result.text = "请确认表盘读数，再点核对"
                    }
                }
            }
        })
    }
    val checkButton = Button(context).apply {
        text = "核对"
        minWidth = dp(56)
        setOnClickListener {
            val v = input.text.toString().trim().replace(',', '.').toDoubleOrNull()
            if (v == null || !v.isFinite()) input.error = "请填写电压值"
            else result.text = compare(select.selectedItem as GuidePin, v)
        }
        row.addView(this)
    }
    input.setOnEditorActionListener { _, action, _ -> action == EditorInfo.IME_ACTION_DONE && checkButton.performClick() }
    for (note in notes) label(13f).text = note
    board.enableProbes(this) { pin -> select.setSelection(probes.indexOf(pin)) }
    select.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onNothingSelected(parent: AdapterView<*>) = Unit
        override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
            val pin = probes[position]
            board.highlight(pin)
            val isGround = pin.net == "0"
            leads.text = if (isGround) "参考地 · ${pin.id}" else "红表笔 ${pin.id}　黑表笔 ${ground(pin).id}"
            reading.text = expected(pin)
            row.visibility = if (isGround) View.GONE else View.VISIBLE
            input.text.clear()
            input.error = null
            result.text = ""
        }
    }
    builder.setTitle("接线与调试")
        .setView(ScrollView(context).apply { addView(body) })
        .setNeutralButton("保存说明书") { _, _ -> save(BoardGuide.FILENAME) }
        .setPositiveButton("关闭", null).show()
}

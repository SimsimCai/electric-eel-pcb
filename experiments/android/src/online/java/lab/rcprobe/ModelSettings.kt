package lab.rcprobe

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.content.res.Configuration
import android.text.InputType
import android.view.Gravity
import android.view.WindowManager
import android.widget.*

internal class ModelSettings(private val host: Activity) {
    private val prefs = host.getSharedPreferences("models", Context.MODE_PRIVATE)
    private val keys = mutableMapOf<String,String>()
    private var session: Pair<String,String>? = null
    val provider get() = session?.first ?: prefs.getString("provider","deepseek")!!
    val model get() = modelFor(provider)
    private fun modelFor(id: String): String {
        session?.takeIf { it.first == id }?.let { return it.second }
        val saved = prefs.getString("model/$id", null)
        return saved ?: boardModels.getValue(id).second
    }
    fun sessionModel(id: String, name: String) {
        session = id to name.ifBlank { boardModels.getValue(id).second }
    }
    fun key(id: String) = keys[id].orEmpty()
    fun sessionKey(id: String, value: String) { keys[id] = value }

    fun open(saved: () -> Unit) {
        val dark = host.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val theme = if (dark) android.R.style.Theme_Material_Dialog_Alert else android.R.style.Theme_Material_Light_Dialog_Alert
        val context = android.view.ContextThemeWrapper(host,theme)
        fun dp(x: Int) = (x*host.resources.displayMetrics.density+0.5f).toInt()
        val form = LinearLayout(context).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(24),dp(12),dp(24),dp(8)) }
        fun title(text: String) = form.addView(TextView(context).apply { this.text=text; textSize=14f; setPadding(0,dp(12),0,0) })
        title("模型服务")
        val group = RadioGroup(context).apply { orientation=RadioGroup.VERTICAL }
        val options = boardModels.keys.toList()
        options.forEachIndexed { i, service -> group.addView(RadioButton(context).apply {
            id=i+1; text=boardModels.getValue(service).first; minHeight=dp(48)
        }) }
        group.check(options.indexOf(provider) + 1)
        form.addView(group)
        title("模型 ID")
        val modelField = EditText(context).apply {
            setSingleLine(); setText(model); contentDescription="模型 ID"; minHeight=dp(48)
        }
        form.addView(modelField)
        title("API Key · 仅在本次启动期间使用")
        val secret = EditText(context).apply {
            setSingleLine(); inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled=false; importantForAutofill=android.view.View.IMPORTANT_FOR_AUTOFILL_NO
            minHeight=dp(48); contentDescription="API Key"
        }
        fun hint(id: String) = when {
            key(id).isNotEmpty() -> "已配置，留空保留"
            id=="ark-plan" -> "输入 Agent Plan 专属 Key"
            else -> "输入 API Key"
        }
        secret.hint=hint(provider); form.addView(secret)
        val planNote = TextView(context).apply {
            text="仅本人交互使用，电鳗兼容性待验证。请勿填普通方舟 Key。"
            visibility=if (provider=="ark-plan") android.view.View.VISIBLE else android.view.View.GONE
        }
        form.addView(planNote)
        title("立创商城 Key · 本次启动有效")
        val catalogKey = EditText(context).apply {
            setSingleLine(); inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled=false; importantForAutofill=android.view.View.IMPORTANT_FOR_AUTOFILL_NO
            minHeight=dp(48); contentDescription="立创商城 Key"
            hint=if (key("lcsc").isEmpty()) "用于元件估价" else "已配置，留空保留"
        }
        form.addView(catalogKey)
        group.setOnCheckedChangeListener { _, checked ->
            val id=options[checked-1]
            modelField.setText(modelFor(id)); secret.text.clear(); secret.hint=hint(id)
            planNote.visibility=if (id=="ark-plan") android.view.View.VISIBLE else android.view.View.GONE
        }
        val dialog=AlertDialog.Builder(context).setTitle("模型设置").setView(ScrollView(context).apply { addView(form) })
            .setPositiveButton("保存",null).setNegativeButton("取消",null).create()
        dialog.setOnShowListener {
            dialog.window?.apply {
                setGravity(Gravity.CENTER)
                setBackgroundDrawable(GradientDrawable().apply {
                    setColor(Color.parseColor(if (dark) "#1D2825" else "#FFFFFF")); cornerRadius=dp(24).toFloat()
                })
                addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val id=options[group.checkedRadioButtonId-1]
                val name=modelField.text.toString().trim()
                if(name.isBlank()) { modelField.error="请输入模型 ID"; return@setOnClickListener }
                val value=secret.text.toString().trim()
                if(value.isNotEmpty()) sessionKey(id,value)
                val catalogValue=catalogKey.text.toString().trim()
                if(catalogValue.isNotEmpty()) sessionKey("lcsc",catalogValue)
                session=null
                prefs.edit().putString("provider",id).putString("model/$id",name).apply()
                dialog.dismiss(); saved()
            }
        }
        dialog.setOnDismissListener { secret.text.clear(); catalogKey.text.clear() }
        dialog.show()
    }
}

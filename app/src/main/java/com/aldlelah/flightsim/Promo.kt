package com.aldlelah.flightsim

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * الكود الترويجي: المستخدم يُدخل رقمه فيُسجَّل طلب تفعيل في نفس قاعدة Firebase
 * (Firestore) التي تقرأ منها لوحة تحكم «خرائط الصحراء الدليلة»، فيظهر لك هناك كطلب «قيد الانتظار».
 * عند ضغط «قبول» واختيار المدة (1m/3m/1y) في اللوحة يفتح التطبيق للمستخدم تلقائياً لتلك المدة.
 * الاتصال عبر واجهة Firestore REST (لا حاجة لـ google-services.json ولا SDK).
 * الوثيقة: trials/fsim_<ANDROID_ID> وفيها الحقل app = "flightsim_android" لتمييزها عن التطبيق الآخر.
 */
object Promo {
    private const val PROJECT = "aldalilah-900eb"
    private const val API_KEY = "AIzaSyAsj7-9QMD6w0HqtYdGgqLX3yg3JIuxWgk"
    private const val BASE = "https://firestore.googleapis.com/v1/projects/$PROJECT/databases/(default)/documents/trials"
    private const val GRACE_DAYS = 7
    private val main = Handler(Looper.getMainLooper())
    @Volatile var onChange: (() -> Unit)? = null

    private fun p(c: Context) = c.getSharedPreferences("promo", Context.MODE_PRIVATE)

    @Suppress("HardwareIds")
    private fun docId(c: Context): String =
        "fsim_" + (Settings.Secure.getString(c.contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown")

    private fun iso(t: Long): String {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        return f.format(Date(t))
    }

    private fun parseIso(s: String): Long = try {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        f.parse(s.substring(0, 19))!!.time
    } catch (e: Exception) { 0L }

    /** حالة محلية: none | pending | approved | rejected | revoked */
    fun status(c: Context): String = p(c).getString("status", "none") ?: "none"

    /** هل يملك المستخدم تفعيلاً ترويجياً ساريًا؟ (يُستدعى من Billing.entitled) */
    fun active(c: Context): Boolean {
        val q = p(c)
        if (q.getString("status", "") != "approved") return false
        val now = TrustedTime.now(c)   // وقت موثوق: إرجاع تاريخ الجوال لا يطيل مدة الكود
        if (now > q.getLong("until", 0L)) return false
        val age = now - q.getLong("checked", 0L)
        return age in 0..(GRACE_DAYS * 86_400_000L)
    }

    fun untilText(c: Context): String =
        SimpleDateFormat("yyyy/MM/dd", Locale.US).format(Date(p(c).getLong("until", 0L)))

    private fun planDays(plan: String): Long {
        val s = plan.lowercase(Locale.US).trim()
        return when {
            s == "1y" || s == "12m" || s.contains("year") || s.contains("سنة") || s.contains("سنوي") -> 365L
            s == "3m" || s.contains("3") || s.contains("ثلاث") -> 90L
            else -> 30L
        }
    }

    private fun call(method: String, url: String, body: String?): Pair<Int, String> {
        val cn = URL(url).openConnection() as HttpURLConnection
        cn.connectTimeout = 15000
        cn.readTimeout = 15000
        if (method == "PATCH") {
            cn.requestMethod = "POST"
            cn.setRequestProperty("X-HTTP-Method-Override", "PATCH")
        } else cn.requestMethod = method
        if (body != null) {
            cn.doOutput = true
            cn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            cn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val code = cn.responseCode
        val st = if (code in 200..299) cn.inputStream else cn.errorStream
        val txt = st?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        cn.disconnect()
        return code to txt
    }

    private fun s(v: String) = JSONObject().put("stringValue", v)
    private fun ts(t: Long) = JSONObject().put("timestampValue", iso(t))
    private fun b(v: Boolean) = JSONObject().put("booleanValue", v)

    /**
     * آخر ظهور: يضبط last_seen بوقت الخادم في trials/fsim_<ID> **إن كانت الوثيقة موجودة فقط**
     * (لا يُنشئ وثائق: إنشاؤها يتم من «ابدأ التجربة المجانية» أو من طلب الكود الترويجي).
     * مرة كل 30 دقيقة كحدّ أقصى؛ أي فشل يُتجاهل بصمت.
     */
    fun heartbeat(c: Context) {
        val app = c.applicationContext
        val q = p(app)
        val now = System.currentTimeMillis()
        if (now - q.getLong("hb_at", 0L) < 30 * 60_000L) return
        q.edit().putLong("hb_at", now).apply()
        Thread {
            try {
                val name = "projects/$PROJECT/databases/(default)/documents/trials/${docId(app)}"
                val w = JSONObject()
                    .put("update", JSONObject().put("name", name).put("fields", JSONObject()))
                    .put("updateMask", JSONObject().put("fieldPaths", org.json.JSONArray().put("last_seen")))
                    .put("updateTransforms", org.json.JSONArray().put(
                        JSONObject().put("fieldPath", "last_seen").put("setToServerValue", "REQUEST_TIME")))
                    .put("currentDocument", JSONObject().put("exists", true))
                val body = JSONObject().put("writes", org.json.JSONArray().put(w)).toString()
                val r = call("POST", "https://firestore.googleapis.com/v1/projects/$PROJECT/databases/(default)/documents:commit?key=$API_KEY", body)
                if (r.first !in 200..299) q.edit().putLong("hb_at", 0L).apply()
            } catch (_: Exception) { q.edit().putLong("hb_at", 0L).apply() }
        }.start()
    }

    /** يرسل طلب التفعيل (يُنشئ الوثيقة إن لم تكن موجودة ثم يحدّث حقول الطلب). */
    fun request(c: Context, cc: String, phone: String, done: (Boolean, String) -> Unit) {
        val app = c.applicationContext
        Thread {
            var ok = false
            var msg = ""
            try {
                val id = docId(app)
                val model = (android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL).trim()
                val now = System.currentTimeMillis()
                val g = call("GET", "$BASE/$id?key=$API_KEY", null)
                if (g.first == 404) {
                    val f = JSONObject()
                        .put("trial_start", ts(now)).put("app_set_id", s(id)).put("device_model", s(model))
                        .put("android_id", s(id)).put("trial_used", b(false)).put("app", s("flightsim_android"))
                    val cr = call("POST", "$BASE?documentId=$id&key=$API_KEY", JSONObject().put("fields", f).toString())
                    if (cr.first !in 200..299) throw RuntimeException("create ${cr.first}")
                } else if (g.first !in 200..299) throw RuntimeException("get ${g.first}")
                val f = JSONObject()
                    .put("vip_request_phone", s(phone)).put("vip_request_country_code", s(cc))
                    .put("vip_request_status", s("pending")).put("vip_request_date", ts(now))
                    .put("vip_request_device_model", s(model)).put("vip_request_edited", b(g.first == 200))
                val mask = listOf("vip_request_phone", "vip_request_country_code", "vip_request_status",
                    "vip_request_date", "vip_request_device_model", "vip_request_edited")
                    .joinToString("&") { "updateMask.fieldPaths=$it" }
                val up = call("PATCH", "$BASE/$id?$mask&key=$API_KEY", JSONObject().put("fields", f).toString())
                if (up.first !in 200..299) throw RuntimeException("update ${up.first}")
                p(app).edit().putString("status", "pending").putString("phone", cc + phone).apply()
                ok = true
            } catch (e: Exception) {
                msg = "تعذّر الإرسال، تحقّق من الإنترنت (${e.message})"
            }
            main.post { done(ok, msg) }
        }.start()
    }

    /** يقرأ حالة الطلب من Firebase ويحدّث التفعيل المحلي. */
    fun refresh(c: Context, done: ((Boolean) -> Unit)? = null) {
        val app = c.applicationContext
        if (status(app) == "none") { done?.invoke(false); return }
        Thread {
            var changed = false
            try {
                val g = call("GET", "$BASE/${docId(app)}?key=$API_KEY", null)
                if (g.first in 200..299) {
                    val f = JSONObject(g.second).optJSONObject("fields") ?: JSONObject()
                    val vip = f.optJSONObject("vip_user")?.optBoolean("booleanValue", false) ?: false
                    val st = f.optJSONObject("vip_request_status")?.optString("stringValue", "") ?: ""
                    val plan = f.optJSONObject("plan")?.optString("stringValue", "") ?: ""
                    val at = parseIso(f.optJSONObject("vip_approved_at")?.optString("timestampValue", "") ?: "")
                    val q = p(app)
                    val old = q.getString("status", "none")
                    val now = TrustedTime.now(app)
                    val e = q.edit()
                    if (vip && st == "approved") {
                        val start = if (at > 0) at else q.getLong("first_seen", now)
                        if (!q.contains("first_seen")) e.putLong("first_seen", now)
                        e.putString("status", "approved").putString("plan", plan)
                            .putLong("until", start + planDays(plan) * 86_400_000L).putLong("checked", now)
                    } else if (st == "rejected" || st == "revoked") {
                        e.putString("status", st).putLong("until", 0L).putLong("checked", now)
                    } else {
                        e.putString("status", "pending").putLong("checked", now)
                    }
                    e.apply()
                    changed = old != q.getString("status", "none") || old == "approved"
                }
            } catch (_: Exception) { }
            main.post { done?.invoke(changed); if (changed) onChange?.invoke() }
        }.start()
    }

    /** نافذة «كود ترويجي». */
    fun dialog(act: Activity) {
        val dp = { v: Int -> (v * act.resources.displayMetrics.density).toInt() }
        val col = LinearLayout(act)
        col.orientation = LinearLayout.VERTICAL
        col.layoutDirection = View.LAYOUT_DIRECTION_RTL
        col.setPadding(dp(20), dp(12), dp(20), dp(4))
        val info = TextView(act)
        info.textSize = 15f
        info.setTextColor(Color.DKGRAY)
        col.addView(info)
        val cc = EditText(act)
        cc.hint = "المفتاح الدولي (مثال +962)"
        cc.inputType = InputType.TYPE_CLASS_PHONE
        cc.setText("+962")
        cc.gravity = Gravity.START
        col.addView(cc)
        val ph = EditText(act)
        ph.hint = "ضع رقمك"
        ph.inputType = InputType.TYPE_CLASS_PHONE
        ph.gravity = Gravity.START
        col.addView(ph)
        val st = TextView(act)
        st.textSize = 15f
        st.setPadding(0, dp(10), 0, 0)
        col.addView(st)

        fun paint() {
            when (status(act)) {
                "pending" -> { st.text = "⏳ في انتظار المطور…"; st.setTextColor(Color.parseColor("#B26A00")) }
                "approved" -> { st.text = if (active(act)) "✅ مفعّل حتى ${untilText(act)}" else "انتهت مدة التفعيل"; st.setTextColor(Color.parseColor("#1B7F3B")) }
                "rejected" -> { st.text = "❌ رُفض الطلب"; st.setTextColor(Color.RED) }
                "revoked" -> { st.text = "أُلغي التفعيل"; st.setTextColor(Color.RED) }
                else -> st.text = ""
            }
            info.text = "أدخل رقمك ثم اضغط «تفعيل» ليصل طلبك إلى المطور، وعند قبوله يُفتح التطبيق تلقائياً للمدة التي يحددها."
        }
        paint()
        val dlg = AlertDialog.Builder(act).setTitle("كود ترويجي").setView(col)
            .setPositiveButton("تفعيل", null).setNeutralButton("تحديث الحالة", null)
            .setNegativeButton("إغلاق", null).create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val c1 = cc.text.toString().trim()
                val n = ph.text.toString().trim().replace(" ", "")
                if (n.length < 6) { st.text = "اكتب رقمك كاملاً"; st.setTextColor(Color.RED); return@setOnClickListener }
                st.text = "جارٍ الإرسال…"; st.setTextColor(Color.DKGRAY)
                request(act, c1, n) { ok, m ->
                    if (ok) paint() else { st.text = m; st.setTextColor(Color.RED) }
                }
            }
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                st.text = "جارٍ التحقق…"; st.setTextColor(Color.DKGRAY)
                refresh(act) { paint() }
            }
        }
        dlg.show()
    }
}

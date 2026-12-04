package com.aldlelah.flightsim

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * ساعة موثوقة — نفس آلية «خرائط الصحراء الدليلة» (TrustedClock):
 *  • مع الإنترنت: الوقت يؤخذ من خادم Google (Firestore) وليس من ساعة الجوال.
 *  • بين المزامنات: يُكمل العدّ بعدّاد الإقلاع elapsedRealtime الذي لا يتأثر بتغيير التاريخ/الساعة/المنطقة.
 *  • بعد إعادة تشغيل الجوال دون إنترنت: ساعة الجوال، لكن لا يُسمح للوقت أن يرجع خلف آخر وقت موثوق شوهد.
 * النتيجة: إرجاع تاريخ الجوال لا يطيل التجربة ولا مدة الكود الترويجي ولا مهلة الاشتراك.
 */
object TrustedTime {
    private const val P = "ttime"
    private const val TOL = 10L * 60 * 1000          // تسامح 10 دقائق
    private const val STEP = 60L * 1000              // لا نحفظ «أعلى وقت» أكثر من مرة في الدقيقة
    @Volatile private var hwCache = -1L

    private fun p(c: Context) = c.applicationContext.getSharedPreferences(P, Context.MODE_PRIVATE)

    private fun boot(c: Context): Int = try {
        Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT, -1)
    } catch (_: Exception) { -1 }

    /** يثبّت وقتاً قادماً من الخادم ويربطه بعدّاد الإقلاع. */
    fun anchor(c: Context, serverMs: Long) {
        if (serverMs <= 0) return
        val hw = maxOf(high(c), serverMs)
        hwCache = hw
        p(c).edit()
            .putLong("srv", serverMs).putLong("el", SystemClock.elapsedRealtime())
            .putInt("boot", boot(c)).putLong("hw", hw).putBoolean("synced", true).apply()
    }

    /** يرفع الحد الأدنى للوقت (لا يُنزله أبداً). */
    fun floor(c: Context, t: Long) {
        if (t > high(c)) { hwCache = t; p(c).edit().putLong("hw", t).apply() }
    }

    private fun high(c: Context): Long {
        if (hwCache < 0) hwCache = p(c).getLong("hw", 0L)
        return hwCache
    }

    fun synced(c: Context) = p(c).getBoolean("synced", false)

    private fun anchored(c: Context): Long? {
        val q = p(c)
        val srv = q.getLong("srv", -1L)
        val el = q.getLong("el", -1L)
        if (srv <= 0 || el < 0) return null
        val now = SystemClock.elapsedRealtime()
        if (now < el) return null                         // أُعيد تشغيل الجوال
        val b0 = q.getInt("boot", -1)
        val b1 = boot(c)
        if (b0 != -1 && b1 != -1 && b0 != b1) return null
        return srv + (now - el)
    }

    /** «الآن» الموثوق بالملّي ثانية — لا يرجع إلى الخلف. */
    fun now(c: Context): Long {
        val dev = System.currentTimeMillis()
        val hw = high(c)
        val a = anchored(c)
        val r = if (a != null) maxOf(a, hw) else maxOf(dev, hw)
        if ((a ?: dev) < hw - TOL || (a != null && dev < a - TOL)) {
            p(c).edit().putInt("tamper", p(c).getInt("tamper", 0) + 1).apply()
        }
        if (r - hw >= STEP) { hwCache = r; p(c).edit().putLong("hw", r).apply() }
        return r
    }

    /** يقرأ وقت الخادم من ترويسة Date لأي ردّ HTTP من Google (دقة ثانية). */
    fun fromHeader(cn: HttpURLConnection): Long {
        val d = cn.getHeaderFieldDate("Date", 0L)
        return if (d > 1_600_000_000_000L) d else 0L
    }
}

/**
 * التجربة المجانية 3 أيام — تبدأ وتُحسب من خادم Firebase (نفس مشروع aldalilah-900eb ونفس مجموعة trials
 * التي تقرأ منها لوحة التحكم)، لا من ساعة الجوال.
 *  • الوثيقة: trials/fsim_<ANDROID_ID> مع app = "flightsim_android" (مستقلة تماماً عن وثائق «خرائط الصحراء»،
 *    فمن جرّب أحد التطبيقين لا تُحسب عليه تجربة الآخر).
 *  • trial_start يكتبه الخادم نفسه (REQUEST_TIME) — لا يمكن تزويره من الجوال.
 *  • ANDROID_ID ثابت لنفس الجهاز ونفس مفتاح التوقيع حتى بعد الحذف وإعادة التثبيت ← لا تجربة جديدة.
 *  • إذا انتهت التجربة مرة تُحفظ علامة دائمة، إلا إذا غيّر المطوّر trial_start من اللوحة إلى تاريخ أحدث.
 */
object Trial {
    private const val PROJECT = "aldalilah-900eb"
    private const val API_KEY = "AIzaSyAsj7-9QMD6w0HqtYdGgqLX3yg3JIuxWgk"
    private const val ROOT = "projects/$PROJECT/databases/(default)/documents"
    private const val API = "https://firestore.googleapis.com/v1/$ROOT"
    const val DURATION_MS = 3L * 24 * 60 * 60 * 1000   // 3 أيام

    private val main = Handler(Looper.getMainLooper())
    @Volatile var busy = false
        private set
    @Volatile var lastMsg = ""

    private fun p(c: Context) = c.applicationContext.getSharedPreferences("trial", Context.MODE_PRIVATE)

    @Suppress("HardwareIds")
    private fun docId(c: Context): String =
        "fsim_" + (Settings.Secure.getString(c.contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown")

    private fun parseIso(s: String): Long = try {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        f.parse(s.substring(0, 19))!!.time
    } catch (_: Exception) { 0L }

    /** بداية التجربة (وقت الخادم) أو -1 إن لم تبدأ. */
    fun start(c: Context): Long = p(c).getLong("start", -1L)

    /** هل استُخدمت التجربة على هذا الجهاز (فعّالة أو منتهية)؟ */
    fun used(c: Context): Boolean = start(c) > 0

    fun active(c: Context): Boolean {
        val s = start(c)
        if (s <= 0) return false
        val q = p(c)
        if (q.getBoolean("expired", false)) return false
        val ok = TrustedTime.now(c) - s < DURATION_MS
        if (!ok && TrustedTime.synced(c)) q.edit().putBoolean("expired", true).apply()
        return ok
    }

    fun remainingMs(c: Context): Long {
        if (!active(c)) return 0L
        return maxOf(0L, DURATION_MS - (TrustedTime.now(c) - start(c)))
    }

    /** «متبقٍ من التجربة: يومان و5 ساعات». */
    fun remainingText(c: Context): String {
        val ms = remainingMs(c)
        if (ms <= 0) return "انتهت التجربة المجانية"
        val min = ms / 60_000
        val d = min / 1440
        val h = (min % 1440) / 60
        val m = min % 60
        val parts = ArrayList<String>()
        if (d > 0) parts += when (d) { 1L -> "يوم"; 2L -> "يومان"; else -> "$d أيام" }
        if (h > 0) parts += when (h) { 1L -> "ساعة"; 2L -> "ساعتان"; in 3L..10L -> "$h ساعات"; else -> "$h ساعة" }
        if (d == 0L && m > 0) parts += when (m) { 1L -> "دقيقة"; 2L -> "دقيقتان"; in 3L..10L -> "$m دقائق"; else -> "$m دقيقة" }
        if (parts.isEmpty()) parts += "أقل من دقيقة"
        return "متبقٍ من التجربة: " + parts.joinToString(" و")
    }

    private fun saveStart(c: Context, t: Long) {
        if (t <= 0) return
        val q = p(c)
        val old = q.getLong("start", -1L)
        val e = q.edit().putLong("start", t)
        if (old > 0 && t > old) e.remove("expired")      // المطوّر أعاد ضبط التجربة من اللوحة
        e.apply()
        TrustedTime.floor(c, t)
    }

    private class Resp(val code: Int, val body: String, val serverMs: Long)

    private fun call(method: String, url: String, body: String?): Resp {
        val cn = URL(url).openConnection() as HttpURLConnection
        cn.connectTimeout = 12000
        cn.readTimeout = 12000
        cn.requestMethod = method
        if (body != null) {
            cn.doOutput = true
            cn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            cn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val code = cn.responseCode
        val srv = TrustedTime.fromHeader(cn)
        val st = if (code in 200..299) cn.inputStream else cn.errorStream
        val txt = st?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        cn.disconnect()
        return Resp(code, txt, srv)
    }

    /**
     * يُستدعى عند كل تشغيل/عودة للتطبيق: يجلب وقت الخادم ويقرأ حالة التجربة من Firebase.
     * لا يُنشئ تجربة جديدة (الإنشاء فقط من زر «ابدأ التجربة المجانية»).
     */
    fun sync(c: Context, done: (() -> Unit)? = null) {
        val app = c.applicationContext
        Thread {
            try {
                val r = call("GET", "$API/trials/${docId(app)}?key=$API_KEY", null)
                if (r.serverMs > 0) TrustedTime.anchor(app, r.serverMs)
                if (r.code in 200..299) {
                    val f = JSONObject(r.body).optJSONObject("fields") ?: JSONObject()
                    val usedOnServer = f.optJSONObject("trial_used")?.optBoolean("booleanValue", false) ?: false
                    val ts = parseIso(f.optJSONObject("trial_start")?.optString("timestampValue", "") ?: "")
                    if (usedOnServer && ts > 0) saveStart(app, ts)
                }
            } catch (_: Exception) { }
            main.post { done?.invoke() }
        }.start()
    }

    /**
     * يبدأ التجربة على الخادم: trial_start = وقت الخادم (REQUEST_TIME)، trial_used = true.
     * إن كانت الوثيقة موجودة ومستخدمة سابقاً يعيد نفس تاريخ البداية القديم (لا تجربة جديدة).
     */
    fun begin(c: Context, done: (Boolean, String) -> Unit) {
        val app = c.applicationContext
        if (busy) return
        busy = true
        Thread {
            var ok = false
            var msg = ""
            try {
                val id = docId(app)
                val g = call("GET", "$API/trials/$id?key=$API_KEY", null)
                if (g.serverMs > 0) TrustedTime.anchor(app, g.serverMs)
                if (g.code != 404 && g.code !in 200..299) throw RuntimeException("get ${g.code}")
                val exists = g.code in 200..299
                val fields0 = if (exists) JSONObject(g.body).optJSONObject("fields") ?: JSONObject() else JSONObject()
                val usedBefore = fields0.optJSONObject("trial_used")?.optBoolean("booleanValue", false) ?: false
                val oldTs = parseIso(fields0.optJSONObject("trial_start")?.optString("timestampValue", "") ?: "")

                if (usedBefore && oldTs > 0) {
                    saveStart(app, oldTs)
                    ok = active(app)
                    if (!ok) msg = "انتهت التجربة المجانية على هذا الجهاز سابقاً"
                } else {
                    val model = (android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL).trim()
                    val f = JSONObject()
                        .put("trial_used", JSONObject().put("booleanValue", true))
                        .put("app", JSONObject().put("stringValue", "flightsim_android"))
                    if (!exists) {
                        f.put("android_id", JSONObject().put("stringValue", id))
                            .put("app_set_id", JSONObject().put("stringValue", id))
                            .put("device_model", JSONObject().put("stringValue", model))
                    }
                    val mask = JSONArray()
                    val ks = f.keys()
                    while (ks.hasNext()) mask.put(ks.next())
                    val w = JSONObject()
                        .put("update", JSONObject().put("name", "$ROOT/trials/$id").put("fields", f))
                        .put("updateMask", JSONObject().put("fieldPaths", mask))
                        .put("updateTransforms", JSONArray().put(
                            JSONObject().put("fieldPath", "trial_start").put("setToServerValue", "REQUEST_TIME")))
                        .put("currentDocument", JSONObject().put("exists", exists))
                    val r = call("POST", "$API:commit?key=$API_KEY",
                        JSONObject().put("writes", JSONArray().put(w)).toString())
                    if (r.code !in 200..299) throw RuntimeException("commit ${r.code}")
                    val js = JSONObject(r.body)
                    var t = parseIso(js.optJSONArray("writeResults")?.optJSONObject(0)
                        ?.optJSONArray("transformResults")?.optJSONObject(0)?.optString("timestampValue", "") ?: "")
                    if (t <= 0) t = parseIso(js.optString("commitTime", ""))
                    if (t <= 0) throw RuntimeException("no server time")
                    TrustedTime.anchor(app, t)
                    saveStart(app, t)
                    ok = true
                }
            } catch (e: Exception) {
                msg = "تعذّر بدء التجربة، تحقّق من الإنترنت ثم أعد المحاولة"
            }
            busy = false
            lastMsg = msg
            main.post { done(ok, msg) }
        }.start()
    }
}

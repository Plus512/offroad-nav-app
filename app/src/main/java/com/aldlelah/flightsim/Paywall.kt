package com.aldlelah.flightsim

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.Spannable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** ألوان وخطوط شاشتي الترحيب والاشتراكات (التصميم المعتمد: ذهبي + أخضر نيون + خط الرقعة). */
object Pw {
    val BG_TOP = Color.parseColor("#2B1F0C")
    val BG_BOT = Color.parseColor("#0A0705")
    val G1 = Color.parseColor("#F6D77A")
    val G2 = Color.parseColor("#C99A32")
    val NEON = Color.parseColor("#39FF14")
    val INK = Color.parseColor("#2A1D12")
    val SUB = Color.parseColor("#B8A984")
    val CREAM = Color.parseColor("#E6D6A8")

    private var bold: Typeface? = null
    private var reg: Typeface? = null

    fun face(c: Context, b: Boolean): Typeface {
        if (bold == null) bold = load(c, "fonts/ArefRuqaa-Bold.ttf", Typeface.DEFAULT_BOLD)
        if (reg == null) reg = load(c, "fonts/ArefRuqaa-Regular.ttf", Typeface.DEFAULT)
        return if (b) bold!! else reg!!
    }

    private fun load(c: Context, path: String, def: Typeface): Typeface =
        try {
            Typeface.createFromAsset(c.assets, path)
        } catch (e: Exception) {
            def
        }
}

/** نص بخط الرقعة، وأرقامه بخط 7-segment أخضر نيون. */
class PText(c: Context, size: Float, color: Int = Color.WHITE, bold: Boolean = false) : DText(c) {
    init {
        typeface = Pw.face(c, bold)
        textSize = size
        setTextColor(color)
        includeFontPadding = false
    }

    override fun setText(text: CharSequence?, type: BufferType?) {
        val d = Fonts.digitalize(text)
        if (d == null || d.isEmpty()) {
            super.setText(d, type)
            return
        }
        val sp = SpannableString(d)
        val s = sp.toString()
        var i = 0
        while (i < s.length) {
            if (s[i] in '0'..'9') {
                var j = i + 1
                while (j < s.length && (s[j] in '0'..'9' ||
                            ((s[j] == '.' || s[j] == ':') && j + 1 < s.length && s[j + 1] in '0'..'9'))
                ) j++
                sp.setSpan(ForegroundColorSpan(Pw.NEON), i, j, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                i = j
            } else i++
        }
        super.setText(sp, type)
    }
}

/**
 * البوابة: شاشة الترحيب ← شاشة الاشتراكات (أو شاشة «غير مرخّص»).
 * تُعرض فوق التطبيق كاملًا، وتُزال عند استحقاق المستخدم (Billing.gate == OPEN).
 */
class PaywallView(private val act: Activity, private val licensed: Boolean, private val onOpen: () -> Unit) :
    FrameLayout(act) {

    private enum class Page { WELCOME, PLANS }

    private var page = Page.WELCOME
    private var selected = BillingCfg.PLAN_YEARLY

    init {
        layoutDirection = LAYOUT_DIRECTION_RTL
        isClickable = true   // يمنع وصول اللمس إلى الخريطة تحتها
        background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Pw.BG_TOP, Pw.BG_BOT, Pw.BG_BOT)
        )
        Billing.onChange = { refresh() }
        refresh()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        if (Billing.onChange != null) Billing.onChange = null
    }

    /** يُستدعى من الزر «رجوع». يعيد true إن استهلكه. */
    fun back(): Boolean {
        if (page == Page.PLANS && licensed) {
            page = Page.WELCOME
            refresh()
            return true
        }
        return false
    }

    fun refresh() {
        if (Billing.gate(act) == Billing.Gate.OPEN) {
            onOpen()
            return
        }
        removeAllViews()
        addView(
            when {
                !licensed -> blocked()
                page == Page.WELCOME -> welcome()
                else -> plans()
            }, LayoutParams(MATCH, MATCH)
        )
    }

    // ---------------- أدوات ----------------

    private fun dp(v: Int) = act.dp(v)

    private fun gold(): GradientDrawable {
        val g = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.parseColor("#FFE08A"), Color.parseColor("#E0A21E"), Pw.G2))
        g.cornerRadius = dp(18).toFloat()
        return g
    }

    private fun goldBtn(text: String, onClick: () -> Unit): TextView {
        val t = PText(act, 21f, Pw.INK, true)
        t.text = text
        t.gravity = Gravity.CENTER
        t.background = gold()
        t.setOnClickListener { onClick() }
        return t
    }

    private fun outlineBtn(text: String, onClick: () -> Unit): TextView {
        val t = PText(act, 16f, Pw.G1, true)
        t.text = text
        t.gravity = Gravity.CENTER
        val g = GradientDrawable()
        g.setColor(Color.parseColor("#12F6D77A"))
        g.cornerRadius = dp(15).toFloat()
        g.setStroke(dp(2), Color.parseColor("#99F6D77A"))
        t.background = g
        t.setOnClickListener { onClick() }
        return t
    }

    private fun card(selected: Boolean): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(if (selected) Color.parseColor("#26F6D77A") else Color.parseColor("#0DFFFFFF"))
        g.cornerRadius = dp(20).toFloat()
        g.setStroke(dp(if (selected) 2 else 1), if (selected) Pw.G1 else Color.parseColor("#1FFFFFFF"))
        return g
    }

    private fun lp(w: Int, h: Int, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0): LinearLayout.LayoutParams {
        val p = LinearLayout.LayoutParams(w, h)
        p.setMargins(dp(l), dp(t), dp(r), dp(b))
        return p
    }

    private fun frame(top: View, bottom: View?): View {
        val root = LinearLayout(act)
        root.orientation = LinearLayout.VERTICAL
        val sv = ScrollView(act)
        sv.isFillViewport = true
        sv.addView(top)
        root.addView(sv, LinearLayout.LayoutParams(MATCH, 0, 1f))
        if (bottom != null) root.addView(bottom, LinearLayout.LayoutParams(MATCH, WRAP))
        return root
    }

    // ---------------- الشاشة 1: الترحيب ----------------

    private fun welcome(): View {
        val col = LinearLayout(act)
        col.orientation = LinearLayout.VERTICAL
        col.gravity = Gravity.CENTER_HORIZONTAL
        col.setPadding(dp(22), dp(18), dp(22), dp(8))

        val icon = ImageView(act)
        icon.setImageResource(R.mipmap.ic_launcher)
        col.addView(icon, lp(dp(84), dp(84)))

        val name = PText(act, 40f, Pw.G1, true)
        name.text = "محاكي الطيران"
        name.gravity = Gravity.CENTER
        col.addView(name, lp(MATCH, WRAP, t = 8))
        val en = PText(act, 12f, Pw.SUB)
        en.text = "A L D A L I L A H   F L I G H T"
        en.gravity = Gravity.CENTER
        col.addView(en, lp(MATCH, WRAP, t = 2))

        // بطاقة العرض
        val tr = LinearLayout(act)
        tr.orientation = LinearLayout.VERTICAL
        tr.gravity = Gravity.CENTER_HORIZONTAL
        tr.setPadding(dp(14), dp(14), dp(14), dp(14))
        val tg = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Color.parseColor("#33F6D77A"), Color.parseColor("#0FC99A32")))
        tg.cornerRadius = dp(22).toFloat()
        tg.setStroke(dp(2), Color.parseColor("#8CF6D77A"))
        tr.background = tg
        val k = PText(act, 14f, Pw.G1)
        k.text = "عرض الترحيب"
        tr.addView(k)
        val used = Trial.used(act)
        if (used) k.text = "التجربة المجانية"
        val big = PText(act, if (used) 30f else 44f, Color.WHITE, true)
        big.text = if (used) "انتهت تجربتك المجانية" else "3 أيام مجانًا"
        tr.addView(big, lp(WRAP, WRAP, t = 4))
        val s = PText(act, 15f, Pw.CREAM)
        s.text = if (used) "اشترك للاستمرار في استخدام كل المزايا" else "جرّب كل المزايا دون أي رسوم أو بطاقة دفع"
        tr.addView(s, lp(WRAP, WRAP, t = 2))

        // مخطط التجربة
        val tl = FrameLayout(act)
        val line = View(act)
        line.background = GradientDrawable(GradientDrawable.Orientation.RIGHT_LEFT, intArrayOf(Pw.NEON, Pw.G2, Color.parseColor("#4A3B22")))
        tl.addView(line, LayoutParams(MATCH, dp(2), Gravity.TOP).also { it.setMargins(dp(46), dp(9), dp(46), 0) })
        val row = LinearLayout(act)
        row.orientation = LinearLayout.HORIZONTAL
        val steps = listOf(
            Triple("اليوم", "ابدأ مجانًا", true),
            Triple("اليوم 2", "تذكير قبل الانتهاء", false),
            Triple("اليوم 3", "تنتهي التجربة", false)
        )
        for ((a, b, on) in steps) {
            val c = LinearLayout(act)
            c.orientation = LinearLayout.VERTICAL
            c.gravity = Gravity.CENTER_HORIZONTAL
            val dot = TextView(act)
            val dg = GradientDrawable()
            dg.shape = GradientDrawable.OVAL
            dg.setColor(if (on) Pw.NEON else Color.parseColor("#0A0705"))
            dg.setStroke(dp(2), if (on) Pw.NEON else Pw.G2)
            dot.background = dg
            dot.text = if (on) "✓" else ""
            dot.textSize = 11f
            dot.gravity = Gravity.CENTER
            dot.setTextColor(Pw.INK)
            c.addView(dot, LinearLayout.LayoutParams(dp(20), dp(20)))
            val t1 = PText(act, 13f, Color.WHITE, true)
            t1.text = a
            c.addView(t1, lp(WRAP, WRAP, t = 4))
            val t2 = PText(act, 12f, Pw.SUB)
            t2.text = b
            t2.gravity = Gravity.CENTER
            c.addView(t2)
            row.addView(c, LinearLayout.LayoutParams(0, WRAP, 1f))
        }
        tl.addView(row, LayoutParams(MATCH, WRAP))
        tr.addView(tl, lp(MATCH, WRAP, t = 14))
        col.addView(tr, lp(MATCH, WRAP, t = 14))

        // المزايا 2×2
        val feats = listOf(
            "🌍" to "جولة حول العالم", "✈" to "طيار آلي كامل",
            "🏆" to "إنجازات وتحديات", "🌦" to "أجواء وطقس حي"
        )
        for (r in 0 until 2) {
            val h = LinearLayout(act)
            for (cI in 0 until 2) {
                val (ic, tx) = feats[r * 2 + cI]
                val f = LinearLayout(act)
                f.gravity = Gravity.CENTER_VERTICAL
                f.setPadding(dp(12), dp(9), dp(12), dp(9))
                val fg = GradientDrawable()
                fg.setColor(Color.parseColor("#0DFFFFFF"))
                fg.cornerRadius = dp(14).toFloat()
                fg.setStroke(dp(1), Color.parseColor("#17FFFFFF"))
                f.background = fg
                val i1 = TextView(act)
                i1.text = ic
                i1.textSize = 18f
                f.addView(i1)
                val t = PText(act, 14f, Color.WHITE, true)
                t.text = tx
                f.addView(t, lp(WRAP, WRAP, r = 8))
                h.addView(f, lp(0, WRAP, l = if (cI == 0) 5 else 0, r = if (cI == 1) 5 else 0).also { it.weight = 1f })
            }
            col.addView(h, lp(MATCH, WRAP, t = 10))
        }

        // أسفل ثابت
        val bot = LinearLayout(act)
        bot.orientation = LinearLayout.VERTICAL
        bot.setPadding(dp(22), dp(8), dp(22), dp(14))
        bot.addView(goldBtn("اشترك الآن") {
            page = Page.PLANS
            refresh()
        }, lp(MATCH, dp(54)))
        if (!used) {
            bot.addView(outlineBtn(if (Trial.busy) "جارٍ تفعيل التجربة…" else "ابدأ التجربة المجانية • 3 أيام") { beginFreeTrial() },
                lp(MATCH, dp(42), t = 8))
        }
        if (Trial.lastMsg.isNotEmpty()) {
            val e = PText(act, 14f, Color.parseColor("#FF8A8A"))
            e.text = Trial.lastMsg
            e.gravity = Gravity.CENTER
            bot.addView(e, lp(MATCH, WRAP, t = 6))
        }
        val fine = PText(act, 12f, Pw.SUB)
        fine.text = "إلغاء في أي وقت • الدفع الآمن عبر Google Play"
        fine.gravity = Gravity.CENTER
        bot.addView(fine, lp(MATCH, WRAP, t = 8))
        addTestLink(bot)
        return frame(col, bot)
    }

    // ---------------- الشاشة 2: الاشتراكات ----------------

    private fun plans(): View {
        val col = LinearLayout(act)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(22), dp(20), dp(22), dp(8))

        val h = PText(act, 32f, Pw.G1, true)
        h.text = "اختر خطتك"
        h.gravity = Gravity.CENTER
        col.addView(h, lp(MATCH, WRAP))
        val sub = PText(act, 15f, Pw.CREAM)
        sub.text = "يتجدد الاشتراك تلقائيًا، ويمكنك الإلغاء في أي وقت"
        sub.gravity = Gravity.CENTER
        col.addView(sub, lp(MATCH, WRAP, t = 6, b = 6))

        data class Row(val id: String, val title: String, val sub: String, val price: String, val per: String, val save: Int)

        val real = Billing.plans
        val rows: List<Row> = if (real.isNotEmpty()) {
            real.map {
                val per = when (it.months) { 1 -> "/ شهر"; 3 -> "/ 3 أشهر"; 12 -> "/ سنة"; else -> "/ ${it.months} أشهر" }
                val ttl = when (it.months) { 1 -> "شهر"; 3 -> "3 أشهر"; 12 -> "سنة"; else -> "${it.months} أشهر" }
                val s = Billing.savingPercent(it)
                val sb = if (it.months == 1) "مرونة كاملة، يتجدد كل شهر" else "${it.monthlyText} / شهر"
                Row(it.id, ttl, sb, it.price, per, s)
            }
        } else {
            // معاينة قبل ربط Play Console — نفس الأسعار المعتمدة (ضعها بالضبط في Play Console)
            listOf(
                Row(BillingCfg.PLAN_MONTHLY, "شهر", "مرونة كاملة، يتجدد كل شهر", "$6.99", "/ شهر", 0),
                Row(BillingCfg.PLAN_QUARTERLY, "3 أشهر", "$5.00 / شهر", "$14.99", "/ 3 أشهر", 29),
                Row(BillingCfg.PLAN_YEARLY, "سنة", "$1.67 / شهر", "$19.99", "/ سنة", 76)
            )
        }
        if (rows.none { it.id == selected }) selected = rows.first().id

        for (r in rows) {
            val on = r.id == selected
            val c = LinearLayout(act)
            c.gravity = Gravity.CENTER_VERTICAL
            c.setPadding(dp(16), dp(12), dp(16), dp(12))
            c.background = card(on)
            val rd = View(act)
            val rg = GradientDrawable()
            rg.shape = GradientDrawable.OVAL
            rg.setColor(if (on) Pw.G1 else Color.TRANSPARENT)
            rg.setStroke(dp(2), if (on) Pw.G1 else Color.parseColor("#7A6A45"))
            rd.background = rg
            c.addView(rd, lp(dp(22), dp(22), l = 12))
            val mid = LinearLayout(act)
            mid.orientation = LinearLayout.VERTICAL
            val nm = LinearLayout(act)
            nm.gravity = Gravity.CENTER_VERTICAL
            val n1 = PText(act, 21f, Color.WHITE, true)
            n1.text = r.title
            nm.addView(n1)
            if (r.id == BillingCfg.PLAN_YEARLY) {
                val bd = PText(act, 12f, Color.parseColor("#0F2A08"), true)
                bd.text = "أفضل قيمة"
                bd.setPadding(dp(9), dp(2), dp(9), dp(3))
                val bg = GradientDrawable()
                bg.setColor(Pw.NEON)
                bg.cornerRadius = dp(10).toFloat()
                bd.background = bg
                nm.addView(bd, lp(WRAP, WRAP, r = 0, l = 0).also { it.marginStart = dp(8) })
            }
            mid.addView(nm)
            val sl = LinearLayout(act)
            sl.gravity = Gravity.CENTER_VERTICAL
            val s1 = PText(act, 13.5f, Pw.SUB)
            s1.text = r.sub
            sl.addView(s1)
            if (r.save > 0) {
                val sv = PText(act, 12.5f, Color.parseColor("#7DFF5F"))
                sv.text = "وفّر ${r.save}%"
                sv.setPadding(dp(8), dp(1), dp(8), dp(2))
                val vg = GradientDrawable()
                vg.setColor(Color.parseColor("#2639FF14"))
                vg.cornerRadius = dp(8).toFloat()
                sv.background = vg
                sl.addView(sv, lp(WRAP, WRAP).also { it.marginStart = dp(8) })
            }
            mid.addView(sl, lp(WRAP, WRAP, t = 3))
            c.addView(mid, LinearLayout.LayoutParams(0, WRAP, 1f))
            val pr = LinearLayout(act)
            pr.orientation = LinearLayout.VERTICAL
            pr.gravity = Gravity.START
            pr.layoutDirection = LAYOUT_DIRECTION_LTR
            val p1 = PText(act, 24f, Color.WHITE, true)
            p1.text = r.price
            pr.addView(p1)
            val p2 = PText(act, 13f, Pw.SUB)
            p2.text = r.per
            pr.addView(p2)
            c.addView(pr)
            c.setOnClickListener {
                selected = r.id
                refresh()
            }
            col.addView(c, lp(MATCH, WRAP, t = 12))
        }

        for (t in listOf("كل مزايا محاكي الطيران بلا حدود", "جولات حول العالم بلا حدود", "إلغاء في أي وقت من Google Play")) {
            val tv = PText(act, 15f, Pw.CREAM)
            tv.text = "✓  $t"
            col.addView(tv, lp(MATCH, WRAP, t = 8, r = 6))
        }
        val err = Billing.lastError
        if (err.isNotEmpty()) {
            val e = PText(act, 14f, Color.parseColor("#FF8A8A"))
            e.text = err
            col.addView(e, lp(MATCH, WRAP, t = 10))
        }
        if (Billing.pending) {
            val e = PText(act, 14f, Pw.G1)
            e.text = "عمليتك قيد المعالجة لدى Google، سيُفتح التطبيق فور اكتمالها"
            col.addView(e, lp(MATCH, WRAP, t = 10))
        }

        val bot = LinearLayout(act)
        bot.orientation = LinearLayout.VERTICAL
        bot.setPadding(dp(22), dp(8), dp(22), dp(14))
        bot.addView(goldBtn("اشترك الآن") { startTrial() }, lp(MATCH, dp(54)))
        val rs = PText(act, 15f, Pw.CREAM, true)
        rs.text = "استعادة الاشتراك"
        rs.gravity = Gravity.CENTER
        rs.setPadding(0, dp(10), 0, dp(4))
        rs.setOnClickListener {
            Billing.lastError = ""
            Billing.restore(false)
        }
        bot.addView(rs, lp(MATCH, WRAP, t = 4))
        val pc = PText(act, 15f, Pw.G1, true)
        pc.text = "كود ترويجي"
        pc.gravity = Gravity.CENTER
        pc.setPadding(0, dp(6), 0, dp(6))
        pc.setOnClickListener { Promo.dialog(act) }
        bot.addView(pc, lp(MATCH, WRAP, t = 2))
        val fine = PText(act, 12f, Pw.SUB)
        fine.text = "الدفع الآمن عبر Google Play"
        fine.gravity = Gravity.CENTER
        bot.addView(fine, lp(MATCH, WRAP))
        addTestLink(bot)
        return frame(col, bot)
    }

    /** التجربة المجانية 3 أيام: تُنشأ على خادم Firebase بوقته هو (لا دفع ولا ساعة الجوال). */
    private fun beginFreeTrial() {
        Trial.lastMsg = ""
        if (!Billing.installedFromPlay(act)) {
            Trial.lastMsg = "التجربة المجانية متاحة لنسخة Google Play فقط. إن كان لديك كود ترويجي فاضغط «كود ترويجي»."
            refresh()
            return
        }
        Trial.begin(act) { _, _ -> refresh(); onOpen() }
        refresh()
    }

    private fun startTrial() {
        Billing.lastError = ""
        Billing.buy(act, Billing.plans.firstOrNull { it.id == selected })
    }

    /** رابط «متابعة (وضع تجريبي)» — يظهر فقط حين BillingCfg.TEST_MODE = true. */
    private fun addTestLink(bot: LinearLayout) {
        if (!BillingCfg.TEST_MODE || !Billing.installedFromPlay(act)) return
        val t = PText(act, 14f, Color.parseColor("#7DFF5F"), true)
        t.text = "متابعة إلى التطبيق (وضع تجريبي)"
        t.gravity = Gravity.CENTER
        t.setPadding(0, dp(10), 0, dp(2))
        t.setOnClickListener { Billing.skipTest(act) }
        bot.addView(t, lp(MATCH, WRAP, t = 2))
    }

    // ---------------- غير مرخّص (APK منقول) ----------------

    private fun blocked(): View {
        val col = LinearLayout(act)
        col.orientation = LinearLayout.VERTICAL
        col.gravity = Gravity.CENTER
        col.setPadding(dp(28), dp(28), dp(28), dp(28))
        val icon = ImageView(act)
        icon.setImageResource(R.mipmap.ic_launcher)
        col.addView(icon, lp(dp(84), dp(84)))
        val h = PText(act, 30f, Pw.G1, true)
        h.text = "هذه النسخة غير مرخّصة"
        h.gravity = Gravity.CENTER
        col.addView(h, lp(MATCH, WRAP, t = 16))
        val m = PText(act, 17f, Pw.CREAM)
        m.text = "لم يتم تثبيت التطبيق من متجر Google Play.\nثبّت النسخة الرسمية من المتجر للمتابعة."
        m.gravity = Gravity.CENTER
        col.addView(m, lp(MATCH, WRAP, t = 10, b = 20))
        col.addView(goldBtn("فتح صفحة التطبيق في Google Play") {
            try {
                act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${act.packageName}")))
            } catch (e: Exception) {
                act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=${act.packageName}")))
            }
        }, lp(MATCH, dp(54)))
        return col
    }
}

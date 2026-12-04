package com.aldlelah.flightsim

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import android.widget.Button
import android.widget.TextView

/**
 * الخط الرقمي (7-segment) — خط DSEG7 Classic المرخّص SIL OFL 1.1 (انظر assets/fonts/DSEG-LICENSE.txt).
 * يُطبَّق تلقائياً على كل مقاطع الأرقام داخل أي نص يمرّ عبر DText / DButton،
 * وتُحوَّل الأرقام العربية-الهندية إلى لاتينية لتُرسم بالخط الرقمي.
 */
object Fonts {
    var digital: Typeface? = null
        private set

    /** الخط العربي العريض: Cairo Bold ثم Noto Naskh Arabic Bold (من assets أو من النظام) ثم الافتراضي. */
    @Volatile var arabicBold: Typeface = Typeface.DEFAULT_BOLD
        private set

    private fun loadArabic(c: Context) {
        val am = c.applicationContext.assets
        for (n in listOf("fonts/Cairo-Bold.ttf", "fonts/NotoNaskhArabic-Bold.ttf")) {
            try {
                arabicBold = Typeface.createFromAsset(am, n)
                return
            } catch (e: Exception) {
            }
        }
        for (path in listOf("/system/fonts/NotoNaskhArabic-Bold.ttf", "/system/fonts/NotoNaskhArabic-Regular.ttf")) {
            try {
                if (java.io.File(path).exists()) {
                    arabicBold = Typeface.create(Typeface.createFromFile(path), Typeface.BOLD)
                    return
                }
            } catch (e: Exception) {
            }
        }
        arabicBold = Typeface.DEFAULT_BOLD
    }

    fun init(c: Context) {
        loadArabic(c)
        if (digital != null) return
        digital = try {
            Typeface.createFromAsset(c.applicationContext.assets, "fonts/DSEG7Classic-Bold.ttf")
        } catch (e: Exception) {
            null
        }
    }

    private class DigitalSpan(private val tf: Typeface) : MetricAffectingSpan() {
        override fun updateDrawState(p: TextPaint) {
            p.typeface = tf
        }

        override fun updateMeasureState(p: TextPaint) {
            p.typeface = tf
        }
    }

    private fun isDigit(c: Char) = c in '0'..'9' || c in '٠'..'٩' || c in '۰'..'۹'

    private fun latin(c: Char): Char = when (c) {
        in '٠'..'٩' -> '0' + (c - '٠')
        in '۰'..'۹' -> '0' + (c - '۰')
        else -> c
    }

    /** يعيد النص مع تطبيق الخط الرقمي على مقاطع الأرقام (مثل 12.50 أو 14:30). */
    fun digitalize(text: CharSequence?): CharSequence? {
        val tf = digital ?: return text
        if (text == null || text.isEmpty()) return text
        var any = false
        for (ch in text) if (isDigit(ch)) {
            any = true
            break
        }
        if (!any) return text

        val sb = StringBuilder(text.length)
        for (ch in text) sb.append(latin(ch))
        val out = SpannableString(sb.toString())
        if (text is Spanned) {
            // ننقل الأنماط الأصلية (ألوان…) إن وُجدت
            android.text.TextUtils.copySpansFrom(text, 0, text.length, Any::class.java, out, 0)
        }
        val s = out.toString()
        var i = 0
        while (i < s.length) {
            if (s[i] in '0'..'9') {
                // الفاصلة العشرية تُرسم بالخط العادي خارج الخط الرقمي: نقطته في DSEG تكاد لا تظهر
                // فيُقرأ 9.22 كم على أنه 922 كم (خطأ خطير)
                var j = i + 1
                var st = i
                while (j < s.length) {
                    val c = s[j]
                    if (c in '0'..'9') j++
                    else if (c == '.' && j + 1 < s.length && s[j + 1] in '0'..'9') {
                        out.setSpan(DigitalSpan(tf), st, j, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        j++
                        st = j
                    }
                    else if ((c == ':' || c == '-') && j + 1 < s.length && s[j + 1] in '0'..'9') j++
                    else break
                }
                out.setSpan(DigitalSpan(tf), st, j, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                i = j
            } else {
                i++
            }
        }
        return out
    }
}

/** TextView يطبّق الخط الرقمي على الأرقام تلقائياً. */
open class DText(c: Context) : TextView(c) {
    override fun setText(text: CharSequence?, type: BufferType?) {
        super.setText(Fonts.digitalize(text), type ?: BufferType.NORMAL)
    }
}

/** زر بخط رقمي للأرقام. */
open class DButton(c: Context) : Button(c) {
    override fun setText(text: CharSequence?, type: BufferType?) {
        super.setText(Fonts.digitalize(text), type ?: BufferType.NORMAL)
    }
}

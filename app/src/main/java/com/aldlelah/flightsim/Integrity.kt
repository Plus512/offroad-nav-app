package com.aldlelah.flightsim

import android.app.Activity
import android.content.Context
import android.util.Base64
import com.google.android.play.core.integrity.IntegrityManagerFactory
import com.google.android.play.core.integrity.IntegrityTokenRequest
import org.json.JSONObject
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * ============================================================
 *  حماية Google Play Integrity — تمنع عمل APK المنقول لصديق
 * ============================================================
 *  تُملأ هذه القيم من Play Console (التفاصيل في SETUP-PLAY.md):
 *   - CLOUD_PROJECT_NUMBER : رقم مشروع Google Cloud المربوط بالتطبيق.
 *   - DECRYPTION_KEY_B64 / VERIFICATION_KEY_B64 : مفتاحا فكّ التشفير والتحقق
 *     (App integrity ▸ Response encryption ▸ «Manage and download my response encryption keys»).
 *  إن تُركت فارغة فالتطبيق يعتمد فقط على فحص مصدر التثبيت + اشتراك Google Play.
 */
object IntegrityCfg {
    const val CLOUD_PROJECT_NUMBER = 0L
    const val DECRYPTION_KEY_B64 = ""
    const val VERIFICATION_KEY_B64 = ""

    val configured: Boolean
        get() = CLOUD_PROJECT_NUMBER != 0L && DECRYPTION_KEY_B64.isNotEmpty() && VERIFICATION_KEY_B64.isNotEmpty()
}

object Integrity {
    private const val RECHECK_MS = 12 * 3_600_000L

    private fun p(c: Context) = c.getSharedPreferences("integrity", Context.MODE_PRIVATE)

    /** هل أبلغت Google أن هذه النسخة/الحساب غير مرخّص؟ (حكم حديث). */
    fun flaggedBad(c: Context): Boolean {
        if (!IntegrityCfg.configured) return false
        val s = p(c)
        return s.getBoolean("bad", false) && System.currentTimeMillis() - s.getLong("t", 0) < 7 * 86_400_000L
    }

    private fun due(c: Context): Boolean = System.currentTimeMillis() - p(c).getLong("t", 0) > RECHECK_MS

    /** يفحص مع Google (على الأكثر كل 12 ساعة). إن كانت النتيجة «غير مرخّص» يعرض حوار Google ويُحجب التطبيق. */
    fun check(act: Activity, onDone: () -> Unit) {
        if (!IntegrityCfg.configured || BillingCfg.TEST_MODE || !due(act)) return
        try {
            val nonceBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val nonce = Base64.encodeToString(nonceBytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            val mgr = IntegrityManagerFactory.create(act.applicationContext)
            mgr.requestIntegrityToken(
                IntegrityTokenRequest.builder().setNonce(nonce).setCloudProjectNumber(IntegrityCfg.CLOUD_PROJECT_NUMBER).build()
            ).addOnSuccessListener { resp ->
                val verdict = try {
                    verdictOf(resp.token(), nonce, act.packageName)
                } catch (e: Exception) {
                    null   // خطأ تقني (لا إنترنت/مفتاح) ≠ نسخة مقرصنة: لا نحجب
                }
                if (verdict != null) {
                    p(act).edit().putBoolean("bad", verdict != Verdict.OK).putLong("t", System.currentTimeMillis()).apply()
                    if (verdict == Verdict.UNLICENSED || verdict == Verdict.TAMPERED) {
                        // حوار Google الرسمي «احصل على هذا التطبيق من Google Play» (GET_LICENSED = 1)
                        try {
                            resp.showDialog(act, 1)
                        } catch (e: Exception) {
                        }
                    }
                    onDone()
                }
            }
        } catch (e: Exception) {
        }
    }

    enum class Verdict { OK, UNLICENSED, TAMPERED }

    /** يفكّ تشفير الرمز ويتحقق من توقيعه محليًا ثم يقرأ الأحكام. */
    private fun verdictOf(token: String, nonce: String, pkg: String): Verdict {
        val jws = decryptJwe(token)
        val parts = jws.split(".")
        require(parts.size == 3)
        val pub = KeyFactory.getInstance("EC")
            .generatePublic(X509EncodedKeySpec(Base64.decode(IntegrityCfg.VERIFICATION_KEY_B64, Base64.DEFAULT)))
        val sig = Signature.getInstance("SHA256withECDSA")
        sig.initVerify(pub)
        sig.update((parts[0] + "." + parts[1]).toByteArray(Charsets.US_ASCII))
        require(sig.verify(rawToDer(b64u(parts[2])))) { "bad signature" }

        val j = JSONObject(String(b64u(parts[1]), Charsets.UTF_8))
        val rd = j.getJSONObject("requestDetails")
        require(rd.getString("nonce") == nonce) { "nonce" }
        require(System.currentTimeMillis() - rd.getString("timestampMillis").toLong() < 10 * 60_000L) { "stale" }
        if (rd.getString("requestPackageName") != pkg) return Verdict.TAMPERED

        val app = j.getJSONObject("appIntegrity")
        if (app.optString("appRecognitionVerdict") != "PLAY_RECOGNIZED") return Verdict.TAMPERED
        val lic = j.optJSONObject("accountDetails")?.optString("appLicensingVerdict") ?: ""
        if (lic != "LICENSED") return Verdict.UNLICENSED
        return Verdict.OK
    }

    private fun b64u(s: String): ByteArray = Base64.decode(s, Base64.URL_SAFE or Base64.NO_WRAP)

    /** JWE مضغوط: A256KW + A256GCM. */
    private fun decryptJwe(jwe: String): String {
        val a = jwe.split(".")
        require(a.size == 5)
        val kek = SecretKeySpec(Base64.decode(IntegrityCfg.DECRYPTION_KEY_B64, Base64.DEFAULT), "AES")
        val w = Cipher.getInstance("AESWrap")
        w.init(Cipher.UNWRAP_MODE, kek)
        val cek = w.unwrap(b64u(a[1]), "AES", Cipher.SECRET_KEY)
        val g = Cipher.getInstance("AES/GCM/NoPadding")
        g.init(Cipher.DECRYPT_MODE, cek, GCMParameterSpec(128, b64u(a[2])))
        g.updateAAD(a[0].toByteArray(Charsets.US_ASCII))
        return String(g.doFinal(b64u(a[3]) + b64u(a[4])), Charsets.UTF_8)
    }

    /** توقيع JWS (R||S) ← DER الذي تتوقعه Java. */
    private fun rawToDer(raw: ByteArray): ByteArray {
        fun enc(x: ByteArray): ByteArray {
            var i = 0
            while (i < x.size - 1 && x[i].toInt() == 0) i++
            var v = x.copyOfRange(i, x.size)
            if (v[0] < 0) v = byteArrayOf(0) + v
            return byteArrayOf(0x02, v.size.toByte()) + v
        }
        val h = raw.size / 2
        val body = enc(raw.copyOfRange(0, h)) + enc(raw.copyOfRange(h, raw.size))
        return byteArrayOf(0x30, body.size.toByte()) + body
    }
}

package com.aldlelah.flightsim

import android.app.Activity
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.Looper
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale

/**
 * ============================================================
 *  إعدادات الاشتراك — الشيء الوحيد الذي يلزمك مطابقته مع Play Console
 * ============================================================
 *  Play Console > Monetize with Play > Products > Subscriptions
 *  أنشئ اشتراكًا واحدًا رقمه PRODUCT_ID وفيه ثلاث «خطط أساسية» (Base plans):
 *     monthly   (تجديد تلقائي كل شهر)
 *     quarterly (تجديد تلقائي كل 3 أشهر)
 *     yearly    (تجديد تلقائي كل سنة)
 *  لا تُضِف «عرض فترة مجانية» في Play Console: التجربة المجانية 3 أيام صارت داخل التطبيق
 *  (Trial.kt — تبدأ وتُحسب بوقت خادم Firebase)، وإضافة عرض مجاني هناك يعطي المستخدم 3 أيام إضافية.
 *  الأسعار تضعها هناك فقط — التطبيق يقرؤها من Google ويعرضها تلقائيًا.
 *  (الأسماء قابلة للتغيير هنا إن اخترت أسماء أخرى في Play Console.)
 */
object BillingCfg {
    const val PRODUCT_ID = "flightsim"
    const val PLAN_MONTHLY = "monthly"
    const val PLAN_QUARTERLY = "quarterly"
    const val PLAN_YEARLY = "yearly"
    val PLANS = listOf(PLAN_MONTHLY, PLAN_QUARTERLY, PLAN_YEARLY)

    /** أيام السماح دون إنترنت بعد آخر تحقق ناجح من Google Play. */
    const val OFFLINE_GRACE_DAYS = 7

    /** المتجر الوحيد المسموح بالتثبيت منه. */
    const val PLAY_STORE = "com.android.vending"

    /**
     * الوضع التجريبي: true = التطبيق يعمل في أي APK (بدون حساب Play Console)؛
     * تظهر شاشتا الترحيب والاشتراكات مرة واحدة مع زر «متابعة (تجريبي)»، وأزرار الاشتراك تحاكي النجاح
     * إن لم يكن المتجر متصلًا. قبل النشر على Google Play غيّرها إلى false فقط.
     */
    const val TEST_MODE = false
}

/** خطة جاهزة للعرض (تُبنى من ProductDetails). */
class Plan(
    val id: String,
    val details: ProductDetails,
    val offerToken: String,
    val hasTrial: Boolean,
    val price: String,          // السعر المتكرر كما تنسّقه Google
    val monthlyText: String,    // مكافئ شهري
    val months: Int,
    val micros: Long,
    val currency: String
)

object Billing : PurchasesUpdatedListener {
    private val main = Handler(Looper.getMainLooper())
    private var client: BillingClient? = null
    private lateinit var app: Context
    private var connecting = false

    /** الخطط المحمّلة (فارغة حتى يتصل بالمتجر). */
    @Volatile var plans: List<Plan> = emptyList()
        private set

    /** تُستدعى على الخيط الرئيسي كلما تغيّرت الحالة (خطط/اشتراك/رسالة). */
    var onChange: (() -> Unit)? = null

    @Volatile var lastError: String = ""
    @Volatile var pending = false

    // ---------------- الاستحقاق (هل يحق للمستخدم الدخول؟) ----------------

    private fun prefs() = app.getSharedPreferences("billing", Context.MODE_PRIVATE)

    /** نسخة تجريبية للمطوّر (APK من GitHub Actions) — لا تُفحَص فيها الاشتراكات. */
    fun isDebugBuild(c: Context): Boolean =
        (c.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    /** هل ثُبّت التطبيق من Google Play؟ (يمنع APK المنقول بين الأصدقاء). */
    fun installedFromPlay(c: Context): Boolean {
        return try {
            val pm = c.packageManager
            val inst = if (android.os.Build.VERSION.SDK_INT >= 30)
                pm.getInstallSourceInfo(c.packageName).installingPackageName
            else {
                @Suppress("DEPRECATION")
                pm.getInstallerPackageName(c.packageName)
            }
            inst == BillingCfg.PLAY_STORE
        } catch (e: Exception) {
            false
        }
    }

    enum class Gate { OPEN, NEED_SUB, NOT_LICENSED }

    fun gate(c: Context): Gate {
        // تفعيل المطوّر عبر «كود ترويجي» يفتح التطبيق في أي حال (حتى لو كان APK منقولاً)
        if (Promo.active(c)) return Gate.OPEN
        // APK منقول (غير مثبّت من Google Play): تظهر شاشة الاشتراكات فقط ولا يُفتح التطبيق إلا بالكود الترويجي
        if (!installedFromPlay(c)) return Gate.NEED_SUB
        // التجربة المجانية 3 أيام (تبدأ وتُحسب بوقت خادم Firebase، لا بساعة الجوال)
        if (Trial.active(c)) return Gate.OPEN
        if (BillingCfg.TEST_MODE) {
            val seen = c.getSharedPreferences("billing", Context.MODE_PRIVATE).getBoolean("test_seen", false)
            return if (seen || entitled(c)) Gate.OPEN else Gate.NEED_SUB
        }
        // ملاحظة أمنية: لا استثناء لنسخ debug هنا، لأن أي شخص يستطيع إعادة تعبئة APK بعلامة debuggable.
        if (!installedFromPlay(c)) return Gate.NOT_LICENSED
        if (Integrity.flaggedBad(c)) return Gate.NOT_LICENSED
        return if (entitled(c)) Gate.OPEN else Gate.NEED_SUB
    }

    private fun entitled(c: Context): Boolean {
        if (Promo.active(c)) return true
        val p = c.getSharedPreferences("billing", Context.MODE_PRIVATE)
        if (!p.getBoolean("active", false)) return false
        val age = TrustedTime.now(c) - p.getLong("verified", 0L)
        return age in 0..(BillingCfg.OFFLINE_GRACE_DAYS * 86_400_000L)
    }

    private fun setActive(active: Boolean) {
        prefs().edit().putBoolean("active", active).putLong("verified", TrustedTime.now(app)).apply()
    }

    // ---------------- الاتصال بـ Google Play ----------------

    fun start(c: Context) {
        app = c.applicationContext
        if (client == null) {
            client = BillingClient.newBuilder(app)
                .setListener(this)
                .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
                .build()
        }
        connect()
    }

    private fun connect() {
        val cl = client ?: return
        if (cl.isReady) {
            refresh()
            return
        }
        if (connecting) return
        connecting = true
        cl.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(r: BillingResult) {
                connecting = false
                if (r.responseCode == BillingClient.BillingResponseCode.OK) {
                    refresh()
                } else {
                    lastError = "تعذّر الاتصال بمتجر Google Play (${r.responseCode})"
                    notifyChange()
                }
            }

            override fun onBillingServiceDisconnected() {
                connecting = false
            }
        })
    }

    /** يعيد تحميل الأسعار والمشتريات الحالية. */
    fun refresh() {
        val cl = client ?: return
        if (!cl.isReady) {
            connect()
            return
        }
        loadProducts()
        restore(silent = true)
    }

    private fun loadProducts() {
        val cl = client ?: return
        val q = QueryProductDetailsParams.newBuilder()
            .setProductList(
                listOf(
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(BillingCfg.PRODUCT_ID)
                        .setProductType(BillingClient.ProductType.SUBS)
                        .build()
                )
            ).build()
        cl.queryProductDetailsAsync(q) { r, list ->
            if (r.responseCode != BillingClient.BillingResponseCode.OK || list.isEmpty()) {
                lastError = "الاشتراك غير متاح حاليًا في المتجر"
                main.post { notifyChange() }
                return@queryProductDetailsAsync
            }
            val d = list[0]
            val offers = d.subscriptionOfferDetails.orEmpty()
            val out = ArrayList<Plan>()
            for (id in BillingCfg.PLANS) {
                val ofs = offers.filter { it.basePlanId == id }
                if (ofs.isEmpty()) continue
                // نفضّل العرض الذي فيه فترة مجانية (يظهر فقط إن كان المستخدم مؤهلًا من Google)
                val trial = ofs.firstOrNull { o -> o.pricingPhases.pricingPhaseList.any { it.priceAmountMicros == 0L } }
                val o = trial ?: ofs.firstOrNull { it.offerId == null } ?: ofs[0]
                val phases = o.pricingPhases.pricingPhaseList
                val rec = phases.last()
                val months = when (rec.billingPeriod) {
                    "P1Y" -> 12
                    "P6M" -> 6
                    "P3M" -> 3
                    else -> 1
                }
                val per = rec.priceAmountMicros / months
                out.add(
                    Plan(
                        id, d, o.offerToken, trial != null, rec.formattedPrice,
                        money(per, rec.priceCurrencyCode), months, rec.priceAmountMicros, rec.priceCurrencyCode
                    )
                )
            }
            plans = out
            lastError = if (out.isEmpty()) "لم يتم العثور على خطط الاشتراك في المتجر" else ""
            main.post { notifyChange() }
        }
    }

    private fun money(micros: Long, cur: String): String = try {
        val f = NumberFormat.getCurrencyInstance(Locale.US)
        f.currency = Currency.getInstance(cur)
        f.format(micros / 1_000_000.0)
    } catch (e: Exception) {
        String.format(Locale.US, "%.2f %s", micros / 1_000_000.0, cur)
    }

    /** نسبة التوفير مقارنة بالخطة الشهرية. */
    fun savingPercent(p: Plan): Int {
        val m = plans.firstOrNull { it.id == BillingCfg.PLAN_MONTHLY } ?: return 0
        if (p.months <= 1 || m.micros <= 0) return 0
        val full = m.micros * p.months.toDouble()
        return Math.round((1 - p.micros / full) * 100).toInt().coerceAtLeast(0)
    }

    /** استعادة الاشتراك (أو فحص صامت عند البدء). */
    fun restore(silent: Boolean = false) {
        val cl = client ?: return
        if (!cl.isReady) {
            connect()
            return
        }
        cl.queryPurchasesAsync(
            QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build()
        ) { r, list ->
            if (r.responseCode == BillingClient.BillingResponseCode.OK) {
                handle(list)
                if (!silent && !hasActive(list)) lastError = "لا يوجد اشتراك فعّال على هذا الحساب"
                main.post { notifyChange() }
            }
        }
    }

    private fun hasActive(list: List<Purchase>) = list.any {
        it.purchaseState == Purchase.PurchaseState.PURCHASED && it.products.contains(BillingCfg.PRODUCT_ID)
    }

    private fun handle(list: List<Purchase>?) {
        val l = list.orEmpty()
        pending = l.any { it.purchaseState == Purchase.PurchaseState.PENDING }
        val ok = l.filter {
            it.purchaseState == Purchase.PurchaseState.PURCHASED && it.products.contains(BillingCfg.PRODUCT_ID)
        }
        for (p in ok) if (!p.isAcknowledged) {
            client?.acknowledgePurchase(
                AcknowledgePurchaseParams.newBuilder().setPurchaseToken(p.purchaseToken).build()
            ) { }
        }
        setActive(ok.isNotEmpty())
    }

    /** الوضع التجريبي: تخطّي الشاشة والدخول للتطبيق. */
    fun skipTest(c: Context) {
        c.getSharedPreferences("billing", Context.MODE_PRIVATE).edit().putBoolean("test_seen", true).apply()
        notifyChange()
    }

    /** يفتح شاشة الدفع من Google لخطة معيّنة. */
    fun buy(act: Activity, plan: Plan?) {
        if (!installedFromPlay(act)) {
            lastError = "الاشتراك متاح عبر Google Play فقط. إن كان لديك كود ترويجي فاضغط «كود ترويجي»."
            notifyChange()
            return
        }
        if (plan == null) {
            if (BillingCfg.TEST_MODE) {   // لا متجر متصل: نحاكي نجاح الاشتراك
                setActive(true)
                skipTest(act)
            } else {
                lastError = "الاشتراك غير متاح حاليًا في المتجر"
                notifyChange()
            }
            return
        }
        val cl = client
        if (cl == null || !cl.isReady) {
            lastError = "المتجر غير جاهز، تحقّق من الإنترنت ثم أعد المحاولة"
            connect()
            notifyChange()
            return
        }
        val pd = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(plan.details)
            .setOfferToken(plan.offerToken)
            .build()
        val r = cl.launchBillingFlow(act, BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(pd)).build())
        if (r.responseCode != BillingClient.BillingResponseCode.OK) {
            lastError = "تعذّر فتح شاشة الدفع (${r.responseCode})"
            notifyChange()
        }
    }

    override fun onPurchasesUpdated(r: BillingResult, list: MutableList<Purchase>?) {
        when (r.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                handle(list)
                lastError = ""
            }
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> restore(false)
            BillingClient.BillingResponseCode.USER_CANCELED -> lastError = ""
            else -> lastError = "لم تكتمل العملية (${r.responseCode})"
        }
        main.post { notifyChange() }
    }

    private fun notifyChange() {
        onChange?.invoke()
    }
}

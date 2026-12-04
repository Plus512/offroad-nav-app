package com.aldlelah.flightsim

import android.content.Context
import android.view.ViewGroup

/**
 * أدوات صغيرة يحتاجها Paywall.kt (منسوخ 1:1 من الدليلة +) — نظيرة MATCH/WRAP/dp()
 * المعرّفة هناك في Ui.kt. محاكي الطيران لا يملك ذلك الملف (بنيته مختلفة: XML + viewBinding
 * بدل بناء الواجهات برمجياً)، لذا عُزلت هذه الثلاثة هنا بلا أي تغيير في قيمتها أو سلوكها.
 */
const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

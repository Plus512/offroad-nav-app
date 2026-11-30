package com.aldlelah.flightsim

/** A well-known place the user can tap on the map to see a short info card about. */
data class Landmark(val name: String, val lat: Double, val lon: Double, val description: String)

/**
 * A small curated list of well-known landmarks/cities (focused on Jordan and the wider
 * region, plus a handful of globally iconic places) — shown as an info card when the user
 * taps near one on the map. Not meant to be exhaustive; just enough to make flying around
 * feel guided rather than an empty satellite photo.
 */
object Landmarks {
    val all: List<Landmark> = listOf(
        Landmark("البحر الميت", 31.5590, 35.4732, "أخفض نقطة يابسة على سطح الأرض، ومياهه شديدة الملوحة تسمح بالطفو عليها بسهولة."),
        Landmark("البتراء", 30.3285, 35.4444, "مدينة أثرية نبطية منحوتة في الصخر الوردي، وأحد عجائب الدنيا السبع الجديدة."),
        Landmark("وادي رم", 29.5760, 35.4206, "وادٍ صحراوي شاسع بتكويناته الصخرية الحمراء، استُخدم كموقع تصوير لأفلام عالمية."),
        Landmark("عمّان", 31.9454, 35.9284, "عاصمة الأردن، مدينة تاريخية بُنيت على عدة تلال وتجمع بين الآثار الرومانية والحياة الحديثة."),
        Landmark("العقبة", 29.5319, 35.0061, "ميناء الأردن الوحيد على البحر الأحمر، ووجهة للغوص والشواطئ."),
        Landmark("جرش", 32.2811, 35.8916, "من أفضل المدن الرومانية المحفوظة خارج إيطاليا، تشتهر بأعمدتها وشوارعها المرصوفة."),
        Landmark("دبي", 25.2048, 55.2708, "مدينة إماراتية حديثة تشتهر بناطحات السحاب وبرج خليفة، أطول مبنى في العالم."),
        Landmark("الرياض", 24.7136, 46.6753, "عاصمة المملكة العربية السعودية ومركزها السياسي والاقتصادي."),
        Landmark("مكة المكرمة", 21.4225, 39.8262, "أقدس مدينة عند المسلمين، وتضم المسجد الحرام والكعبة المشرفة."),
        Landmark("المدينة المنورة", 24.5247, 39.5692, "ثاني أقدس مدينة عند المسلمين، وتضم المسجد النبوي الشريف."),
        Landmark("القاهرة", 30.0444, 31.2357, "عاصمة مصر وأكبر مدنها، وتقع على ضفاف نهر النيل قرب أهرامات الجيزة."),
        Landmark("أهرامات الجيزة", 29.9792, 31.1342, "أهرامات مصرية قديمة من أقدم عجائب الدنيا السبع وآخرها بقاءً."),
        Landmark("الربع الخالي", 20.0, 51.0, "أكبر صحراء رملية متصلة في العالم، تمتد عبر السعودية وعُمان والإمارات واليمن."),
        Landmark("دمشق", 33.5138, 36.2765, "من أقدم المدن المأهولة في العالم بشكل متواصل، وعاصمة سوريا."),
        Landmark("بيروت", 33.8938, 35.5018, "عاصمة لبنان، مدينة ساحلية على البحر المتوسط."),
        Landmark("إسطنبول", 41.0082, 28.9784, "مدينة تركية تمتد على قارتي آسيا وأوروبا، تفصل بينهما مضيق البوسفور."),
        Landmark("باريس", 48.8566, 2.3522, "عاصمة فرنسا، وتضم برج إيفل ومتحف اللوفر."),
        Landmark("نيويورك", 40.7128, -74.0060, "أكبر مدن الولايات المتحدة، وتشتهر بناطحات سحابها وتمثال الحرية."),
        Landmark("طوكيو", 35.6762, 139.6503, "عاصمة اليابان وأكبر مدنها، من أكثر المدن ازدحامًا بالسكان في العالم.")
    )

    /** Nearest landmark to [lat]/[lon] within [maxKm], or null if none is close enough. */
    fun nearestWithin(lat: Double, lon: Double, maxKm: Double, haversineKm: (Double, Double, Double, Double) -> Double): Landmark? {
        var best: Landmark? = null
        var bestDist = Double.MAX_VALUE
        for (l in all) {
            val d = haversineKm(lat, lon, l.lat, l.lon)
            if (d < bestDist) {
                bestDist = d
                best = l
            }
        }
        return if (bestDist <= maxKm) best else null
    }
}

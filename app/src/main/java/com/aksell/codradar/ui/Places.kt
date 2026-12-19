package com.aksell.codradar.ui

/** Country -> flag emoji and city -> Persian name for the places CoD servers live in. Pure Kotlin. */
object Places {
    private val ISO = mapOf(
        "Australia" to "AU", "Brazil" to "BR", "Canada" to "CA", "Chile" to "CL", "Germany" to "DE",
        "India" to "IN", "Japan" to "JP", "Kenya" to "KE", "Mexico" to "MX", "Nigeria" to "NG",
        "South Africa" to "ZA", "United Arab Emirates" to "AE", "United Kingdom" to "GB",
        "United States" to "US", "France" to "FR", "Netherlands" to "NL", "Singapore" to "SG",
        "Hong Kong" to "HK", "South Korea" to "KR", "Korea" to "KR", "Taiwan" to "TW", "Turkey" to "TR",
        "Türkiye" to "TR", "Russia" to "RU", "Italy" to "IT", "Spain" to "ES", "Poland" to "PL",
        "Sweden" to "SE", "Bahrain" to "BH", "Saudi Arabia" to "SA", "Qatar" to "QA", "Iran" to "IR",
        "Indonesia" to "ID", "Thailand" to "TH", "Vietnam" to "VN", "Philippines" to "PH",
        "Malaysia" to "MY", "Argentina" to "AR", "Colombia" to "CO", "Peru" to "PE", "Egypt" to "EG",
        "Israel" to "IL", "Ireland" to "IE", "Switzerland" to "CH", "Austria" to "AT", "Finland" to "FI",
        "Norway" to "NO", "Denmark" to "DK", "Belgium" to "BE", "Portugal" to "PT", "Romania" to "RO",
        "Ukraine" to "UA", "Kazakhstan" to "KZ", "Pakistan" to "PK", "Oman" to "OM", "Kuwait" to "KW",
        "China" to "CN", "New Zealand" to "NZ", "Bangladesh" to "BD", "Myanmar" to "MM", "Uzbekistan" to "UZ"
    )

    private val CITY_FA = mapOf(
        "Sydney" to "سیدنی", "São Paulo" to "سائوپائولو", "Sao Paulo" to "سائوپائولو", "Toronto" to "تورنتو",
        "Santiago" to "سانتیاگو", "Frankfurt am Main" to "فرانکفورت", "Frankfurt" to "فرانکفورت",
        "Mumbai" to "بمبئی", "Tokyo" to "توکیو", "Yokohama" to "یوکوهاما", "Nairobi" to "نایروبی",
        "Cristo Rey" to "مکزیک", "Mexico City" to "مکزیکوسیتی", "Querétaro" to "کرتارو", "Lagos" to "لاگوس",
        "Johannesburg" to "ژوهانسبورگ", "Dubai" to "دبی", "London" to "لندن", "Ashburn" to "اشبرن",
        "Chicago" to "شیکاگو", "Dallas" to "دالاس", "Hamilton" to "همیلتون", "Miami" to "میامی",
        "Santa Clara" to "سانتا کلارا", "Los Angeles" to "لس‌آنجلس", "Seattle" to "سیاتل",
        "New York" to "نیویورک", "Amsterdam" to "آمستردام", "Paris" to "پاریس", "Singapore" to "سنگاپور",
        "Hong Kong" to "هنگ‌کنگ", "Seoul" to "سئول", "Istanbul" to "استانبول", "Moscow" to "مسکو",
        "Bahrain" to "بحرین", "Manama" to "منامه", "Riyadh" to "ریاض", "Jeddah" to "جده", "Doha" to "دوحه",
        "Tehran" to "تهران", "Jakarta" to "جاکارتا", "Bangkok" to "بانکوک", "Warsaw" to "ورشو",
        "Stockholm" to "استکهلم", "Madrid" to "مادرید", "Milan" to "میلان", "Vienna" to "وین",
        "Zurich" to "زوریخ", "Silicon Valley" to "سیلیکون‌ولی", "San Jose" to "سن‌خوزه",
        "Washington" to "واشنگتن", "Sterling" to "استرلینگ", "Frankfurt am Main (Ostend)" to "فرانکفورت",
        // v0.1.2: cities of the bundled range table
        "Almaty" to "آلماتی", "Atlanta" to "آتلانتا", "Batam" to "باتام", "Bengaluru" to "بنگلور", "Bogotá" to "بوگوتا",
        "Buenos Aires" to "بوئنوس‌آیرس", "Cairo" to "قاهره", "Cebu City" to "سبو", "Chennai" to "چنای",
        "Chiyoda City" to "توکیو", "Shibuya City" to "توکیو", "City of London" to "لندن", "Davao City" to "داوائو",
        "Delhi" to "دهلی", "Denver" to "دنور", "Dhaka" to "داکا", "Fortaleza" to "فورتالزا", "Fujairah" to "فجیره",
        "Hanoi" to "هانوی", "Helsinki" to "هلسینکی", "Ho Chi Minh City" to "هوشی‌مین", "Hyderabad" to "حیدرآباد",
        "Islamabad" to "اسلام‌آباد", "Kaohsiung" to "کائوسیونگ", "Karachi" to "کراچی", "Kolkata" to "کلکته",
        "Kuala Lumpur" to "کوالالامپور", "Kuwait City" to "کویت", "Lima" to "لیما", "Manila" to "مانیل",
        "Marseille" to "مارسی", "Medan" to "مدان", "Melbourne" to "ملبورن", "México" to "مکزیکوسیتی",
        "New York City" to "نیویورک", "Osaka" to "اوساکا", "Querétaro City" to "کرتارو", "Rio de Janeiro" to "ریو",
        "Surabaya" to "سورابایا", "Taipei" to "تایپه", "Taoyuan" to "تائویوان", "Tashkent" to "تاشکند",
        "Tel Aviv" to "تل‌آویو", "Vancouver" to "ونکوور", "Yangon" to "یانگون", "Makassar" to "ماکاسار",
        "Pekanbaru" to "پکان‌بارو", "Shah Alam" to "شاه‌عالم", "Haidian" to "پکن"
    )

    private val COUNTRY_FA = mapOf(
        "Germany" to "آلمان", "United Kingdom" to "انگلیس", "United States" to "آمریکا", "Canada" to "کانادا",
        "Japan" to "ژاپن", "Brazil" to "برزیل", "India" to "هند", "United Arab Emirates" to "امارات",
        "Australia" to "استرالیا", "Chile" to "شیلی", "Kenya" to "کنیا", "Mexico" to "مکزیک",
        "Nigeria" to "نیجریه", "South Africa" to "آفریقای جنوبی", "Singapore" to "سنگاپور", "France" to "فرانسه",
        "Netherlands" to "هلند", "Turkey" to "ترکیه", "Bahrain" to "بحرین", "Saudi Arabia" to "عربستان"
    )

    /** Regional-indicator flag, or a white flag when the country is unknown. */
    fun flag(country: String?): String {
        val code = country?.let { ISO[it.trim()] } ?: return "\uD83C\uDFF3\uFE0F"
        val sb = StringBuilder()
        for (c in code) sb.appendCodePoint(0x1F1E6 + (c - 'A'))
        return sb.toString()
    }

    /** Persian city name; falls back to the Persian country, then to the original text, then "؟". */
    fun city(city: String?, country: String?): String =
        city?.trim()?.takeIf { it.isNotEmpty() }?.let { CITY_FA[it] ?: it }
            ?: country?.trim()?.takeIf { it.isNotEmpty() }?.let { COUNTRY_FA[it] ?: it }
            ?: "؟"

    /** Persian place name; a location guessed from neighbouring IPs (subnet24/inferred) gets a subtle "~". */
    fun city(city: String?, country: String?, locSource: String?): String {
        val n = city(city, country)
        return if (n != "؟" && com.aksell.codradar.geo.Location.isApproxCode(locSource)) "~$n" else n
    }
}

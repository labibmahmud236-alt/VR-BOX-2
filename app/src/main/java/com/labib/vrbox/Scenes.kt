package com.labib.vrbox

import com.labib.vrbox.ui.SceneInfo

/** The 12 bundled real 360° equirectangular environments (see CREDITS.md). */
object Scenes {
    val ALL = listOf(
        SceneInfo("01_beach.jpg", "সমুদ্র সৈকত", "Sea Beach"),
        SceneInfo("02_clouds.jpg", "মেঘলা আকাশ", "Cloudy Sky"),
        SceneInfo("03_snowy_city.jpg", "বরফের শহর", "Snowy Town"),
        SceneInfo("04_rooftop.jpg", "ছাদের ওপর", "Rooftop"),
        SceneInfo("05_riverside.jpg", "নদীর ধার", "Riverside"),
        SceneInfo("06_mountain.jpg", "পাহাড়ের চূড়া", "Mountain Top"),
        SceneInfo("07_forest.jpg", "বন", "Forest"),
        SceneInfo("08_night_city.jpg", "রাতের শহর", "Night City"),
        SceneInfo("09_starry_sky.jpg", "তারাভরা আকাশ", "Starry Sky"),
        SceneInfo("10_desert_sunset.jpg", "মরুভূমিতে সূর্যাস্ত", "Desert Sunset"),
        SceneInfo("11_waterfall_lake.jpg", "হ্রদ", "Lake Sunrise"),
        SceneInfo("12_home_theater.jpg", "সিনেমা হল", "Cinema")
    )
}

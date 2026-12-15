package atlow.chemi.mymada.integrations

object DispatchContract {
    val regionKeys = listOf("jerusalem", "ayalon", "asher", "gilboa", "dan", "yarden",
        "yarkon", "carmel", "lachish", "negev", "sharon", "moked4")
    // Persisted merhav indices: keep this order for Settings, migration and dispatch.
    val regions = listOf("ירושלים", "איילון", "אשר", "גלבוע", "דן", "ירדן", "ירקון", "כרמל", "לכיש", "נגב", "שרון", "מוקד 4")
    @JvmStatic fun region(index: Int) = index.takeIf { it in regions.indices } ?: 0
}

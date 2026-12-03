package starguide.core.sky

/** Место наблюдения: широта (+север), долгота (+восток), высота над уровнем моря. */
data class GeoLocation(val latDeg: Double, val lonDeg: Double, val heightM: Double = 0.0) {
    init {
        require(latDeg.isFinite() && latDeg in -90.0..90.0) { "широта вне диапазона: $latDeg" }
        require(lonDeg.isFinite() && lonDeg in -180.0..180.0) { "долгота вне диапазона: $lonDeg" }
        require(heightM.isFinite()) { "высота должна быть числом" }
    }

    /** Координаты, округлённые до 0,01° — для запросов во внешние сервисы и журнала. */
    fun rounded(): GeoLocation = GeoLocation(Math.round(latDeg * 100) / 100.0, Math.round(lonDeg * 100) / 100.0, Math.round(heightM).toDouble())
}

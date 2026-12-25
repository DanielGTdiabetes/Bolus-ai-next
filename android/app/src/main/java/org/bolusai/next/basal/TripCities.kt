package org.bolusai.next.basal

import android.icu.text.TimeZoneNames
import android.icu.util.TimeZone
import android.icu.util.ULocale
import java.text.Normalizer
import java.time.DateTimeException
import java.time.ZoneId
import java.util.Locale

/** One time zone as the person looks for it: its city and country in Spanish, and the identifier it stands for. */
internal data class TripCity(val id: String, val name: String, val country: String?) {
    val label: String get() = if (country == null || country == name) name else "$name ($country)"
}

/** Pure search of a city by its name, its country or its identifier, without accents or capitals. */
internal object TripCitySearch {
    /** Rows shown at once and letters from which the list opens; sizes of the screen. */
    const val SHOWN = 6
    const val MIN_LETTERS = 2

    private val MARKS = Regex("\\p{M}+")

    fun plain(text: String): String = MARKS.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "")
        .lowercase(Locale.ROOT).replace('_', ' ').trim()

    fun find(cities: List<TripCity>, typed: String): List<TripCity> {
        val wanted = plain(typed)
        if (wanted.length < MIN_LETTERS) return emptyList()
        return cities.mapNotNull { city ->
            val name = plain(city.name)
            when {
                name == wanted -> 0
                name.startsWith(wanted) -> 1
                wanted in name || plain(city.label).startsWith(wanted) -> 2
                wanted in plain(city.country.orEmpty()) || wanted in plain(city.id) -> 3
                else -> null
            }?.let { it to city }
        }.sortedWith(compareBy({ it.first }, { plain(it.second.name) }, { it.second.id })).map { it.second }.take(SHOWN)
    }

    /** `America/Argentina/Buenos_Aires` as «Buenos Aires»: the name when the platform has none of its own. */
    fun fromId(id: String): String = id.substringAfterLast('/').replace('_', ' ')
}

/** The zones and their Spanish names of the phone's own database. Nothing is downloaded. */
internal object AndroidTripCities {
    private val spanish = ULocale("es", "ES")
    private val names by lazy { TimeZoneNames.getInstance(spanish) }

    fun name(id: String): String = names.getExemplarLocationName(id)?.takeIf { it.isNotBlank() } ?: TripCitySearch.fromId(id)

    fun city(id: String): TripCity = TripCity(id, name(id), country(id))

    private fun country(id: String): String? = try {
        // Two letters are a country; `001` is a zone of none.
        TimeZone.getRegion(id).takeIf { it.length == 2 && it.all(Char::isLetter) }
            ?.let { Locale.Builder().setRegion(it).build().getDisplayCountry(Locale.forLanguageTag("es-ES")) }
            ?.takeIf { it.isNotBlank() }
    } catch (_: IllegalArgumentException) {
        null
    }

    val all: List<TripCity> by lazy {
        TimeZone.getAvailableIDs().filter { id ->
            TimeZone.getCanonicalID(id) == id && try { ZoneId.of(id); true } catch (_: DateTimeException) { false }
        }.map(::city).filter { it.country != null }
    }
}

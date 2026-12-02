package com.example.service

import java.text.Normalizer
import java.time.LocalDate
import java.time.temporal.ChronoUnit

enum class BudgetScope(val label: String) {
    TOTAL("total del viaje"),
    PER_PERSON("por persona"),
    PER_NIGHT("por noche"),
    ACCOMMODATION("alojamiento"),
    UNKNOWN("sin especificar"),
}

data class DateRange(val start: LocalDate, val end: LocalDate)

data class BudgetSignal(
    val maximum: Double? = null,
    val minimum: Double? = null,
    val currency: String = "EUR",
    val scope: BudgetScope = BudgetScope.UNKNOWN,
)

data class GuestSignal(
    val adults: Int = 2,
    val childrenAges: List<Int> = emptyList(),
    val childrenCount: Int = 0,
    val rooms: Int = 1,
    val specified: Boolean = false,
)

data class TravelRequestProfile(
    val startDate: LocalDate? = null,
    val endDate: LocalDate? = null,
    val adults: Int = 2,
    val childrenAges: List<Int> = emptyList(),
    val childrenCount: Int = 0,
    val rooms: Int = 1,
    val travelersSpecified: Boolean = false,
    val minimumBudget: Double? = null,
    val maximumBudget: Double? = null,
    val budgetCurrency: String = "EUR",
    val budgetScope: BudgetScope = BudgetScope.UNKNOWN,
    val amenities: List<String> = emptyList(),
    val preferences: List<String> = emptyList(),
    val excludedPreferences: List<String> = emptyList(),
    val mentionsHotels: Boolean = false,
    val mentionsFlights: Boolean = false,
    val comparisonRequested: Boolean = false,
    val detailsRequested: Boolean = false,
    val accessibilityRequired: Boolean = false,
    val travelingWithPets: Boolean = false,
    val season: String? = null,
    val detectedFilters: List<String> = emptyList(),
    val limitations: List<String> = emptyList(),
) {
    val hasExactDates: Boolean get() = startDate != null && endDate != null
    val nights: Long? get() = if (startDate != null && endDate != null) ChronoUnit.DAYS.between(startDate, endDate) else null

    fun promptHints(): Map<String, Any> = linkedMapOf<String, Any>().apply {
        if (startDate != null && endDate != null) {
            put("fechas", "$startDate/$endDate")
            nights?.let { put("noches", it) }
        }
        if (maximumBudget != null || minimumBudget != null) {
            maximumBudget?.let { put("presupuesto_maximo", it) }
            minimumBudget?.let { put("presupuesto_minimo", it) }
            put("moneda", budgetCurrency)
            put("ambito_presupuesto", budgetScope.label)
        }
        if (travelersSpecified) put("adultos", adults)
        if (childrenAges.isNotEmpty()) {
            put("edades_ninos", childrenAges)
        } else if (childrenCount > 0) {
            put("numero_ninos_sin_edad", childrenCount)
        }
        if (rooms != 1) put("habitaciones", rooms)
        if (amenities.isNotEmpty()) put("servicios", amenities)
        if (preferences.isNotEmpty()) put("prefiere", preferences)
        if (excludedPreferences.isNotEmpty()) put("evita", excludedPreferences)
        if (season != null) put("temporada", season)
        if (mentionsHotels) put("pide_alojamiento", true)
        if (mentionsFlights) put("pide_vuelos", true)
        if (comparisonRequested) put("pide_comparacion", true)
        if (detailsRequested) put("pide_detalle", true)
        if (accessibilityRequired) put("requiere_accesibilidad", true)
        if (travelingWithPets) put("viaja_con_mascotas", true)
        if (limitations.isNotEmpty()) put("limitaciones_detectadas", limitations)
    }
}

object TravelQueryParser {
    private val monthNumbers = mapOf(
        "enero" to 1, "january" to 1,
        "febrero" to 2, "february" to 2,
        "marzo" to 3, "march" to 3,
        "abril" to 4, "april" to 4,
        "mayo" to 5, "may" to 5,
        "junio" to 6, "june" to 6,
        "julio" to 7, "july" to 7,
        "agosto" to 8, "august" to 8,
        "septiembre" to 9, "setiembre" to 9, "september" to 9,
        "octubre" to 10, "october" to 10,
        "noviembre" to 11, "november" to 11,
        "diciembre" to 12, "december" to 12,
    )

    private val monthNames = listOf(
        "", "enero", "febrero", "marzo", "abril", "mayo", "junio",
        "julio", "agosto", "septiembre", "octubre", "noviembre", "diciembre",
    )

    private val seasonByMonth = mapOf(
        12 to "invierno", 1 to "invierno", 2 to "invierno",
        3 to "primavera", 4 to "primavera", 5 to "primavera",
        6 to "verano", 7 to "verano", 8 to "verano",
        9 to "otoño", 10 to "otoño", 11 to "otoño",
    )

    private val hotelTerms = setOf(
        "hotel", "hoteles", "alojamiento", "alojamientos", "alojarme", "alojarse",
        "dormir", "habitacion", "habitaciones", "hostal", "hostales", "apartamento", "apartamentos",
        "estancia", "booking", "accommodation", "stay", "room", "rooms", "lodging",
    )
    private val flightTerms = setOf(
        "vuelo", "vuelos", "avion", "aviones", "aerolinea", "aerolineas",
        "aeropuerto", "flight", "flights", "plane", "airline",
    )
    private val comparisonTerms = setOf(
        "compara", "comparar", "comparacion", "comparativa", "versus", "vs",
        "mejor", "mejores", "diferencia", "diferencias", "compare", "comparison", "better",
    )
    private val detailTerms = setOf(
        "detalle", "detalles", "informacion", "puntos de interes", "que ver",
        "atracciones", "attractions", "more info", "details", "interesting",
    )
    private val preferenceTerms = linkedMapOf(
        "costa o playa" to setOf("playa", "playas", "costa", "costero", "costera", "mar", "oceano", "isla", "beach", "coast", "sea", "island"),
        "montaña" to setOf("montana", "montanas", "sierra", "alpes", "andes", "volcan", "volcanes", "esqui", "ski", "mountain", "mountains"),
        "ciudad" to setOf("ciudad", "urbano", "urbana", "metropoli", "capital", "arquitectura", "city", "urban"),
        "naturaleza" to setOf("naturaleza", "natural", "parque", "bosque", "selva", "safari", "fiordo", "cascada", "lago", "aurora", "paisaje", "nature", "forest", "lake", "waterfall"),
        "gastronomía" to setOf("gastronomia", "gastronomico", "gastronomica", "comida", "cocina", "tapas", "vino", "cafe", "mercado", "culinario", "culinaria", "food", "cuisine", "wine", "gastronomy"),
        "ambiente romántico" to setOf("romantico", "romantica", "romance", "pareja", "luna de miel", "amor", "romantic", "honeymoon"),
    )

    private val exclusionPrefixes = listOf("sin", "evitar", "no quiero", "no me interesa", "without", "avoid")

    fun analyze(query: String): TravelRequestProfile {
        val normalized = normalize(query)
        val dates = parseExactDates(query)
        val budget = parseBudget(query)
        val guests = parseGuests(normalized)
        val childrenCount = maxOf(guests.childrenCount, guests.childrenAges.size)
        val amenities = HotelAmenities.detect(normalized)
        val preferences = preferenceTerms.filterValues { terms -> terms.any { containsTerm(normalized, it) } }.keys.toList()
        val excludedPreferences = preferenceTerms.values
            .flatten()
            .filter { term -> exclusionPrefixes.any { prefix -> containsTerm(normalized, "$prefix $term") } }
            .distinct()
        val mentionsHotels = hotelTerms.any { containsTerm(normalized, it) }
        val mentionsFlights = flightTerms.any { containsTerm(normalized, it) }
        val comparisonRequested = comparisonTerms.any { containsTerm(normalized, it) }
        val detailsRequested = detailTerms.any { containsTerm(normalized, it) }
        val accessibilityRequired = HotelAmenities.ACCESSIBILITY in amenities ||
            setOf("accesible", "accesibilidad", "movilidad reducida", "silla de ruedas", "wheelchair", "accessible")
                .any { containsTerm(normalized, it) }
        val travelingWithPets = HotelAmenities.PETS in amenities ||
            setOf("mascotas", "mascota", "pet friendly", "perro", "gato", "dog", "cat")
                .any { containsTerm(normalized, it) }
        val season = dates?.let { seasonByMonth[it.start.monthValue] } ?: detectSeason(normalized)

        val detectedFilters = buildList {
            if (dates != null) add("Fechas: ${dates.start} a ${dates.end}")
            if (guests.specified) add("Viajeros: ${guests.adults} adultos" + if (childrenCount > 0) ", $childrenCount niños" else "")
            if (guests.rooms > 1) add("Habitaciones: ${guests.rooms}")
            budget?.let { signal ->
                val amount = signal.maximum ?: signal.minimum
                if (amount != null) {
                    val prefix = if (signal.maximum != null) "Presupuesto máximo" else "Presupuesto mínimo"
                    add("$prefix: ${formatAmount(amount)} ${signal.currency}")
                    if (signal.scope != BudgetScope.UNKNOWN) add("Ámbito del presupuesto: ${signal.scope.label}")
                }
            }
            if (amenities.isNotEmpty()) add("Servicios: ${amenities.joinToString(", ")}")
            preferences.forEach { add("Preferencia: $it") }
            excludedPreferences.forEach { add("Preferencia excluida: $it") }
            season?.let { add("Temporada: $it") }
            if (mentionsFlights) add("Vuelos solicitados")
            if (comparisonRequested) add("Comparación solicitada")
        }

        val limitations = buildList {
            if (guests.childrenCount > guests.childrenAges.size) {
                add("Se mencionan ${guests.childrenCount} niños sin todas sus edades; no se asumirán edades no indicadas.")
            }
            if (budget?.maximum != null && budget.scope == BudgetScope.UNKNOWN) {
                add("El presupuesto no especifica si es total, por persona o por noche; no se convertirá automáticamente.")
            }
            val nights = if (dates != null) ChronoUnit.DAYS.between(dates.start, dates.end) else null
            if (nights != null && nights > 30) {
                add("La estancia supera 30 noches; el buscador de hoteles no acepta estancias tan largas.")
            }
            if (travelingWithPets) {
                add("La admisión de mascotas solo se considera cuando el catálogo la declara explícitamente.")
            }
        }

        return TravelRequestProfile(
            startDate = dates?.start,
            endDate = dates?.end,
            adults = guests.adults,
            childrenAges = guests.childrenAges,
            childrenCount = childrenCount,
            rooms = guests.rooms,
            travelersSpecified = guests.specified,
            minimumBudget = budget?.minimum,
            maximumBudget = budget?.maximum,
            budgetCurrency = budget?.currency ?: "EUR",
            budgetScope = budget?.scope ?: BudgetScope.UNKNOWN,
            amenities = amenities,
            preferences = preferences,
            excludedPreferences = excludedPreferences,
            mentionsHotels = mentionsHotels,
            mentionsFlights = mentionsFlights,
            comparisonRequested = comparisonRequested,
            detailsRequested = detailsRequested,
            accessibilityRequired = accessibilityRequired,
            travelingWithPets = travelingWithPets,
            season = season,
            detectedFilters = detectedFilters.distinct(),
            limitations = limitations.distinct(),
        )
    }

    fun parseExactDates(query: String): DateRange? {
        val iso = Regex("\\b\\d{4}-\\d{2}-\\d{2}\\b")
            .findAll(query)
            .mapNotNull { runCatching { LocalDate.parse(it.value) }.getOrNull() }
            .toList()
        orderRange(iso)?.let { return it }

        val numeric = Regex("\\b(\\d{1,2})[/-](\\d{1,2})[/-](\\d{4})\\b")
            .findAll(query)
            .mapNotNull { match ->
                val day = match.groupValues[1].toIntOrNull()
                val month = match.groupValues[2].toIntOrNull()
                val year = match.groupValues[3].toIntOrNull()
                if (day == null || month == null || year == null) null
                else runCatching { LocalDate.of(year, month, day) }.getOrNull()
            }
            .toList()
        orderRange(numeric)?.let { return it }

        val normalized = normalize(query)
        crossMonthRange(normalized)?.let { return it }
        sameMonthRange(normalized)?.let { return it }
        englishRange(normalized)?.let { return it }
        fullDateRange(normalized)?.let { return it }
        return null
    }

    fun parseBudget(query: String): BudgetSignal? {
        val soft = softNormalize(query)
        val normalized = normalize(query)
        val currency = detectCurrency(query, normalized)
        val maximum = maximumBudget(soft) ?: maximumBudgetWithCurrency(soft)
        val minimum = Regex(
            "(?:desde|a partir de|minimo(?: de)?|from)\\s*(\\d{1,3}(?:[.,]\\d{3})+(?:[.,]\\d{1,2})?|\\d{1,7}(?:[.,]\\d{1,2})?)\\s*(?:euros?|eur|€|usd|\\$|gbp|£)",
            RegexOption.IGNORE_CASE,
        ).find(soft)?.groupValues?.get(1)?.let(::parseAmount)
        if (maximum == null && minimum == null) return null
        return BudgetSignal(
            maximum = maximum,
            minimum = minimum,
            currency = currency,
            scope = detectBudgetScope(normalized),
        )
    }

    fun parseGuests(normalizedQuery: String): GuestSignal {
        val normalized = normalizedQuery
        val explicitAdults = Regex("(\\d{1,2})\\s*(?:adultos?|adults?|personas?|people|viajeros?)")
            .find(normalized)?.groupValues?.get(1)?.toIntOrNull()
        val totalGroup = Regex("(?:somos|seremos|vamos)\\s+(\\d{1,2})")
            .find(normalized)?.groupValues?.get(1)?.toIntOrNull()
        val couple = containsTerm(normalized, "pareja") || containsTerm(normalized, "couple")
        val solo = containsTerm(normalized, "viajo solo") || containsTerm(normalized, "viajo sola") ||
            containsTerm(normalized, "para una persona") || containsTerm(normalized, "solo traveler")
        val adults = explicitAdults ?: totalGroup ?: when {
            solo -> 1
            couple -> 2
            else -> 2
        }
        val childrenCount = Regex("(\\d{1,2})\\s*(?:ninos?|ninas?|hijos?|hijas?|children|kids?)")
            .find(normalized)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val childSegment = Regex("(?:ninos?|ninas?|hijos?|hijas?|children|kids?)([^.;]{0,80})")
            .find(normalized)?.groupValues?.get(1).orEmpty()
        val childrenAges = Regex("(\\d{1,2}(?:\\s*(?:,|y|and)\\s*\\d{1,2})*)\\s*(?:anos?|years?)")
            .findAll(childSegment)
            .flatMap { match -> Regex("\\d{1,2}").findAll(match.groupValues[1]) }
            .mapNotNull { it.value.toIntOrNull() }
            .filter { it in 0..17 }
            .distinct()
            .toList()
        val rooms = Regex("(\\d{1,2})\\s*(?:habitaciones?|rooms?)")
            .find(normalized)?.groupValues?.get(1)?.toIntOrNull() ?: 1
        return GuestSignal(
            adults = adults.coerceIn(1, 30),
            childrenAges = childrenAges.take(10),
            childrenCount = childrenCount.coerceIn(0, 10),
            rooms = rooms.coerceIn(1, 10),
            specified = explicitAdults != null || totalGroup != null || couple || solo || childrenCount > 0 || childrenAges.isNotEmpty(),
        )
    }

    fun monthName(month: Int): String = monthNames.getOrElse(month) { "" }

    fun seasonForMonth(month: Int): String? = seasonByMonth[month]

    fun normalize(value: String?): String {
        return Normalizer.normalize(value.orEmpty().lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace('ñ', 'n')
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")
    }

    private fun softNormalize(value: String): String {
        return Normalizer.normalize(value.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace('ñ', 'n')
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun detectSeason(normalized: String): String? {
        val direct = linkedMapOf(
            "verano" to setOf("verano", "estival", "summer"),
            "invierno" to setOf("invierno", "invernal", "winter"),
            "primavera" to setOf("primavera", "spring"),
            "otoño" to setOf("otono", "autumn", "fall"),
        ).entries.firstOrNull { (_, terms) -> terms.any { containsTerm(normalized, it) } }?.key
        if (direct != null) return direct
        val month = monthNumbers.entries.firstOrNull { (name, _) -> containsTerm(normalized, name) }?.value
        return month?.let(seasonByMonth::get)
    }

    private fun orderRange(dates: List<LocalDate>): DateRange? {
        if (dates.size < 2) return null
        val start = dates[0]
        val end = dates[1]
        return if (end.isAfter(start)) DateRange(start, end) else null
    }

    private fun crossMonthRange(normalized: String): DateRange? {
        val match = Regex(
            "(?:del|de)\\s+(\\d{1,2})\\s+de\\s+([a-z]+)(?:\\s+de\\s+(\\d{4}))?\\s+(?:al|hasta\\s+el?)\\s+(\\d{1,2})\\s+de\\s+([a-z]+)(?:\\s+(?:de|del)\\s+(\\d{4}))?",
        ).find(normalized) ?: return null
        val startMonth = monthNumbers[match.groupValues[2]] ?: return null
        val endMonth = monthNumbers[match.groupValues[5]] ?: return null
        val startDay = match.groupValues[1].toIntOrNull() ?: return null
        val endDay = match.groupValues[4].toIntOrNull() ?: return null
        val startYear = match.groupValues[3].toIntOrNull() ?: match.groupValues[6].toIntOrNull() ?: defaultYear()
        val endYear = match.groupValues[6].toIntOrNull() ?: startYear
        return buildRange(startYear, startMonth, startDay, endYear, endMonth, endDay)
    }

    private fun sameMonthRange(normalized: String): DateRange? {
        val match = Regex(
            "(?:del|de)\\s+(\\d{1,2})\\s+(?:al|hasta\\s+el?)\\s+(\\d{1,2})\\s+de\\s+([a-z]+)(?:\\s+(?:de|del)\\s+(\\d{4}))?",
        ).find(normalized)
        if (match != null) {
            val month = monthNumbers[match.groupValues[3]] ?: return null
            val startDay = match.groupValues[1].toIntOrNull() ?: return null
            val endDay = match.groupValues[2].toIntOrNull() ?: return null
            val year = match.groupValues[4].toIntOrNull() ?: defaultYear()
            return buildRange(year, month, startDay, year, month, endDay)
        }
        val compact = Regex(
            "(\\d{1,2})\\s+(?:al|a)\\s+(\\d{1,2})\\s+de\\s+([a-z]+)(?:\\s+(?:de|del)\\s+(\\d{4}))?",
        ).find(normalized) ?: return null
        val month = monthNumbers[compact.groupValues[3]] ?: return null
        val startDay = compact.groupValues[1].toIntOrNull() ?: return null
        val endDay = compact.groupValues[2].toIntOrNull() ?: return null
        val year = compact.groupValues[4].toIntOrNull() ?: defaultYear()
        return buildRange(year, month, startDay, year, month, endDay)
    }

    private fun englishRange(normalized: String): DateRange? {
        val match = Regex(
            "([a-z]+)\\s+(\\d{1,2})\\s+(?:to|until|al)\\s+(\\d{1,2})\\s+(\\d{4})",
        ).find(normalized) ?: return null
        val month = monthNumbers[match.groupValues[1]] ?: return null
        val startDay = match.groupValues[2].toIntOrNull() ?: return null
        val endDay = match.groupValues[3].toIntOrNull() ?: return null
        val year = match.groupValues[4].toIntOrNull() ?: defaultYear()
        return buildRange(year, month, startDay, year, month, endDay)
    }

    private fun fullDateRange(normalized: String): DateRange? {
        val dates = Regex("(\\d{1,2})\\s+de\\s+([a-z]+)(?:\\s+de\\s+(\\d{4}))?")
            .findAll(normalized)
            .mapNotNull { match ->
                val month = monthNumbers[match.groupValues[2]] ?: return@mapNotNull null
                val day = match.groupValues[1].toIntOrNull() ?: return@mapNotNull null
                val year = match.groupValues[3].toIntOrNull() ?: defaultYear()
                val date = runCatching { LocalDate.of(year, month, day) }.getOrNull() ?: return@mapNotNull null
                if (date.isBefore(LocalDate.now()) && match.groupValues[3].isBlank()) date.plusYears(1) else date
            }
            .toList()
        return orderRange(dates)
    }

    private fun buildRange(
        startYear: Int,
        startMonth: Int,
        startDay: Int,
        endYear: Int,
        endMonth: Int,
        endDay: Int,
    ): DateRange? {
        var start = runCatching { LocalDate.of(startYear, startMonth, startDay) }.getOrNull() ?: return null
        var end = runCatching { LocalDate.of(endYear, endMonth, endDay) }.getOrNull() ?: return null
        if (end.isBefore(LocalDate.now()) && startYear == defaultYear() && endYear == defaultYear()) {
            start = start.plusYears(1)
            end = end.plusYears(1)
        }
        return if (end.isAfter(start)) DateRange(start, end) else null
    }

    private fun defaultYear(): Int = LocalDate.now().year

    private fun maximumBudget(soft: String): Double? {
        val regex = Regex(
            "(?:presupuesto(?:\\s+maximo|\\s+max)?|maximo(?:\\s+de)?|max|hasta|menos\\s+de|por\\s+debajo\\s+de|no\\s+mas\\s+de|no\\s+superar(?:\\s+los)?|gastar(?:\\s+como\\s+maximo)?|budget(?:\\s+of)?|under|below|up\\s+to)\\s*(?:de\\s*)?(?:euros?\\s*)?(\\d{1,3}(?:[.,]\\d{3})+(?:[.,]\\d{1,2})?|\\d{1,7}(?:[.,]\\d{1,2})?)(?!\\s*(?:estrellas?|adultos?|ninos?|ninas?|habitaciones?|personas?|dias?|noches?|anos?|stars?|adults?|rooms?|people|days?|nights?))",
            RegexOption.IGNORE_CASE,
        )
        return regex.find(soft)?.groupValues?.get(1)?.let(::parseAmount)
    }

    private fun maximumBudgetWithCurrency(soft: String): Double? {
        val regex = Regex("(?:€|\\$|£)\\s*(\\d{1,3}(?:[.,]\\d{3})+(?:[.,]\\d{1,2})?|\\d{1,7}(?:[.,]\\d{1,2})?)")
        return regex.find(soft)?.groupValues?.get(1)?.let(::parseAmount)
    }

    private fun parseAmount(raw: String): Double? {
        val cleaned = raw.replace(" ", "")
        if (cleaned.isBlank()) return null
        val normalized = when {
            cleaned.contains('.') && cleaned.contains(',') -> cleaned.replace(".", "").replace(',', '.')
            cleaned.count { it == ',' } == 1 && cleaned.substringAfter(',').length <= 2 -> cleaned.replace(',', '.')
            cleaned.count { it == '.' } == 1 && cleaned.substringAfter('.').length <= 2 -> cleaned
            else -> cleaned.replace(".", "").replace(",", "")
        }
        return normalized.toDoubleOrNull()?.takeIf { it >= 0 && it.isFinite() }
    }

    private fun detectCurrency(query: String, normalized: String): String {
        return when {
            query.contains('$') || "usd" in normalized || "dolar" in normalized || "dollars" in normalized -> "USD"
            query.contains('£') || "gbp" in normalized || "libra" in normalized || "pound" in normalized -> "GBP"
            else -> "EUR"
        }
    }

    private fun detectBudgetScope(normalized: String): BudgetScope {
        return when {
            listOf("por noche", "la noche", "cada noche", "nightly", "per night").any { containsTerm(normalized, it) } -> BudgetScope.PER_NIGHT
            listOf("por persona", "cada persona", "por viajero", "per person", "each person").any { containsTerm(normalized, it) } -> BudgetScope.PER_PERSON
            listOf("total", "en total", "todo el viaje", "del viaje", "total trip").any { containsTerm(normalized, it) } -> BudgetScope.TOTAL
            listOf("hotel", "hoteles", "alojamiento", "alojamientos", "dormir", "habitacion", "accommodation", "stay").any { containsTerm(normalized, it) } -> BudgetScope.ACCOMMODATION
            else -> BudgetScope.UNKNOWN
        }
    }

    private fun formatAmount(amount: Double): String {
        return if (amount % 1.0 == 0.0) amount.toInt().toString() else "%.2f".format(java.util.Locale.ROOT, amount)
    }

    private fun containsTerm(text: String, term: String): Boolean {
        val normalizedTerm = normalize(term)
        if (normalizedTerm.isBlank()) return false
        return " $text ".contains(" $normalizedTerm ")
    }
}

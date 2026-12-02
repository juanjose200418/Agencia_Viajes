package com.example.mcp

import com.example.model.Destination
import com.example.model.Hotel
import com.example.model.TravelRecommendationCriteria
import com.example.service.DestinationService
import com.example.service.FlightService
import com.example.service.HotelAmenities
import com.example.service.HotelService
import com.example.service.LocalRecommendationEngine
import org.springaicommunity.mcp.annotation.McpTool
import org.springaicommunity.mcp.annotation.McpToolParam
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.time.LocalDate
import java.util.Locale

@Component
class TravelMcpTools(
    private val destinationService: DestinationService,
    private val localRecommendationEngine: LocalRecommendationEngine,
    private val hotelService: HotelService,
    private val flightService: FlightService,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    @McpTool(
        name = "recommend_destinations",
        description = "Ranks active PostgreSQL destinations for an open natural-language request. Use it when the user has no explicit city or catalog lookup. Accepts budget bounds, preferences, exclusions and optional hotel context.",
        generateOutputSchema = false,
        annotations = McpTool.McpAnnotations(
            title = "Recommend catalog destinations",
            readOnlyHint = true,
            destructiveHint = false,
            idempotentHint = true,
            openWorldHint = false,
        ),
    )
    fun recommendDestinations(
        @McpToolParam(description = "Original travel request including budget, geography and preferences")
        query: String,
        @McpToolParam(description = "Maximum number of destinations, from 1 to 5", required = false)
        maximumResults: Int?,
        @McpToolParam(description = "Minimum catalog average cost", required = false)
        minimumAverageCost: Double?,
        @McpToolParam(description = "Maximum catalog average cost", required = false)
        maximumAverageCost: Double?,
        @McpToolParam(description = "ISO 4217 budget currency; catalog average costs are stored in EUR", required = false)
        currency: String?,
        @McpToolParam(description = "Exact trip start date in YYYY-MM-DD format", required = false)
        startDate: String?,
        @McpToolParam(description = "Exact trip end date in YYYY-MM-DD format", required = false)
        endDate: String?,
        @McpToolParam(description = "Desired destination preferences such as playa, montaña, cultura or gastronomía", required = false)
        preferences: List<String>?,
        @McpToolParam(description = "Features the destination must not contain", required = false)
        excludedPreferences: List<String>?,
        @McpToolParam(description = "Countries that must be excluded", required = false)
        excludedCountries: List<String>?,
        @McpToolParam(description = "Require explicit accessibility evidence in the catalog", required = false)
        accessibilityRequired: Boolean?,
        @McpToolParam(description = "Require explicit pet-friendly evidence in the catalog", required = false)
        travelingWithPets: Boolean?,
        @McpToolParam(description = "Explicit maximum accommodation price per night in EUR, only when the user stated it", required = false)
        accommodationBudgetPerNight: Double?,
        @McpToolParam(description = "Required hotel amenities to count compatible stays, such as Piscina, WiFi or Spa", required = false)
        hotelAmenities: List<String>?,
    ): DestinationSearchEvidence {
        logger.info("MCP tool recommend_destinations invoked")
        require(query.length <= 500) { "The query cannot exceed 500 characters" }
        require(accommodationBudgetPerNight == null || accommodationBudgetPerNight >= 0) {
            "Accommodation budget cannot be negative"
        }
        val limit = maximumResults?.coerceIn(1, 5) ?: 5
        require((startDate == null) == (endDate == null)) { "Both travel dates must be provided together" }
        val result = localRecommendationEngine.recommend(
            query,
            destinationService.getAllCatalogRecords(),
            TravelRecommendationCriteria(
                minimumAverageCost = minimumAverageCost,
                maximumAverageCost = maximumAverageCost,
                currency = currency?.trim()?.uppercase(Locale.ROOT) ?: "EUR",
                startDate = startDate?.let(LocalDate::parse),
                endDate = endDate?.let(LocalDate::parse),
                preferences = preferences.orEmpty(),
                excludedPreferences = excludedPreferences.orEmpty(),
                excludedCountries = excludedCountries.orEmpty(),
                accessibilityRequired = accessibilityRequired == true,
                travelingWithPets = travelingWithPets == true,
                maximumResults = limit,
            ),
        )
        val destinationIds = result.destinations.mapNotNull { it.id }.toSet()
        val summaries = hotelSummaries(destinationIds, accommodationBudgetPerNight, hotelAmenities)
        return DestinationSearchEvidence(
            destinations = result.destinations.take(limit).mapIndexed { index, destination ->
                destination.toEvidence(
                    rank = index + 1,
                    reason = result.reasonsByDestination[localRecommendationEngine.keyFor(destination)],
                    hotelSummary = destination.id?.let(summaries::get),
                )
            },
            explanation = result.explanation,
            detectedFilters = result.detectedFilters,
            limitations = result.limitations,
        )
    }

    @McpTool(
        name = "search_destinations",
        description = "Searches active PostgreSQL destinations by explicit text, country, location and average-cost range. Use it for a concrete catalog lookup; use recommend_destinations for open natural-language requests.",
        generateOutputSchema = false,
        annotations = McpTool.McpAnnotations(
            title = "Search destination catalog",
            readOnlyHint = true,
            destructiveHint = false,
            idempotentHint = true,
            openWorldHint = false,
        ),
    )
    fun searchDestinations(
        @McpToolParam(description = "Text found in destination name, country, location or slug", required = false)
        text: String?,
        @McpToolParam(description = "Exact country name", required = false)
        country: String?,
        @McpToolParam(description = "Exact destination location", required = false)
        location: String?,
        @McpToolParam(description = "Minimum catalog average cost", required = false)
        minimumAverageCost: Double?,
        @McpToolParam(description = "Maximum catalog average cost", required = false)
        maximumAverageCost: Double?,
        @McpToolParam(description = "Maximum number of results, from 1 to 5", required = false)
        maximumResults: Int?,
    ): DestinationSearchEvidence {
        require(minimumAverageCost == null || minimumAverageCost >= 0) { "Minimum cost cannot be negative" }
        require(maximumAverageCost == null || maximumAverageCost >= 0) { "Maximum cost cannot be negative" }
        require(minimumAverageCost == null || maximumAverageCost == null || minimumAverageCost <= maximumAverageCost) {
            "Minimum cost cannot exceed maximum cost"
        }
        val limit = maximumResults?.coerceIn(1, 5) ?: 5
        val query = listOfNotNull(text, country, location).joinToString(" ").ifBlank { "destinos" }
        val result = localRecommendationEngine.recommend(
            query,
            destinationService.getAllCatalogRecords(),
            TravelRecommendationCriteria(
                minimumAverageCost = minimumAverageCost,
                maximumAverageCost = maximumAverageCost,
                maximumResults = limit,
            ),
        )
        return DestinationSearchEvidence(
            destinations = result.destinations.mapIndexed { index, destination ->
                destination.toEvidence(index + 1, result.reasonsByDestination[localRecommendationEngine.keyFor(destination)])
            },
            explanation = result.explanation,
            detectedFilters = result.detectedFilters,
            limitations = (result.limitations + "El coste medio es orientativo y no representa una cotización para fechas concretas.").distinct(),
        )
    }

    @McpTool(
        name = "get_destination",
        description = "Gets active PostgreSQL catalog information and hotel context for one destination identifier.",
        generateOutputSchema = false,
        annotations = McpTool.McpAnnotations(
            title = "Get destination information",
            readOnlyHint = true,
            destructiveHint = false,
            idempotentHint = true,
            openWorldHint = false,
        ),
    )
    fun getDestination(
        @McpToolParam(description = "Local destination identifier") destinationId: Long,
    ): DestinationEvidence {
        val destination = activeDestination(destinationId)
        return destination.toEvidence(
            rank = 1,
            hotelSummary = hotelSummaryForDestination(destinationId, null, null),
        )
    }

    @McpTool(
        name = "compare_destinations",
        description = "Compares two to five active destinations from PostgreSQL by average cost, characteristics and hotel context.",
        generateOutputSchema = false,
        annotations = McpTool.McpAnnotations(
            title = "Compare destinations",
            readOnlyHint = true,
            destructiveHint = false,
            idempotentHint = true,
            openWorldHint = false,
        ),
    )
    fun compareDestinations(
        @McpToolParam(description = "Two to five local destination identifiers") destinationIds: List<Long>,
    ): DestinationComparison {
        val ids = destinationIds.distinct()
        require(ids.size in 2..5) { "Provide between two and five distinct destination identifiers" }
        val destinations = ids.map(::activeDestination)
        val summaries = hotelSummaries(ids.toSet(), null, null)
        val destinationsWithCost = destinations.filter { it.averageCost != null }
        val cheapest = destinationsWithCost.minByOrNull { it.averageCost!! }
        return DestinationComparison(
            destinations = destinations.mapIndexed { index, destination ->
                destination.toEvidence(index + 1, hotelSummary = destination.id?.let(summaries::get))
            },
            lowestAverageCostDestinationId = cheapest?.id ?: 0,
            hasComparableAverageCosts = destinationsWithCost.size >= 2,
            limitations = listOf(
                "La comparación usa únicamente datos del catálogo local.",
                "Los costes medios son orientativos y pueden no ser directamente comparables.",
            ),
        )
    }

    @McpTool(
        name = "search_catalog_hotels",
        description = "Ranks all active PostgreSQL catalog hotels without requiring dates or claiming availability. Uses destination, indicative price, rating, amenities, accessibility and location; returns closest alternatives when no exact match exists.",
        generateOutputSchema = false,
        annotations = McpTool.McpAnnotations(title = "Search active hotel catalog", readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false),
    )
    fun searchCatalogHotels(
        @McpToolParam(description = "Original user request used only to rank words present in PostgreSQL hotel fields", required = false) query: String?,
        @McpToolParam(description = "Local destination identifier", required = false) destinationId: Long?,
        @McpToolParam(description = "Minimum estimated nightly price in EUR", required = false) minimumPricePerNight: Double?,
        @McpToolParam(description = "Maximum estimated nightly price in EUR", required = false) maximumPricePerNight: Double?,
        @McpToolParam(description = "Minimum catalog star rating", required = false) minimumRating: Double?,
        @McpToolParam(description = "Required amenities such as Piscina, WiFi, Spa or Parking", required = false) amenities: List<String>?,
        @McpToolParam(description = "Text required in hotel location, address or description", required = false) location: String?,
        @McpToolParam(description = "Require explicit accessibility evidence", required = false) accessibilityRequired: Boolean?,
        @McpToolParam(description = "ISO 4217 currency requested by the user; catalog prices are always stored in EUR", required = false) currency: String?,
        @McpToolParam(description = "Maximum number of results from 1 to 10", required = false) maximumResults: Int?,
    ): HotelSearchEvidence {
        require(minimumPricePerNight == null || minimumPricePerNight >= 0) { "Minimum price cannot be negative" }
        require(maximumPricePerNight == null || maximumPricePerNight >= 0) { "Maximum price cannot be negative" }
        require(
            minimumPricePerNight == null || maximumPricePerNight == null || minimumPricePerNight <= maximumPricePerNight
        ) { "Minimum price cannot exceed maximum price" }
        require(minimumRating == null || minimumRating in 0.0..5.0) { "Rating must be between zero and five" }
        val requestedCurrency = currency?.trim()?.uppercase(Locale.ROOT) ?: "EUR"
        require(requestedCurrency.matches(Regex("[A-Z]{3}"))) { "Currency must use a three-letter ISO code" }

        val destination = destinationId?.let(::activeDestination)
        val activeIds = destinationService.getActiveIds()
        val requiredAmenities = HotelAmenities.requested(amenities.orEmpty())
        val ranked = hotelService.getAllCatalogRecords()
            .asSequence()
            .filter { it.destinationId?.let(activeIds::contains) == true }
            .map { hotel -> rankCatalogHotel(hotel, query, destination, minimumPricePerNight, maximumPricePerNight, minimumRating, requiredAmenities, location, accessibilityRequired == true, requestedCurrency) }
            .sortedWith(compareByDescending<CatalogHotelMatch> { it.exact }.thenByDescending { it.score }.thenBy { it.priceDeviation }.thenByDescending { it.hotel.rating ?: 0.0 }.thenBy { it.hotel.name.orEmpty() })
            .take(maximumResults?.coerceIn(1, 10) ?: 10)
            .toList()
        val hotels = ranked.map { match -> match.hotel.toEvidence(match) }
        val limitations = buildList {
            add("Los precios del catálogo son orientativos y no confirman disponibilidad.")
            if (requestedCurrency != "EUR") {
                add("Los precios del catálogo están en EUR y no se convierten a $requestedCurrency.")
            }
            if (hotels.isNotEmpty() && ranked.none { it.exact }) {
                add("No hay hoteles que cumplan todos los filtros; se muestran las alternativas activas más cercanas y sus diferencias.")
            }
        }
        return HotelSearchEvidence("POSTGRESQL_CATALOG", hotels, limitations)
    }

    @McpTool(
        name = "compare_hotels",
        description = "Compares two to five active PostgreSQL catalog hotels by indicative nightly price, rating, amenities and location.",
        generateOutputSchema = false,
        annotations = McpTool.McpAnnotations(title = "Compare active catalog hotels", readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false),
    )
    fun compareHotels(
        @McpToolParam(description = "Two to five local hotel identifiers") hotelIds: List<Long>,
    ): HotelComparison {
        val ids = hotelIds.distinct()
        require(ids.size in 2..5) { "Provide between two and five distinct hotel identifiers" }
        val activeIds = destinationService.getActiveIds()
        val hotels = ids.map { id -> hotelService.getActiveCatalogById(id) ?: throw IllegalArgumentException("Active hotel $id does not exist") }.onEach {
            require(it.destinationId == null || activeIds.contains(it.destinationId)) { "Hotel ${it.id} belongs to an inactive destination" }
        }
        return HotelComparison(
            hotels = hotels.map { hotel ->
                hotel.toEvidence(reason = catalogReason(hotel, emptySet(), null))
            },
            lowestEstimatedPriceHotelId = hotels.filter { it.pricePerNight != null }.minByOrNull { it.pricePerNight!! }?.id,
            highestRatedHotelId = hotels.filter { it.rating != null }.maxByOrNull { it.rating!! }?.id,
            limitations = listOf("Los precios registrados son orientativos y no confirman disponibilidad."),
        )
    }

    @McpTool(
        name = "list_flights",
        description = "Lists local flight references for a destination without claiming live availability or date-specific prices.",
        generateOutputSchema = false,
        annotations = McpTool.McpAnnotations(
            title = "List local flights",
            readOnlyHint = true,
            destructiveHint = false,
            idempotentHint = true,
            openWorldHint = false,
        ),
    )
    fun listFlights(
        @McpToolParam(description = "Local destination identifier") destinationId: Long,
        @McpToolParam(description = "Optional exact origin", required = false) origin: String?,
        @McpToolParam(description = "Optional maximum catalog price", required = false) maximumPrice: Double?,
        @McpToolParam(description = "Optional maximum number of stops", required = false) maximumStops: Int?,
        @McpToolParam(description = "Maximum number of flights from 1 to 10", required = false) maximumResults: Int?,
    ): FlightSearchEvidence {
        activeDestination(destinationId)
        require(maximumPrice == null || maximumPrice >= 0) { "Maximum price cannot be negative" }
        require(maximumStops == null || maximumStops >= 0) { "Maximum stops cannot be negative" }
        val flights = flightService.getAllByDestinationId(destinationId)
            .asSequence()
            .filter { it.deleted != true }
            .filter { origin.isNullOrBlank() || it.origin.equals(origin.trim(), ignoreCase = true) }
            .filter { maximumPrice == null || (it.price != null && it.price!! <= maximumPrice) }
            .filter { maximumStops == null || (it.stops != null && it.stops!! <= maximumStops) }
            .sortedWith(compareBy({ it.price == null }, { it.price }, { it.stops == null }, { it.stops }, { it.id }))
            .take(maximumResults?.coerceIn(1, 10) ?: 10)
            .map { flight ->
                FlightEvidence(
                    id = requireNotNull(flight.id),
                    flightNumber = flight.flightNumber.orEmpty(),
                    airline = flight.airline.orEmpty(),
                    origin = flight.origin.orEmpty(),
                    departure = flight.departure.orEmpty(),
                    arrival = flight.arrival.orEmpty(),
                    durationHours = flight.duration ?: 0.0,
                    hasDuration = flight.duration != null,
                    price = flight.price ?: 0.0,
                    hasPrice = flight.price != null,
                    stops = flight.stops ?: 0,
                    hasStops = flight.stops != null,
                )
            }
            .toList()
        return FlightSearchEvidence(flights)
    }

    private fun activeDestination(destinationId: Long): Destination {
        return destinationService.getAllCatalogRecords().firstOrNull { it.id == destinationId }
            ?: throw IllegalArgumentException("Active destination $destinationId does not exist")
    }

    private fun hotelSummaries(
        destinationIds: Set<Long>,
        accommodationBudgetPerNight: Double?,
        amenities: List<String>?,
    ): Map<Long, DestinationHotelSummary> {
        if (destinationIds.isEmpty()) return emptyMap()
        val requiredAmenities = HotelAmenities.requested(amenities.orEmpty())
        return hotelService.getAllCatalogRecords()
            .asSequence()
            .filter { it.destinationId in destinationIds }
            .groupBy { requireNotNull(it.destinationId) }
            .mapValues { (_, hotels) ->
                val prices = hotels.mapNotNull { it.pricePerNight }
                DestinationHotelSummary(
                    catalogHotels = hotels.size,
                    lowestNightlyPrice = prices.minOrNull(),
                    hotelsWithinBudget = accommodationBudgetPerNight?.let { budget -> prices.count { it <= budget } },
                    matchingAmenities = amenities?.takeIf { it.isNotEmpty() }?.let {
                        hotels.count { hotel -> HotelAmenities.matches(HotelAmenities.of(hotel), requiredAmenities) }
                    },
                )
            }
    }

    private fun hotelSummaryForDestination(
        destinationId: Long,
        accommodationBudgetPerNight: Double?,
        amenities: List<String>?,
    ): DestinationHotelSummary? {
        return hotelSummaries(setOf(destinationId), accommodationBudgetPerNight, amenities)[destinationId]
    }

    private fun Destination.toEvidence(
        rank: Int,
        reason: String? = null,
        hotelSummary: DestinationHotelSummary? = null,
    ): DestinationEvidence {
        val met = requirementSection(reason, "Cumple:")
        val unmet = requirementSection(reason, "No cumple o no puede verificarse:")
        return DestinationEvidence(
            id = requireNotNull(id),
            rank = rank,
            name = name.orEmpty(),
            country = country.orEmpty(),
            location = location.orEmpty(),
            description = truncate(description.orEmpty(), 320),
            pointsOfInterest = pointsOfInterest.take(6),
            averageCost = averageCost,
            relevanceScore = (100 - (rank - 1) * 10).coerceAtLeast(0),
            matchType = if (unmet.isEmpty()) "EXACT" else "ALTERNATIVE",
            metRequirements = met,
            unmetRequirements = unmet,
            reason = reason.orEmpty(),
            hotelSummary = hotelSummary,
        )
    }

    private fun Hotel.toEvidence(match: CatalogHotelMatch? = null, reason: String = ""): HotelEvidence {
        return HotelEvidence(
            id = "catalog-${id}",
            localHotelId = id,
            destinationId = destinationId,
            name = name.orEmpty(),
            location = location.orEmpty(),
            address = address,
            description = description?.let { truncate(it, 240) },
            rating = rating,
            availability = "UNKNOWN",
            pricePerNight = pricePerNight?.let(BigDecimal::valueOf),
            currency = "EUR",
            provider = "LOCAL_CATALOG",
            live = false,
            verifiedForRequestedDates = false,
            verified = verified == true,
            dataSource = dataSource?.takeIf { it.isNotBlank() } ?: "LOCAL_CATALOG",
            amenities = HotelAmenities.of(this),
            relevanceScore = match?.score ?: 0,
            matchType = if (match?.exact != false) "EXACT" else "ALTERNATIVE",
            metRequirements = match?.metRequirements.orEmpty(),
            unmetRequirements = match?.unmetRequirements.orEmpty(),
            reason = match?.reason ?: reason,
        )
    }

    private fun rankCatalogHotel(
        hotel: Hotel,
        query: String?,
        destination: Destination?,
        minimumPricePerNight: Double?,
        maximumPricePerNight: Double?,
        minimumRating: Double?,
        requiredAmenities: Set<String>,
        location: String?,
        accessibilityRequired: Boolean,
        requestedCurrency: String,
    ): CatalogHotelMatch {
        val met = mutableListOf<String>()
        val unmet = mutableListOf<String>()
        var score = ((hotel.rating ?: 0.0) * 2).toInt()

        val hotelText = HotelAmenities.normalize(
            listOfNotNull(
                hotel.name,
                hotel.location,
                hotel.address,
                hotel.description,
                hotel.specialPackages,
                hotel.recreationalActivities,
            ).joinToString(" ")
        )
        val matchedPreferenceWords = HotelAmenities.normalize(query)
            .split(' ')
            .filter { it.length >= 4 && it !in HOTEL_QUERY_STOP_WORDS }
            .distinct()
            .filter { word -> " $hotelText ".contains(" $word ") }
            .take(3)
        if (matchedPreferenceWords.isNotEmpty()) {
            score += matchedPreferenceWords.size * 5
            met += "preferencias descritas: ${matchedPreferenceWords.joinToString(", ")}"
        }

        if (destination != null) {
            if (hotel.destinationId == destination.id) {
                score += 40
                met += "destino ${destination.name}"
            } else {
                unmet += "está fuera del destino ${destination.name}"
            }
        }

        location?.trim()?.takeIf(String::isNotBlank)?.let { requestedLocation ->
            val locationMatches = listOf(hotel.location, hotel.address, hotel.description)
                .any { value -> value?.contains(requestedLocation, ignoreCase = true) == true }
            if (locationMatches) {
                score += 20
                met += "ubicación $requestedLocation"
            } else {
                unmet += "la ubicación no coincide con $requestedLocation"
            }
        }

        val price = hotel.pricePerNight
        if ((minimumPricePerNight != null || maximumPricePerNight != null) && requestedCurrency != "EUR") {
            unmet += "el presupuesto en $requestedCurrency no puede compararse sin conversión con el precio en EUR"
        } else {
            minimumPricePerNight?.let { minimum ->
                if (price != null && price >= minimum) {
                    score += 10
                    met += "precio mínimo solicitado"
                } else {
                    unmet += if (price == null) "precio por noche no disponible" else "precio ${formatAmount(price)} EUR inferior al mínimo ${formatAmount(minimum)} EUR"
                }
            }
            maximumPricePerNight?.let { maximum ->
                if (price != null && price <= maximum) {
                    score += 20
                    met += "presupuesto máximo de ${formatAmount(maximum)} EUR/noche"
                } else {
                    unmet += if (price == null) "precio por noche no disponible" else "precio ${formatAmount(price)} EUR superior al máximo ${formatAmount(maximum)} EUR"
                }
            }
        }

        minimumRating?.let { minimum ->
            if (hotel.rating != null && hotel.rating!! >= minimum) {
                score += 15
                met += "valoración mínima $minimum/5"
            } else {
                unmet += if (hotel.rating == null) "valoración no disponible" else "valoración ${formatAmount(hotel.rating!!)} inferior a $minimum/5"
            }
        }

        val hotelAmenities = HotelAmenities.of(hotel)
        requiredAmenities.forEach { amenity ->
            if (HotelAmenities.matches(hotelAmenities, setOf(amenity))) {
                score += 10
                met += "servicio $amenity"
            } else {
                unmet += "sin evidencia del servicio $amenity"
            }
        }
        if (accessibilityRequired && HotelAmenities.ACCESSIBILITY !in hotelAmenities) {
            unmet += "sin evidencia explícita de accesibilidad"
        } else if (accessibilityRequired) {
            score += 20
            met += "accesibilidad declarada"
        }

        val distinctMet = met.distinct()
        val distinctUnmet = unmet.distinct()
        val reason = buildString {
            if (distinctMet.isNotEmpty()) append("Cumple: ${distinctMet.joinToString(", ")}.")
            else append("Es un alojamiento activo existente en el catálogo.")
            if (distinctUnmet.isNotEmpty()) append(" No cumple o no puede verificarse: ${distinctUnmet.joinToString(", ")}.")
        }
        val priceDeviation = when {
            price == null -> Double.MAX_VALUE
            requestedCurrency != "EUR" -> 0.0
            maximumPricePerNight != null && price > maximumPricePerNight -> price - maximumPricePerNight
            minimumPricePerNight != null && price < minimumPricePerNight -> minimumPricePerNight - price
            else -> 0.0
        }
        return CatalogHotelMatch(hotel, score, distinctUnmet.isEmpty(), priceDeviation, distinctMet, distinctUnmet, reason)
    }

    private fun requirementSection(reason: String?, prefix: String): List<String> {
        val text = reason.orEmpty().substringAfter(prefix, "").substringBefore(". No cumple").substringBefore('.').trim()
        return text.takeIf(String::isNotBlank)?.split(',')?.map(String::trim)?.filter(String::isNotBlank).orEmpty()
    }

    private fun catalogReason(hotel: Hotel, requiredAmenities: Set<String>, maximumPricePerNight: Double?): String {
        val parts = mutableListOf("Alojamiento activo del catálogo")
        hotel.location?.takeIf { it.isNotBlank() }?.let { parts += "en $it" }
        hotel.pricePerNight?.let { parts += "precio orientativo ${formatAmount(it)} EUR/noche" }
        hotel.rating?.let { parts += "valoración ${formatAmount(it)}/5" }
        val hotelAmenities = HotelAmenities.of(hotel)
        if (requiredAmenities.isNotEmpty()) {
            val matched = hotelAmenities.filter { HotelAmenities.matches(listOf(it), requiredAmenities) }
            if (matched.isNotEmpty()) parts += "incluye ${matched.joinToString(", ")}"
        } else if (hotelAmenities.isNotEmpty()) {
            parts += "servicios ${hotelAmenities.take(4).joinToString(", ")}"
        }
        val nightlyPrice = hotel.pricePerNight
        if (maximumPricePerNight != null && nightlyPrice != null && nightlyPrice <= maximumPricePerNight) {
            parts += "dentro del presupuesto por noche"
        }
        return parts.joinToString("; ") + "."
    }

    private fun truncate(value: String, maximumLength: Int): String {
        return if (value.length <= maximumLength) value else value.take(maximumLength - 3).trimEnd() + "..."
    }

    private fun formatAmount(value: Double): String {
        return if (value % 1.0 == 0.0) value.toInt().toString() else "%.2f".format(Locale.ROOT, value)
    }

    private data class CatalogHotelMatch(
        val hotel: Hotel,
        val score: Int,
        val exact: Boolean,
        val priceDeviation: Double,
        val metRequirements: List<String>,
        val unmetRequirements: List<String>,
        val reason: String,
    )

    private companion object {
        val HOTEL_QUERY_STOP_WORDS = setOf(
            "hotel", "hoteles", "alojamiento", "alojamientos", "quiero", "busco", "para", "menos",
            "desde", "hasta", "euros", "noche", "noches", "destino", "viaje", "viajar",
        )
    }
}

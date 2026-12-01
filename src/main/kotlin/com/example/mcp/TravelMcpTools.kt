package com.example.mcp

import com.example.model.Destination
import com.example.model.TravelRecommendationCriteria
import com.example.model.hotel.HotelSearchRequest
import com.example.service.DestinationService
import com.example.service.FlightService
import com.example.service.LocalRecommendationEngine
import com.example.service.HotelService
import com.example.service.hotel.HotelSearchService
import org.springaicommunity.mcp.annotation.McpTool
import org.springaicommunity.mcp.annotation.McpToolParam
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.util.Locale

@Component
class TravelMcpTools(
    private val destinationService: DestinationService,
    private val localRecommendationEngine: LocalRecommendationEngine,
    private val hotelSearchService: HotelSearchService,
    private val hotelService: HotelService,
    private val flightService: FlightService,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    @McpTool(
        name = "recommend_destinations",
        description = "Recommends destinations from the verified local catalog for a natural-language travel request.",
        generateOutputSchema = true,
        annotations = McpTool.McpAnnotations(
            title = "Recommend verified destinations",
            readOnlyHint = true,
            destructiveHint = false,
            idempotentHint = true,
            openWorldHint = false,
        ),
    )
    fun recommendDestinations(
        @McpToolParam(description = "Travel request including budget, geography and preferences")
        query: String,
        @McpToolParam(description = "Maximum number of destinations, from 1 to 5", required = false)
        maximumResults: Int?,
        @McpToolParam(description = "Minimum verified catalog average cost", required = false)
        minimumAverageCost: Double?,
        @McpToolParam(description = "Maximum verified catalog average cost", required = false)
        maximumAverageCost: Double?,
        @McpToolParam(description = "ISO 4217 budget currency; catalog average costs are stored in EUR", required = false)
        currency: String?,
        @McpToolParam(description = "Exact trip start date in YYYY-MM-DD format", required = false)
        startDate: String?,
        @McpToolParam(description = "Exact trip end date in YYYY-MM-DD format", required = false)
        endDate: String?,
        @McpToolParam(description = "Desired destination preferences", required = false)
        preferences: List<String>?,
        @McpToolParam(description = "Features the destination must not contain", required = false)
        excludedPreferences: List<String>?,
        @McpToolParam(description = "Countries that must be excluded", required = false)
        excludedCountries: List<String>?,
        @McpToolParam(description = "Require explicit accessibility evidence in the catalog", required = false)
        accessibilityRequired: Boolean?,
        @McpToolParam(description = "Require explicit pet-friendly evidence in the catalog", required = false)
        travelingWithPets: Boolean?,
    ): DestinationSearchEvidence {
        logger.info("MCP tool recommend_destinations invoked")
        require(query.length <= 500) { "The query cannot exceed 500 characters" }
        val limit = maximumResults?.coerceIn(1, 5) ?: 5
        require((startDate == null) == (endDate == null)) { "Both travel dates must be provided together" }
        val result = localRecommendationEngine.recommend(
            query,
            destinationService.getAll(),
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
        return DestinationSearchEvidence(
            destinations = result.destinations.take(limit).mapIndexed { index, destination ->
                destination.toEvidence(index + 1, result.reasonsByDestination[localRecommendationEngine.keyFor(destination)])
            },
            explanation = result.explanation,
            detectedFilters = result.detectedFilters,
            limitations = result.limitations,
        )
    }

    @McpTool(
        name = "search_destinations",
        description = "Searches verified destinations by text, country and average-cost range.",
        generateOutputSchema = true,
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
        @McpToolParam(description = "Minimum catalog average cost", required = false)
        minimumAverageCost: Double?,
        @McpToolParam(description = "Maximum catalog average cost", required = false)
        maximumAverageCost: Double?,
        @McpToolParam(description = "Maximum number of results, from 1 to 10", required = false)
        maximumResults: Int?,
    ): DestinationSearchEvidence {
        require(minimumAverageCost == null || minimumAverageCost >= 0) { "Minimum cost cannot be negative" }
        require(maximumAverageCost == null || maximumAverageCost >= 0) { "Maximum cost cannot be negative" }
        require(minimumAverageCost == null || maximumAverageCost == null || minimumAverageCost <= maximumAverageCost) {
            "Minimum cost cannot exceed maximum cost"
        }
        val limit = maximumResults?.coerceIn(1, 10) ?: 5
        val destinations = destinationService.getPage(
            page = 0,
            size = limit,
            search = text,
            country = country,
            minAverageCost = minimumAverageCost,
            maxAverageCost = maximumAverageCost,
            sortBy = "COST_ASC",
        ).content
        return DestinationSearchEvidence(
            destinations = destinations.mapIndexed { index, destination -> destination.toEvidence(index + 1) },
            explanation = "Resultados obtenidos exclusivamente del catálogo local verificado.",
            limitations = listOf("El coste medio es orientativo y no representa una cotización para fechas concretas."),
        )
    }

    @McpTool(
        name = "get_destination",
        description = "Gets verified catalog information for one destination identifier.",
        generateOutputSchema = true,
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
        return activeDestination(destinationId).toEvidence(1)
    }

    @McpTool(
        name = "compare_destinations",
        description = "Compares two to five verified destinations from the local catalog.",
        generateOutputSchema = true,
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
        val destinationsWithCost = destinations.filter { it.averageCost != null }
        val cheapest = destinationsWithCost.minByOrNull { it.averageCost!! }
        return DestinationComparison(
            destinations = destinations.mapIndexed { index, destination -> destination.toEvidence(index + 1) },
            lowestAverageCostDestinationId = cheapest?.id ?: 0,
            hasComparableAverageCosts = destinationsWithCost.size >= 2,
            limitations = listOf(
                "La comparación usa únicamente datos del catálogo local.",
                "Los costes medios son orientativos y pueden no ser directamente comparables.",
            ),
        )
    }

    @McpTool(
        name = "search_hotels",
        description = "Searches configured hotel sources for a destination, dates and travelers.",
        generateOutputSchema = true,
        annotations = McpTool.McpAnnotations(
            title = "Search hotels",
            readOnlyHint = true,
            destructiveHint = false,
            idempotentHint = true,
            openWorldHint = true,
        ),
    )
    fun searchHotels(
        @McpToolParam(description = "Local destination identifier") destinationId: Long,
        @McpToolParam(description = "Check-in date in ISO-8601 format YYYY-MM-DD") checkIn: String,
        @McpToolParam(description = "Check-out date in ISO-8601 format YYYY-MM-DD") checkOut: String,
        @McpToolParam(description = "Number of adults, defaults to 2", required = false) adults: Int?,
        @McpToolParam(description = "Ages of children", required = false) childrenAges: List<Int>?,
        @McpToolParam(description = "Number of rooms, defaults to 1", required = false) rooms: Int?,
        @McpToolParam(description = "ISO 4217 currency code, defaults to EUR", required = false) currency: String?,
    ): HotelSearchEvidence {
        val result = hotelSearchService.search(
            HotelSearchRequest(
                destinationId = destinationId,
                checkIn = LocalDate.parse(checkIn),
                checkOut = LocalDate.parse(checkOut),
                adults = adults ?: 2,
                childrenAges = childrenAges.orEmpty(),
                rooms = rooms ?: 1,
                currency = currency ?: "EUR",
            )
        )
        return HotelSearchEvidence(
            mode = result.mode.name,
            hotels = result.hotels.take(10).map { hotel ->
                val offer = hotel.offers
                    .sortedWith(
                        compareByDescending<com.example.model.hotel.HotelOffer> { it.live && it.available == true }
                            .thenByDescending { it.available == true }
                            .thenBy { it.totalPrice?.amount ?: java.math.BigDecimal.valueOf(Long.MAX_VALUE) }
                    )
                    .firstOrNull()
                HotelEvidence(
                    id = hotel.id,
                    localHotelId = hotel.localHotelId,
                    name = hotel.name,
                    location = hotel.location.orEmpty(),
                    rating = hotel.rating ?: 0.0,
                    hasRating = hotel.rating != null,
                    availability = offer?.available?.toString()?.uppercase() ?: "UNKNOWN",
                    totalPrice = offer?.totalPrice?.amount ?: java.math.BigDecimal.ZERO,
                    hasTotalPrice = offer?.totalPrice != null,
                    currency = offer?.totalPrice?.currency.orEmpty(),
                    provider = offer?.provider.orEmpty(),
                    live = offer?.live == true,
                    verifiedForRequestedDates = offer?.live == true && offer.available != null,
                    amenities = hotel.amenities,
                )
            },
            limitations = result.limitations + result.unavailableProviders.map { "Proveedor no disponible: $it" },
        )
    }

    @McpTool(
        name = "search_catalog_hotels",
        description = "Searches verified catalog hotels without claiming date-specific availability. Filters by destination, estimated nightly price, rating, amenities and location.",
        generateOutputSchema = true,
        annotations = McpTool.McpAnnotations(title = "Search verified hotel catalog", readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false),
    )
    fun searchCatalogHotels(
        @McpToolParam(description = "Local destination identifier", required = false) destinationId: Long?,
        @McpToolParam(description = "Maximum estimated nightly price in EUR", required = false) maximumPricePerNight: Double?,
        @McpToolParam(description = "Minimum catalog star rating", required = false) minimumRating: Double?,
        @McpToolParam(description = "Required amenities such as Piscina, WiFi, Spa or Parking", required = false) amenities: List<String>?,
        @McpToolParam(description = "Text required in hotel location, address or description", required = false) location: String?,
        @McpToolParam(description = "Maximum number of results from 1 to 10", required = false) maximumResults: Int?,
    ): HotelSearchEvidence {
        require(maximumPricePerNight == null || maximumPricePerNight >= 0) { "Maximum price cannot be negative" }
        require(minimumRating == null || minimumRating in 0.0..5.0) { "Rating must be between zero and five" }
        destinationId?.let(::activeDestination)
        val requiredAmenities = amenities.orEmpty().map { it.trim().lowercase() }.toSet()
        val hotels = (destinationId?.let(hotelService::getAllByDestinationId) ?: hotelService.getAll())
            .asSequence()
            .filter { it.verified == true }
            .filter { maximumPricePerNight == null || (it.pricePerNight != null && it.pricePerNight!! <= maximumPricePerNight) }
            .filter { minimumRating == null || (it.rating != null && it.rating!! >= minimumRating) }
            .filter { requiredAmenities.all(it.amenityNames().map(String::lowercase)::contains) }
            .filter { location.isNullOrBlank() || listOf(it.location, it.address, it.description).any { value -> value?.contains(location, true) == true } }
            .sortedWith(compareBy({ it.pricePerNight == null }, { it.pricePerNight }, { -(it.rating ?: 0.0) }))
            .take(maximumResults?.coerceIn(1, 10) ?: 10)
            .map { hotel ->
                HotelEvidence(
                    id = "catalog-${hotel.id}", localHotelId = hotel.id, name = hotel.name.orEmpty(), location = hotel.location.orEmpty(),
                    rating = hotel.rating ?: 0.0, hasRating = hotel.rating != null, availability = "UNKNOWN",
                    totalPrice = hotel.pricePerNight?.let(java.math.BigDecimal::valueOf) ?: java.math.BigDecimal.ZERO,
                    hasTotalPrice = hotel.pricePerNight != null, currency = "EUR", provider = "LOCAL_CATALOG", live = false,
                    verifiedForRequestedDates = false, amenities = hotel.amenityNames(),
                    reason = "Coincide con los filtros verificables del catálogo local; el precio por noche es estimado.",
                )
            }.toList()
        return HotelSearchEvidence("VERIFIED_CATALOG", hotels, listOf("Solo se incluyen alojamientos marcados como verificados; la disponibilidad requiere una consulta con fechas."))
    }

    @McpTool(
        name = "compare_hotels",
        description = "Compares two to five verified local catalog hotels by estimated nightly price, rating, amenities and location.",
        generateOutputSchema = true,
        annotations = McpTool.McpAnnotations(title = "Compare verified hotels", readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false),
    )
    fun compareHotels(
        @McpToolParam(description = "Two to five local hotel identifiers") hotelIds: List<Long>,
    ): HotelComparison {
        val ids = hotelIds.distinct()
        require(ids.size in 2..5) { "Provide between two and five distinct hotel identifiers" }
        val hotels = ids.map(hotelService::getById).onEach { require(it.verified == true) { "Hotel ${it.id} is not verified" } }
        val evidence = hotels.map { hotel ->
            HotelEvidence(
                id = "catalog-${hotel.id}", localHotelId = hotel.id, name = hotel.name.orEmpty(), location = hotel.location.orEmpty(),
                rating = hotel.rating ?: 0.0, hasRating = hotel.rating != null, availability = "UNKNOWN",
                totalPrice = hotel.pricePerNight?.let(java.math.BigDecimal::valueOf) ?: java.math.BigDecimal.ZERO,
                hasTotalPrice = hotel.pricePerNight != null, currency = "EUR", provider = "LOCAL_CATALOG", live = false,
                verifiedForRequestedDates = false, amenities = hotel.amenityNames(),
            )
        }
        return HotelComparison(
            hotels = evidence,
            lowestEstimatedPriceHotelId = hotels.filter { it.pricePerNight != null }.minByOrNull { it.pricePerNight!! }?.id,
            highestRatedHotelId = hotels.filter { it.rating != null }.maxByOrNull { it.rating!! }?.id,
            limitations = listOf("Los precios son estimados y la comparación no confirma disponibilidad para fechas concretas."),
        )
    }

    @McpTool(
        name = "list_flights",
        description = "Lists local flight references for a destination without claiming live availability.",
        generateOutputSchema = true,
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
            .take(10)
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
        return destinationService.getAll().firstOrNull { it.id == destinationId }
            ?: throw IllegalArgumentException("Active destination $destinationId does not exist")
    }

    private fun Destination.toEvidence(rank: Int, reason: String? = null): DestinationEvidence {
        return DestinationEvidence(
            id = requireNotNull(id),
            rank = rank,
            source = "LOCAL_CATALOG",
            name = name.orEmpty(),
            country = country.orEmpty(),
            location = location.orEmpty(),
            description = description.orEmpty(),
            pointsOfInterest = pointsOfInterest,
            averageCost = averageCost ?: 0.0,
            hasAverageCost = averageCost != null,
            reason = reason.orEmpty(),
        )
    }

    private fun com.example.model.Hotel.amenityNames(): List<String> = buildList {
        if (freeWifi == true) add("WiFi"); if (breakfastIncluded == true) add("Desayuno"); if (pool == true) add("Piscina")
        if (parking == true) add("Parking"); if (gym == true) add("Gimnasio"); if (spa == true) add("Spa"); if (restaurant == true) add("Restaurante")
    }
}

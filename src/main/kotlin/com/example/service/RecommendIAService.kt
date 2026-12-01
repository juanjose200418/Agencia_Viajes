package com.example.service

import com.example.model.Destination
import com.example.model.RecommendationMode
import com.example.model.RecommendationSearchResponse
import com.example.model.SearchIntent
import com.example.model.TravelComparison
import com.example.model.hotel.HotelOffer
import com.example.model.hotel.HotelSearchItem
import com.example.model.hotel.HotelSearchMode
import com.example.model.hotel.Money
import com.example.repository.DestinationRepository
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import java.time.Duration
import java.time.Instant
import java.math.BigDecimal
import java.util.concurrent.ConcurrentHashMap

@Service
class RecommendationService(
    private val destinationRepository: DestinationRepository,
    private val localRecommendationEngine: LocalRecommendationEngine,
    private val hotelService: HotelService? = null,
    private val travelAgent: TravelAgent? = null,
    @Value("\${spring.ai.openai.api-key:}") private val openAiApiKey: String = "",
    @Value("\${recommendations.ai-enabled:true}") private val aiEnabled: Boolean = true,
) {
    private val responseCache = ConcurrentHashMap<String, Pair<RecommendationSearchResponse, Instant>>()
    private val cacheDuration = Duration.ofMinutes(5)
    private val maximumCacheEntries = 200

    @Volatile
    private var destinationsCache: Pair<List<Destination>, Instant>? = null

    fun getDestinationRecommendations(userQuery: String): String {
        val response = searchDestinations(userQuery)
        val names = response.destinations.mapNotNull { it.name }
        return if (names.isEmpty()) response.explanation else "${response.explanation} ${names.joinToString(prefix = "Destinos: ", postfix = ".")}"
    }

    fun searchDestinations(userQuery: String): RecommendationSearchResponse {
        require(userQuery.isNotBlank()) { "Escribe una consulta para utilizar la búsqueda con IA" }
        require(userQuery.length <= 500) { "La búsqueda no puede superar 500 caracteres" }
        if (!aiEnabled) throw com.example.shared.exception.AiSearchUnavailableException("AI_DISABLED")
        if (openAiApiKey.isBlank() || openAiApiKey == "not-configured") {
            throw com.example.shared.exception.AiSearchUnavailableException("OPENAI_NOT_CONFIGURED")
        }
        val normalizedQuery = userQuery.trim().lowercase()
        val cacheKey = "ai-search:$normalizedQuery"
        responseCache[cacheKey]?.let { (cached, timestamp) ->
            if (Instant.now().isBefore(timestamp.plus(cacheDuration))) return cached
            responseCache.remove(cacheKey)
        }

        val destinations = getActiveDestinations()
        val selection = (travelAgent ?: throw com.example.shared.exception.AiSearchUnavailableException("AI_AGENT_UNAVAILABLE"))
            .selectDestinations(userQuery)
        val intent = runCatching { SearchIntent.valueOf(selection.intent) }
            .getOrElse { throw com.example.shared.exception.AiSearchUnavailableException("INVALID_AI_RESPONSE", it) }
        val byDestinationId = destinations.mapNotNull { destination -> destination.id?.let { it to destination } }.toMap()
        val selectedDestinations = selection.destinationIds.mapNotNull(byDestinationId::get).distinctBy { it.id }.take(5)
        val verifiedHotels = hotelService?.getAll().orEmpty().filter { it.verified == true }
        val byHotelId = verifiedHotels.mapNotNull { hotel -> hotel.id?.let { it to hotel } }.toMap()
        val selectedHotels = selection.hotelIds.mapNotNull(byHotelId::get).distinctBy { it.id }.take(10).map(::toSearchItem)

        if (intent in setOf(SearchIntent.DESTINATIONS, SearchIntent.MIXED) && selectedDestinations.isEmpty()) {
            throw com.example.shared.exception.AiSearchUnavailableException("AI_RETURNED_NO_VERIFIED_DESTINATIONS")
        }
        val hotelRequested = intent in setOf(SearchIntent.HOTELS, SearchIntent.MIXED) || (intent == SearchIntent.COMPARISON && selection.hotelIds.isNotEmpty())
        val limitations = buildList {
            if (hotelRequested && selectedHotels.isEmpty()) add("No hay alojamientos verificados disponibles para esta consulta. No se muestran los registros sin procedencia comprobable del catálogo.")
            if (selectedHotels.isNotEmpty()) add("La información procede de registros verificados de PostgreSQL, pero precio y disponibilidad solo se confirman mediante una oferta live para fechas concretas.")
        }
        val comparison = if (intent == SearchIntent.COMPARISON) TravelComparison(
            type = if (selectedHotels.isNotEmpty()) "HOTELS" else "DESTINATIONS",
            summary = selection.explanation,
            itemIds = if (selectedHotels.isNotEmpty()) selectedHotels.map { it.id } else selectedDestinations.mapNotNull { it.id?.toString() },
        ) else null
        val response = RecommendationSearchResponse(
            destinations = selectedDestinations,
            hotels = selectedHotels,
            explanation = selection.explanation.ifBlank { "La búsqueda fue evaluada por OpenAI utilizando exclusivamente evidencia obtenida mediante MCP." },
            mode = RecommendationMode.AI,
            intent = intent,
            detectedFilters = selection.detectedFilters,
            reasonsByDestination = selectedDestinations.associate { localRecommendationEngine.keyFor(it) to selection.explanation },
            reasonsByHotel = selectedHotels.associate { it.id to selection.explanation },
            comparison = comparison,
            limitations = limitations,
        )
        cache(cacheKey, response)
        return response
    }

    private fun toSearchItem(hotel: com.example.model.Hotel): HotelSearchItem {
        val amenities = buildList {
            if (hotel.freeWifi == true) add("WiFi"); if (hotel.breakfastIncluded == true) add("Desayuno"); if (hotel.pool == true) add("Piscina")
            if (hotel.parking == true) add("Parking"); if (hotel.gym == true) add("Gimnasio"); if (hotel.spa == true) add("Spa"); if (hotel.restaurant == true) add("Restaurante")
        }
        return HotelSearchItem(
            id = "catalog-${hotel.id}", localHotelId = hotel.id, name = hotel.name.orEmpty(), location = hotel.location,
            address = hotel.address, description = hotel.description, rating = hotel.rating,
            photos = listOfNotNull(hotel.imageUrl?.takeIf(String::isNotBlank)), amenities = amenities,
            offers = emptyList(),
            destinationId = hotel.destinationId,
        )
    }

    private fun cache(key: String, response: RecommendationSearchResponse) {
        val now = Instant.now()
        if (responseCache.size >= maximumCacheEntries) {
            responseCache.entries.removeIf { (_, value) -> now.isAfter(value.second.plus(cacheDuration)) }
            if (responseCache.size >= maximumCacheEntries) {
                responseCache.entries.minByOrNull { it.value.second }?.let { responseCache.remove(it.key) }
            }
        }
        responseCache[key] = response to now
    }

    private fun getActiveDestinations(): List<Destination> {
        destinationsCache?.let { (cached, timestamp) ->
            if (Instant.now().isBefore(timestamp.plus(cacheDuration))) return cached
        }
        val fresh = destinationRepository.findAllByDeleted(false)
        destinationsCache = fresh to Instant.now()
        return fresh
    }
}

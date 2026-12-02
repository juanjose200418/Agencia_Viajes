package com.example.service

import com.example.model.Destination
import com.example.model.Hotel
import com.example.model.RecommendationMode
import com.example.model.RecommendationSearchResponse
import com.example.model.SearchIntent
import com.example.model.TravelComparison
import com.example.model.hotel.HotelSearchItem
import com.example.repository.DestinationRepository
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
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
    private val responseCache = ConcurrentHashMap<String, CacheEntry>()
    private val inFlightSearches = ConcurrentHashMap<String, CompletableFuture<RecommendationSearchResponse>>()
    private val cacheDuration = Duration.ofMinutes(10)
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
        val cacheKey = "ai-search:${userQuery.trim().lowercase().replace(Regex("\\s+"), " ")}"
        cachedResponse(cacheKey)?.let { return it }

        val future = CompletableFuture<RecommendationSearchResponse>()
        val existing = inFlightSearches.putIfAbsent(cacheKey, future)
        if (existing != null) {
            return try {
                existing.join()
            } catch (exception: CompletionException) {
                throw exception.cause ?: exception
            }
        }
        return try {
            val response = performSearch(userQuery)
            cache(cacheKey, response)
            future.complete(response)
            response
        } catch (throwable: Throwable) {
            future.completeExceptionally(throwable)
            throw throwable
        } finally {
            inFlightSearches.remove(cacheKey, future)
        }
    }

    private fun performSearch(userQuery: String): RecommendationSearchResponse {
        val destinations = getActiveDestinations()
        val activeDestinationIds = destinations.mapNotNull { it.id }.toSet()
        val outcome = (travelAgent ?: throw com.example.shared.exception.AiSearchUnavailableException("AI_AGENT_UNAVAILABLE"))
            .planTrip(userQuery)
        val selection = outcome.selection
        val intent = runCatching { SearchIntent.valueOf(selection.intent) }
            .getOrElse { throw com.example.shared.exception.AiSearchUnavailableException("INVALID_AI_RESPONSE", it) }
        val byDestinationId = destinations.mapNotNull { destination -> destination.id?.let { it to destination } }.toMap()
        val selectedDestinations = selection.destinationIds.mapNotNull(byDestinationId::get).distinctBy { it.id }.take(5)

        val selectedLocalHotelEntities = selection.hotelIds
            .distinct()
            .take(10)
            .mapNotNull { id -> runCatching { hotelService?.getActiveCatalogById(id) }.getOrNull() }
            .filter { it.deleted != true }
            .filter { it.destinationId == null || activeDestinationIds.contains(it.destinationId) }
        val selectedHotels = selectedLocalHotelEntities
            .map(::toSearchItem)
            .distinctBy { it.id }
            .take(10)

        if (intent in setOf(SearchIntent.DESTINATIONS, SearchIntent.MIXED) && selectedDestinations.isEmpty()) {
            throw com.example.shared.exception.AiSearchUnavailableException("AI_RETURNED_NO_VERIFIED_DESTINATIONS")
        }
        val hotelRequested = intent in setOf(SearchIntent.HOTELS, SearchIntent.MIXED) ||
            (intent == SearchIntent.COMPARISON && (selection.hotelIds.isNotEmpty()))
        val limitations = buildList {
            addAll(outcome.limitations)

            if (hotelRequested && selectedHotels.isEmpty()) {
                add("No hay alojamientos activos en el catálogo para esta consulta.")
            }
        }.distinct()
        val comparison = if (intent == SearchIntent.COMPARISON) TravelComparison(
            type = if (selectedHotels.isNotEmpty()) "HOTELS" else "DESTINATIONS",
            summary = selection.explanation,
            itemIds = if (selectedHotels.isNotEmpty()) selectedHotels.map { it.id } else selectedDestinations.mapNotNull { it.id?.toString() },
        ) else null
        val reasonsByDestination = selectedDestinations.associate { destination ->
            val key = localRecommendationEngine.keyFor(destination)
            key to (destination.id?.let(outcome.reasonsByDestination::get)
                ?: localRecommendationEngine.explain(destination, userQuery, destinations)
                    .ifBlank { selection.explanation })
        }
        val reasonsByHotel = buildMap {
            selectedLocalHotelEntities.forEach { hotel ->
                put(
                    "catalog-${hotel.id}",
                    hotel.id?.let(outcome.reasonsByHotel::get)
                        ?: localHotelReason(hotel, userQuery),
                )
            }
        }
        return RecommendationSearchResponse(
            destinations = selectedDestinations,
            hotels = selectedHotels,
            explanation = selection.explanation.ifBlank { "La búsqueda fue evaluada por OpenAI utilizando exclusivamente evidencia obtenida mediante MCP." },
            mode = RecommendationMode.AI,
            intent = intent,
            detectedFilters = selection.detectedFilters,
            reasonsByDestination = reasonsByDestination,
            reasonsByHotel = reasonsByHotel,
            comparison = comparison,
            limitations = limitations,
        )
    }

    private fun toSearchItem(hotel: Hotel): HotelSearchItem {
        return HotelSearchItem(
            id = "catalog-${hotel.id}",
            localHotelId = hotel.id,
            name = hotel.name.orEmpty(),
            location = hotel.location,
            address = hotel.address,
            description = hotel.description,
            rating = hotel.rating,
            photos = listOfNotNull(hotel.imageUrl?.takeIf(String::isNotBlank)),
            amenities = HotelAmenities.of(hotel),
            offers = emptyList(),
            destinationId = hotel.destinationId,
        )
    }

    private fun localHotelReason(hotel: Hotel, query: String): String {
        val parts = mutableListOf("Alojamiento activo del catálogo")
        hotel.location?.takeIf { it.isNotBlank() }?.let { parts += "en $it" }
        hotel.pricePerNight?.let { parts += "precio orientativo ${formatAmount(it)} EUR/noche" }
        hotel.rating?.let { parts += "valoración ${formatAmount(it)}/5" }
        val amenities = HotelAmenities.of(hotel)
        val matched = amenities.filter { amenity -> HotelAmenities.mentions(query, amenity) }
        when {
            matched.isNotEmpty() -> parts += "incluye ${matched.joinToString(", ")} solicitados"
            amenities.isNotEmpty() -> parts += "servicios ${amenities.take(4).joinToString(", ")}"
        }
        return parts.joinToString("; ") + "."
    }

    private fun cache(key: String, response: RecommendationSearchResponse) {
        val now = Instant.now()
        if (responseCache.size >= maximumCacheEntries) {
            responseCache.entries.removeIf { (_, value) -> now.isAfter(value.expiresAt) }
            if (responseCache.size >= maximumCacheEntries) {
                responseCache.entries.minByOrNull { it.value.expiresAt }?.let { responseCache.remove(it.key) }
            }
        }
        responseCache[key] = CacheEntry(response, now.plus(cacheDuration))
    }

    private fun cachedResponse(key: String): RecommendationSearchResponse? {
        val entry = responseCache[key] ?: return null
        if (Instant.now().isAfter(entry.expiresAt)) {
            responseCache.remove(key)
            return null
        }
        return entry.response
    }

    private fun getActiveDestinations(): List<Destination> {
        destinationsCache?.let { (cached, timestamp) ->
            if (Instant.now().isBefore(timestamp.plus(cacheDuration))) return cached
        }
        val fresh = destinationRepository.findAllByDeleted(false)
        destinationsCache = fresh to Instant.now()
        return fresh
    }

    private fun formatAmount(value: Double): String {
        return if (value % 1.0 == 0.0) value.toInt().toString() else "%.2f".format(java.util.Locale.ROOT, value)
    }

    private data class CacheEntry(val response: RecommendationSearchResponse, val expiresAt: Instant)
}

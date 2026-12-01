package com.example.service.hotel

import com.example.model.Destination
import com.example.model.hotel.HotelOffer
import com.example.model.hotel.HotelSearchItem
import com.example.model.hotel.HotelSearchRequest
import com.example.model.hotel.Money
import com.fasterxml.jackson.databind.JsonNode
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.URI
import java.text.Normalizer
import java.time.Duration
import java.time.temporal.ChronoUnit

@Component
class BookingHotelProvider(
    @Value("\${hotels.providers.booking.enabled:false}") private val enabled: Boolean,
    @Value("\${hotels.providers.booking.api-key:}") private val apiKey: String,
    @Value("\${hotels.providers.booking.affiliate-id:}") private val affiliateId: String,
    @Value("\${hotels.providers.booking.base-url:https://demandapi-sandbox.booking.com/3.2}") private val baseUrl: String,
    @Value("\${hotels.providers.booking.destination-ids:}") destinationIds: String,
    @Value("\${hotels.providers.booking.booker-country:es}") private val bookerCountry: String,
    @Value("\${hotels.connect-timeout-seconds:3}") private val connectTimeoutSeconds: Long,
    @Value("\${hotels.read-timeout-seconds:10}") private val readTimeoutSeconds: Long,
) : HotelProvider {
    override val code = "BOOKING"
    override val live = true
    private val cityIds = parseDestinationIds(destinationIds)
    private val facilityNames: Map<Long, String> by lazy { loadFacilityNames() }

    private val restClient: RestClient by lazy {
        val requestFactory = SimpleClientHttpRequestFactory().apply {
            setConnectTimeout(Duration.ofSeconds(connectTimeoutSeconds))
            setReadTimeout(Duration.ofSeconds(readTimeoutSeconds))
        }
        RestClient.builder()
            .baseUrl(baseUrl)
            .requestFactory(requestFactory)
            .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer $apiKey")
            .defaultHeader("X-Affiliate-Id", affiliateId)
            .defaultHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .build()
    }

    override fun isConfigured(): Boolean {
        return enabled &&
            apiKey.isNotBlank() &&
            affiliateId.toLongOrNull() != null &&
            cityIds.isNotEmpty() &&
            bookerCountry.matches(Regex("[A-Za-z]{2}")) &&
            isSafeApiBaseUrl(baseUrl)
    }

    override fun supports(destination: Destination): Boolean = destination.id in cityIds

    override fun search(request: HotelSearchRequest, destination: Destination): List<HotelSearchItem> {
        val cityId = cityIds[destination.id] ?: return emptyList()
        val searchResponse = post(
            "/accommodations/search",
            buildSearchBody(request, cityId),
        )
        val searchItems = searchResponse.path("data").toList()
        if (searchItems.isEmpty()) return emptyList()

        val detailsResponse = post(
            "/accommodations/details",
            mapOf(
                "accommodations" to searchItems.map { it.path("id").asLong() },
                "extras" to listOf("description", "photos", "facilities"),
                "languages" to listOf("es", "en-gb"),
            ),
        )

        return mapResponses(request, destination, searchResponse, detailsResponse)
    }

    internal fun buildSearchBody(request: HotelSearchRequest, cityId: Long): Map<String, Any> {
        val adultsPerRoom = IntArray(request.rooms) { 1 }
        repeat(request.adults - request.rooms) { adultsPerRoom[it % request.rooms]++ }
        val childrenPerRoom = List(request.rooms) { mutableListOf<Int>() }
        request.childrenAges.forEachIndexed { index, age -> childrenPerRoom[index % request.rooms] += age }

        return buildMap {
            put("city", cityId)
            put("booker", mapOf("country" to bookerCountry.lowercase(), "platform" to "desktop"))
            put("checkin", request.checkIn.toString())
            put("checkout", request.checkOut.toString())
            put("currency", request.currency)
            put("extras", listOf("extra_charges", "products"))
            put("rows", 30)
            put("guests", buildMap<String, Any> {
                put("number_of_adults", request.adults)
                put("number_of_rooms", request.rooms)
                if (request.childrenAges.isNotEmpty()) put("children", request.childrenAges)
                put("allocation", adultsPerRoom.indices.map { room ->
                    buildMap<String, Any> {
                        put("number_of_adults", adultsPerRoom[room])
                        if (childrenPerRoom[room].isNotEmpty()) put("children", childrenPerRoom[room])
                    }
                })
            })
        }
    }

    internal fun mapResponses(
        request: HotelSearchRequest,
        destination: Destination,
        searchResponse: JsonNode,
        detailsResponse: JsonNode,
    ): List<HotelSearchItem> {
        val searchItems = searchResponse.path("data").toList()
        val detailsById = detailsResponse.path("data").associateBy { it.path("id").asLong() }

        val nights = ChronoUnit.DAYS.between(request.checkIn, request.checkOut)
        return searchItems.mapNotNull { searchItem ->
            val id = searchItem.path("id").asLong()
            val details = detailsById[id] ?: return@mapNotNull null
            val name = localizedText(details.path("name")) ?: return@mapNotNull null
            val total = monetaryValue(searchItem.path("price").path("total"))
                ?: monetaryValue(searchItem.path("price").path("display"))
            val currency = searchItem.path("currency").path("booker").asText(request.currency)
            val products = searchItem.path("products").toList()
            val cancellationTypes = products.mapNotNull { product ->
                product.path("policies").path("cancellation").path("type").asText().takeIf { it.isNotBlank() }
            }.distinct()
            val redirectUrl = searchItem.path("url").asText().takeIf(::isSafeBookingUrl)
            val cancellation = when (cancellationTypes.size) {
                0 -> null
                1 -> cancellationTypes.single().replace('_', ' ')
                else -> "Condiciones de cancelación distintas según la habitación"
            }
            val amenities = details.path("facilities")
                .mapNotNull { facility -> facility.takeIf { it.isIntegralNumber }?.asLong() }
                .mapNotNull { facilityNames[it] }
                .mapNotNull(::canonicalAmenity)
                .distinct()

            HotelSearchItem(
                id = "booking-$id",
                localHotelId = null,
                name = name,
                location = destination.name,
                address = localizedText(details.path("location").path("address")),
                description = localizedText(details.path("description").path("text")),
                rating = details.path("rating").path("review_score").takeIf { it.isNumber }?.asDouble(),
                photos = details.path("photos").mapNotNull { photo ->
                    photo.path("url").path("standard").asText().takeIf { it.startsWith("https://") }
                }.take(10),
                amenities = buildList {
                    addAll(amenities)
                    if (products.isNotEmpty() && products.all {
                            it.path("policies").path("meal_plan").path("plan").asText() == "breakfast_included"
                        }) {
                        add("Desayuno")
                    }
                },
                offers = listOf(
                    HotelOffer(
                        provider = code,
                        providerHotelId = id.toString(),
                        available = products.isNotEmpty() && products.all { it.path("number_available").asInt(1) > 0 },
                        pricePerNight = total?.let {
                            Money(it.divide(BigDecimal.valueOf(nights), 2, RoundingMode.HALF_UP), currency)
                        },
                        totalPrice = total?.let { Money(it, currency) },
                        redirectUrl = redirectUrl,
                        cancellationPolicy = cancellation,
                        rooms = request.rooms,
                        live = true,
                    )
                ),
            )
        }
    }

    private fun loadFacilityNames(): Map<Long, String> {
        val response = post(
            "/accommodations/constants",
            mapOf(
                "constants" to listOf("accommodation_facilities"),
                "languages" to listOf("es", "en-gb"),
            ),
        )
        return response.path("data").path("accommodation_facilities").mapNotNull { facility ->
            val id = facility.path("id").takeIf { it.isIntegralNumber }?.asLong()
            val name = localizedText(facility.path("name"))
            if (id == null || name == null) null else id to name
        }.toMap()
    }

    private fun canonicalAmenity(value: String): String? {
        val normalized = Normalizer.normalize(value.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
        return when {
            "wifi" in normalized || "wi-fi" in normalized || "internet" in normalized -> "WiFi"
            "piscina" in normalized || "pool" in normalized -> "Piscina"
            "aparcamiento" in normalized || "parking" in normalized -> "Parking"
            "gimnasio" in normalized || "fitness" in normalized || "gym" in normalized -> "Gimnasio"
            Regex("\\bspa\\b").containsMatchIn(normalized) -> "Spa"
            else -> null
        }
    }

    private fun post(path: String, body: Any): JsonNode {
        return restClient.post()
            .uri(path)
            .body(body)
            .retrieve()
            .body(JsonNode::class.java)
            ?: error("Booking.com returned an empty response")
    }

    private fun localizedText(node: JsonNode): String? {
        if (node.isTextual) return node.asText().takeIf { it.isNotBlank() }
        return sequenceOf("es", "es-es", "en-gb", "en-us")
            .mapNotNull { node.path(it).takeIf(JsonNode::isTextual)?.asText() }
            .firstOrNull { it.isNotBlank() }
            ?: node.fields().asSequence().map { it.value }.firstOrNull(JsonNode::isTextual)?.asText()
    }

    private fun monetaryValue(node: JsonNode): BigDecimal? {
        val value = node.path("booker_currency")
        return value.takeIf { it.isNumber }?.decimalValue()
    }

    private fun isSafeBookingUrl(value: String): Boolean = runCatching {
        val uri = URI(value)
        uri.scheme == "https" && (uri.host == "booking.com" || uri.host?.endsWith(".booking.com") == true)
    }.getOrDefault(false)

    private fun isSafeApiBaseUrl(value: String): Boolean = runCatching {
        val uri = URI(value)
        uri.scheme == "https" && uri.host in setOf("demandapi.booking.com", "demandapi-sandbox.booking.com")
    }.getOrDefault(false)

    private fun parseDestinationIds(value: String): Map<Long, Long> {
        return value.split(',').mapNotNull { entry ->
            val parts = entry.trim().split(':', limit = 2)
            if (parts.size != 2) null else {
                val destinationId = parts[0].toLongOrNull()
                val cityId = parts[1].toLongOrNull()
                if (destinationId == null || cityId == null) null else destinationId to cityId
            }
        }.toMap()
    }
}

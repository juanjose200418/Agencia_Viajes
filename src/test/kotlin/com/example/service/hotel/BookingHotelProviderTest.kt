package com.example.service.hotel

import com.example.model.Destination
import com.example.model.hotel.HotelSearchRequest
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate

class BookingHotelProviderTest {
    @Test
    fun `requires official endpoint credentials and destination mappings`() {
        val configured = provider(destinationIds = "1:-2140479")
        val unsafeEndpoint = provider(
            destinationIds = "1:-2140479",
            baseUrl = "https://example.com/3.2",
        )

        assertThat(configured.isConfigured()).isTrue()
        assertThat(configured.supports(Destination(id = 1))).isTrue()
        assertThat(configured.supports(Destination(id = 2))).isFalse()
        assertThat(unsafeEndpoint.isConfigured()).isFalse()
    }

    @Test
    fun `maps provider total and requires every selected product to be available`() {
        val provider = provider(destinationIds = "1:-2140479")
        val request = HotelSearchRequest(
            destinationId = 1,
            checkIn = LocalDate.now().plusDays(1),
            checkOut = LocalDate.now().plusDays(3),
            adults = 2,
            childrenAges = listOf(8),
            rooms = 2,
        )
        val mapper = jacksonObjectMapper()
        val searchResponse = mapper.readTree(
            """{
              "data": [{
                "id": 10507360,
                "currency": {"booker": "EUR"},
                "price": {
                  "display": {"booker_currency": 300.00},
                  "total": {"booker_currency": 360.00}
                },
                "products": [
                  {"number_available": 1, "policies": {"cancellation": {"type": "free_cancellation"}, "meal_plan": {"plan": "breakfast_included"}}},
                  {"number_available": 0, "policies": {"cancellation": {"type": "non_refundable"}, "meal_plan": {"plan": "breakfast_included"}}}
                ],
                "url": "https://www.booking.com/hotel/es/example.html"
              }]
            }"""
        )
        val detailsResponse = mapper.readTree(
            """{
              "data": [{
                "id": 10507360,
                "name": {"es": "Hotel oficial"},
                "location": {"address": {"es": "Calle Principal 1"}},
                "description": {"text": {"es": "Descripcion verificada"}},
                "rating": {"review_score": 8.7},
                "photos": [{"url": {"standard": "https://q-xx.bstatic.com/photo.jpg"}}]
              }]
            }"""
        )

        val result = provider.mapResponses(request, Destination(id = 1, name = "Madrid"), searchResponse, detailsResponse).single()
        val offer = result.offers.single()
        val guests = provider.buildSearchBody(request, -2140479)["guests"] as Map<*, *>
        val allocation = guests["allocation"] as List<*>

        assertThat(offer.totalPrice?.amount).isEqualByComparingTo(BigDecimal("360.00"))
        assertThat(offer.pricePerNight?.amount).isEqualByComparingTo(BigDecimal("180.00"))
        assertThat(offer.available).isFalse()
        assertThat(offer.rooms).isEqualTo(2)
        assertThat(offer.cancellationPolicy).contains("distintas")
        assertThat(allocation).hasSize(2)
        assertThat(result.photos).containsExactly("https://q-xx.bstatic.com/photo.jpg")
    }

    private fun provider(
        destinationIds: String,
        baseUrl: String = "https://demandapi-sandbox.booking.com/3.2",
    ) = BookingHotelProvider(
        enabled = true,
        apiKey = "test-key",
        affiliateId = "12345",
        baseUrl = baseUrl,
        destinationIds = destinationIds,
        bookerCountry = "es",
        connectTimeoutSeconds = 3,
        readTimeoutSeconds = 10,
    )
}

package com.example.mcp

import com.example.model.Destination
import com.example.model.Hotel
import com.example.service.DestinationService
import com.example.service.FlightService
import com.example.service.HotelService
import com.example.service.LocalRecommendationEngine
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class TravelMcpToolsTest {
    private lateinit var destinationService: DestinationService
    private lateinit var hotelService: HotelService
    private lateinit var tools: TravelMcpTools

    @BeforeEach
    fun setUp() {
        destinationService = mock(DestinationService::class.java)
        hotelService = mock(HotelService::class.java)
        tools = TravelMcpTools(
            destinationService,
            LocalRecommendationEngine(),
            hotelService,
            mock(FlightService::class.java),
        )
        val destinations = listOf(
            Destination(id = 1, name = "Madrid", country = "España", location = "Centro", deleted = false),
            Destination(id = 2, name = "Barcelona", country = "España", location = "Costa", deleted = false),
        )
        `when`(destinationService.getAllCatalogRecords()).thenReturn(destinations)
        `when`(destinationService.getActiveIds()).thenReturn(setOf(1, 2))
    }

    @Test
    fun `exact active hotel ranks before a better rated hotel in another destination`() {
        `when`(hotelService.getAllCatalogRecords()).thenReturn(
            listOf(
                hotel(1, "Madrid Centro", 1, 75.0, 4.2, pool = true),
                hotel(2, "Barcelona Premium", 2, 60.0, 5.0, pool = true),
            )
        )

        val result = search(destinationId = 1, maximumPrice = 80.0, amenities = listOf("Piscina"))

        assertThat(result.hotels.map { it.localHotelId }).containsExactly(1L, 2L)
        assertThat(result.hotels.first().matchType).isEqualTo("EXACT")
        assertThat(result.hotels.first().metRequirements).contains("destino Madrid", "servicio Piscina")
        assertThat(result.hotels[1].unmetRequirements).contains("está fuera del destino Madrid")
    }

    @Test
    fun `when no hotel is exact the closest active alternatives explain every mismatch`() {
        `when`(hotelService.getAllCatalogRecords()).thenReturn(
            listOf(
                hotel(1, "Madrid Centro", 1, 75.0, 4.2, pool = true),
                hotel(2, "Barcelona Spa", 2, 45.0, 4.8, pool = true, spa = true),
            )
        )

        val result = search(destinationId = 1, maximumPrice = 50.0, amenities = listOf("Piscina", "Spa"))

        assertThat(result.hotels).hasSize(2).allMatch { it.matchType == "ALTERNATIVE" }
        assertThat(result.hotels).allMatch { it.unmetRequirements.isNotEmpty() }
        assertThat(result.hotels).allMatch { it.reason.contains("No cumple o no puede verificarse") }
        assertThat(result.limitations).anyMatch { it.contains("alternativas activas más cercanas") }
    }

    @Test
    fun `hotel catalog ranks user interests found in PostgreSQL descriptions`() {
        val romantic = hotel(1, "Madrid Jardín", 1, 75.0, 4.2, pool = false).apply {
            description = "Ambiente romántico y tranquilo"
        }
        val business = hotel(2, "Madrid Business", 1, 75.0, 4.2, pool = false).apply {
            description = "Salas para reuniones de empresa"
        }
        `when`(hotelService.getAllCatalogRecords()).thenReturn(listOf(business, romantic))

        val result = search(destinationId = 1, maximumPrice = 80.0, amenities = emptyList(), query = "hotel romántico y tranquilo")

        assertThat(result.hotels.map { it.localHotelId }).containsExactly(1L, 2L)
        assertThat(result.hotels.first().metRequirements).anyMatch { it.contains("romantico") }
    }

    private fun search(
        destinationId: Long,
        maximumPrice: Double,
        amenities: List<String>,
        query: String = "hotel con ${amenities.joinToString(" y ")}",
    ): HotelSearchEvidence {
        return tools.searchCatalogHotels(
            query = query,
            destinationId = destinationId,
            minimumPricePerNight = null,
            maximumPricePerNight = maximumPrice,
            minimumRating = null,
            amenities = amenities,
            location = null,
            accessibilityRequired = false,
            currency = "EUR",
            maximumResults = 10,
        )
    }

    private fun hotel(
        id: Long,
        name: String,
        destinationId: Long,
        price: Double,
        rating: Double,
        pool: Boolean,
        spa: Boolean = false,
    ): Hotel {
        return Hotel(
            id = id,
            name = name,
            destinationId = destinationId,
            pricePerNight = price,
            rating = rating,
            pool = pool,
            spa = spa,
            deleted = false,
            verified = false,
            dataSource = "CURATED_POSTGRESQL",
        )
    }
}

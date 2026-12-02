package com.example.service

import com.example.model.Destination
import com.example.model.RecommendationMode
import com.example.model.Hotel
import com.example.model.SearchIntent
import com.example.repository.DestinationRepository
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class RecommendationServiceTest {

    @Test
    fun `missing provider key returns an explicit unavailable error`() {
        val repository = mock(DestinationRepository::class.java)
        `when`(repository.findAllByDeleted(false)).thenReturn(
            listOf(
                Destination(
                    id = 1,
                    name = "Barcelona",
                    slug = "barcelona",
                    country = "España",
                    description = "Ciudad costera con playas.",
                    averageCost = 100.0,
                    deleted = false,
                )
            )
        )
        val service = RecommendationService(repository, LocalRecommendationEngine(), openAiApiKey = "", aiEnabled = true)

        assertThatThrownBy { service.searchDestinations("playa en España") }
            .isInstanceOf(com.example.shared.exception.AiSearchUnavailableException::class.java)
            .extracting("reasonCode").isEqualTo("OPENAI_NOT_CONFIGURED")
    }

    @Test
    fun `agent selections are validated against local results`() {
        val repository = mock(DestinationRepository::class.java)
        val agent = mock(TravelAgent::class.java)
        `when`(repository.findAllByDeleted(false)).thenReturn(
            listOf(
                Destination(
                    id = 1,
                    name = "Barcelona",
                    country = "España",
                    description = "Ciudad costera con playas.",
                    averageCost = 100.0,
                    deleted = false,
                ),
                Destination(
                    id = 2,
                    name = "Berlín",
                    country = "Alemania",
                    description = "Ciudad de historia y museos.",
                    averageCost = 90.0,
                    deleted = false,
                ),
            )
        )
        `when`(agent.planTrip("playa en España")).thenReturn(
            TravelAgentOutcome(TravelAgentSelection(destinationIds = listOf(2, 1, 999), intent = "DESTINATIONS"))
        )
        val service = RecommendationService(
            repository,
            LocalRecommendationEngine(),
            travelAgent = agent,
            openAiApiKey = "configured",
            aiEnabled = true,
        )

        val response = service.searchDestinations("playa en España")

        assertThat(response.mode).isEqualTo(RecommendationMode.AI)
        assertThat(response.destinations).extracting<String> { it.name }.containsExactly("Berlín", "Barcelona")
    }

    @Test
    fun `hotel intent returns active catalog hotels without requiring verification`() {
        val repository = mock(DestinationRepository::class.java)
        val hotelService = mock(HotelService::class.java)
        val agent = mock(TravelAgent::class.java)
        `when`(repository.findAllByDeleted(false)).thenReturn(listOf(Destination(id = 1, name = "Madrid", country = "España", description = "Ciudad", deleted = false)))
        `when`(hotelService.getActiveCatalogById(7)).thenReturn(
            Hotel(id = 7, name = "Hotel Centro", destinationId = 1, pricePerNight = 75.0, rating = 4.2, pool = true, location = "Centro y playa", deleted = false, verified = false, dataSource = "POSTGRESQL")
        )
        `when`(agent.planTrip("hotel con piscina por menos de 80 en Madrid")).thenReturn(
            TravelAgentOutcome(
                TravelAgentSelection(hotelIds = listOf(7), intent = "HOTELS", explanation = "Selección MCP"),
                reasonsByHotel = mapOf(7L to "Cumple: piscina. No cumple o no puede verificarse: precio superior al máximo."),
            )
        )
        val service = RecommendationService(repository, LocalRecommendationEngine(), hotelService = hotelService, travelAgent = agent, openAiApiKey = "configured", aiEnabled = true)

        val response = service.searchDestinations("hotel con piscina por menos de 80 en Madrid")

        assertThat(response.intent).isEqualTo(SearchIntent.HOTELS)
        assertThat(response.hotels).extracting<String> { it.name }.containsExactly("Hotel Centro")
        assertThat(response.hotels.single().offers).isEmpty()
        assertThat(response.mode).isEqualTo(RecommendationMode.AI)
        assertThat(response.reasonsByHotel["catalog-7"]).contains("No cumple o no puede verificarse")
    }

    @Test
    fun `catalog hotel recommendations are cached without live offers`() {
        val repository = mock(DestinationRepository::class.java)
        val hotelService = mock(HotelService::class.java)
        val agent = mock(TravelAgent::class.java)
        val query = "Quiero visitar Barcelona y dormir en hotel del 2027-07-10 al 2027-07-15"
        `when`(repository.findAllByDeleted(false)).thenReturn(
            listOf(Destination(id = 1, name = "Barcelona", slug = "barcelona", country = "España", description = "Ciudad costera", deleted = false))
        )
        `when`(hotelService.getActiveCatalogById(7)).thenReturn(
            Hotel(id = 7, name = "Hotel Playa", destinationId = 1, location = "Barcelona", rating = 4.4, pool = true, deleted = false, verified = false),
        )
        `when`(agent.planTrip(query)).thenReturn(
            TravelAgentOutcome(
                selection = TravelAgentSelection(
                    destinationIds = listOf(1),
                    hotelIds = listOf(7),
                    intent = "MIXED",
                    explanation = "Selección del catálogo",
                ),
                reasonsByHotel = mapOf(7L to "Cumple: ubicación Barcelona y piscina."),
            )
        )
        val service = RecommendationService(repository, LocalRecommendationEngine(), hotelService = hotelService, travelAgent = agent, openAiApiKey = "configured", aiEnabled = true)

        val first = service.searchDestinations(query)
        val second = service.searchDestinations(query)

        assertThat(first.hotels).hasSize(1)
        assertThat(first.hotels.single().id).isEqualTo("catalog-7")
        assertThat(first.hotels.single().offers).isEmpty()
        assertThat(first.hotelMode).isNull()
        assertThat(first.reasonsByHotel).containsKey("catalog-7")
        assertThat(second).isSameAs(first)
        verify(agent, times(1)).planTrip(query)
    }

    @Test
    fun `mixed intent returns destinations and hotels`() {
        val repository = mock(DestinationRepository::class.java)
        val hotelService = mock(HotelService::class.java)
        val agent = mock(TravelAgent::class.java)
        `when`(repository.findAllByDeleted(false)).thenReturn(listOf(Destination(id = 1, name = "Roma", slug = "roma", country = "Italia", description = "Ciudad romántica", deleted = false)))
        `when`(hotelService.getActiveCatalogById(9)).thenReturn(Hotel(id = 9, name = "Roma Inn", destinationId = 1, deleted = false, verified = false, dataSource = "POSTGRESQL"))
        `when`(agent.planTrip("Quiero visitar Roma y alojarme en un hotel económico")).thenReturn(
            TravelAgentOutcome(TravelAgentSelection(destinationIds = listOf(1), hotelIds = listOf(9), intent = "MIXED", explanation = "Selección MCP"))
        )
        val service = RecommendationService(repository, LocalRecommendationEngine(), hotelService = hotelService, travelAgent = agent, openAiApiKey = "configured", aiEnabled = true)

        val response = service.searchDestinations("Quiero visitar Roma y alojarme en un hotel económico")

        assertThat(response.intent).isEqualTo(SearchIntent.MIXED)
        assertThat(response.destinations).isNotEmpty
        assertThat(response.hotels).isNotEmpty
    }
}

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
        `when`(agent.selectDestinations("playa en España")).thenReturn(
            TravelAgentSelection(destinationIds = listOf(2, 1, 999), intent = "DESTINATIONS")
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
    fun `hotel intent returns only verified matching catalog hotels`() {
        val repository = mock(DestinationRepository::class.java)
        val hotelService = mock(HotelService::class.java)
        val agent = mock(TravelAgent::class.java)
        `when`(repository.findAllByDeleted(false)).thenReturn(listOf(Destination(id = 1, name = "Madrid", country = "España", description = "Ciudad", deleted = false)))
        `when`(hotelService.getAll()).thenReturn(listOf(
            Hotel(id = 7, name = "Hotel Centro", destinationId = 1, pricePerNight = 75.0, rating = 4.2, pool = true, location = "Centro y playa", deleted = false, verified = true, dataSource = "CURATED"),
            Hotel(id = 8, name = "Hotel Lujo", destinationId = 1, pricePerNight = 140.0, rating = 5.0, pool = true, location = "Centro", deleted = false),
        ))
        `when`(agent.selectDestinations("hotel con piscina por menos de 80 en Madrid")).thenReturn(TravelAgentSelection(hotelIds = listOf(7), intent = "HOTELS", explanation = "Selección MCP"))
        val service = RecommendationService(repository, LocalRecommendationEngine(), hotelService = hotelService, travelAgent = agent, openAiApiKey = "configured", aiEnabled = true)

        val response = service.searchDestinations("hotel con piscina por menos de 80 en Madrid")

        assertThat(response.intent).isEqualTo(SearchIntent.HOTELS)
        assertThat(response.hotels).extracting<String> { it.name }.containsExactly("Hotel Centro")
        assertThat(response.hotels.single().offers).isEmpty()
        assertThat(response.mode).isEqualTo(RecommendationMode.AI)
    }

    @Test
    fun `mixed intent returns destinations and hotels`() {
        val repository = mock(DestinationRepository::class.java)
        val hotelService = mock(HotelService::class.java)
        val agent = mock(TravelAgent::class.java)
        `when`(repository.findAllByDeleted(false)).thenReturn(listOf(Destination(id = 1, name = "Roma", slug = "roma", country = "Italia", description = "Ciudad romántica", deleted = false)))
        `when`(hotelService.getAll()).thenReturn(listOf(Hotel(id = 9, name = "Roma Inn", destinationId = 1, deleted = false, verified = true, dataSource = "CURATED")))
        `when`(agent.selectDestinations("Quiero visitar Roma y alojarme en un hotel económico")).thenReturn(TravelAgentSelection(destinationIds = listOf(1), hotelIds = listOf(9), intent = "MIXED", explanation = "Selección MCP"))
        val service = RecommendationService(repository, LocalRecommendationEngine(), hotelService = hotelService, travelAgent = agent, openAiApiKey = "configured", aiEnabled = true)

        val response = service.searchDestinations("Quiero visitar Roma y alojarme en un hotel económico")

        assertThat(response.intent).isEqualTo(SearchIntent.MIXED)
        assertThat(response.destinations).isNotEmpty
        assertThat(response.hotels).isNotEmpty
    }
}

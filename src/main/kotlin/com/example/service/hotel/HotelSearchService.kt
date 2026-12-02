package com.example.service.hotel

import com.example.model.hotel.HotelSearchMode
import com.example.model.hotel.HotelSearchRequest
import com.example.model.hotel.HotelSearchResponse
import com.example.repository.DestinationRepository
import com.example.shared.exception.ResourceNotFoundException
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale

@Service
class HotelSearchService(
    private val destinationRepository: DestinationRepository,
    private val providers: List<HotelProvider>,
    @Value("\${hotels.live-search-enabled:false}") private val liveSearchEnabled: Boolean,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    fun search(request: HotelSearchRequest): HotelSearchResponse {
        return searchInternal(request, allowDemo = true) ?: error("A DEMO hotel provider is required")
    }

    fun searchLive(request: HotelSearchRequest): HotelSearchResponse? {
        return searchInternal(request, allowDemo = false)
    }

    private fun searchInternal(request: HotelSearchRequest, allowDemo: Boolean): HotelSearchResponse? {
        val normalized = validate(request)
        val destination = destinationRepository.findById(normalized.destinationId)
            .filter { it.deleted != true }
            .orElseThrow {
                ResourceNotFoundException("Destination with id ${normalized.destinationId} does not exist")
            }

        val liveProviders = providers.filter { it.live && it.isConfigured() && it.supports(destination) }
        if (liveSearchEnabled && liveProviders.isNotEmpty()) {
            val failedProviders = mutableListOf<String>()
            var successfulProviders = 0
            val liveHotels = liveProviders.flatMap { provider ->
                try {
                    provider.search(normalized, destination).also { successfulProviders++ }
                } catch (exception: Exception) {
                    failedProviders += provider.code
                    logger.warn("Hotel provider {} failed: {}", provider.code, exception.message)
                    emptyList()
                }
            }
            if (successfulProviders > 0) {
                return HotelSearchResponse(
                    mode = if (failedProviders.isEmpty()) HotelSearchMode.LIVE else HotelSearchMode.PARTIAL,
                    hotels = liveHotels,
                    limitations = if (liveHotels.isEmpty()) {
                        listOf("Los proveedores consultados no devolvieron disponibilidad para estos criterios.")
                    } else if (failedProviders.isNotEmpty()) {
                        listOf("La comparación está incompleta porque uno o más proveedores no respondieron.")
                    } else {
                        emptyList()
                    },
                    unavailableProviders = failedProviders,
                )
            }

            if (!allowDemo) {
                return HotelSearchResponse(
                    mode = HotelSearchMode.PARTIAL,
                    hotels = emptyList(),
                    limitations = listOf("Los proveedores en vivo no respondieron correctamente para estas fechas."),
                    unavailableProviders = failedProviders,
                )
            }
            return demoResponse(normalized, destination, failedProviders)
        }

        if (!allowDemo) return null

        return demoResponse(
            normalized,
            destination,
            if (liveSearchEnabled) {
                providers.filter { it.live && (!it.isConfigured() || !it.supports(destination)) }.map { it.code }
            } else {
                emptyList()
            },
        )
    }

    private fun demoResponse(
        request: HotelSearchRequest,
        destination: com.example.model.Destination,
        unavailableProviders: List<String>,
    ): HotelSearchResponse {
        val demoProvider = providers.firstOrNull { !it.live }
            ?: error("A DEMO hotel provider is required")
        return HotelSearchResponse(
            mode = HotelSearchMode.DEMO,
            hotels = demoProvider.search(request, destination),
            limitations = listOf(
                "Los precios proceden del catálogo local y son estimaciones, no tarifas verificadas para estas fechas.",
                "Los importes del catálogo local se interpretan en EUR y no se convierten entre monedas.",
                "El catálogo local no permite confirmar disponibilidad por fechas ni número de huéspedes.",
            ),
            unavailableProviders = unavailableProviders,
        )
    }

    private fun validate(request: HotelSearchRequest): HotelSearchRequest {
        require(request.checkIn >= LocalDate.now()) { "Check-in cannot be in the past" }
        require(request.checkOut > request.checkIn) { "Check-out must be after check-in" }
        require(ChronoUnit.DAYS.between(request.checkIn, request.checkOut) <= 30) {
            "The stay cannot exceed 30 nights"
        }
        require(request.adults in 1..30) { "Adults must be between 1 and 30" }
        require(request.rooms in 1..10) { "Rooms must be between 1 and 10" }
        require(request.adults >= request.rooms) { "At least one adult is required per room" }
        require(request.childrenAges.size <= 10 && request.childrenAges.all { it in 0..17 }) {
            "Children ages must be between 0 and 17"
        }
        val currency = request.currency.trim().uppercase(Locale.ROOT)
        require(currency.matches(Regex("[A-Z]{3}"))) { "Currency must use a three-letter ISO code" }
        return request.copy(currency = currency)
    }
}

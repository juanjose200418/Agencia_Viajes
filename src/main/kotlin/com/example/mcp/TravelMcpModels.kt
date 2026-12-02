package com.example.mcp

import com.fasterxml.jackson.annotation.JsonInclude
import java.math.BigDecimal

@JsonInclude(JsonInclude.Include.NON_NULL)
data class DestinationHotelSummary(
    val catalogHotels: Int,
    val lowestNightlyPrice: Double? = null,
    val currency: String = "EUR",
    val hotelsWithinBudget: Int? = null,
    val matchingAmenities: Int? = null,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class DestinationEvidence(
    val id: Long,
    val rank: Int,
    val source: String = "LOCAL_CATALOG",
    val name: String,
    val country: String,
    val location: String,
    val description: String,
    val pointsOfInterest: List<String> = emptyList(),
    val averageCost: Double? = null,
    val averageCostCurrency: String = "EUR",
    val relevanceScore: Int = 0,
    val matchType: String = "EXACT",
    val metRequirements: List<String> = emptyList(),
    val unmetRequirements: List<String> = emptyList(),
    val reason: String = "",
    val hotelSummary: DestinationHotelSummary? = null,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class DestinationSearchEvidence(
    val destinations: List<DestinationEvidence>,
    val explanation: String,
    val detectedFilters: List<String> = emptyList(),
    val limitations: List<String> = emptyList(),
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class DestinationComparison(
    val destinations: List<DestinationEvidence>,
    val lowestAverageCostDestinationId: Long,
    val hasComparableAverageCosts: Boolean,
    val limitations: List<String>,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class HotelEvidence(
    val id: String,
    val localHotelId: Long? = null,
    val destinationId: Long? = null,
    val name: String,
    val location: String,
    val address: String? = null,
    val description: String? = null,
    val photoUrl: String? = null,
    val rating: Double? = null,
    val availability: String,
    val pricePerNight: BigDecimal? = null,
    val totalPrice: BigDecimal? = null,
    val nights: Int? = null,
    val currency: String? = null,
    val provider: String? = null,
    val live: Boolean = false,
    val verifiedForRequestedDates: Boolean = false,
    val verified: Boolean = false,
    val dataSource: String = "UNVERIFIED_POSTGRESQL_CATALOG",
    val amenities: List<String> = emptyList(),
    val cancellationPolicy: String? = null,
    val redirectUrl: String? = null,
    val rooms: Int? = null,
    val relevanceScore: Int = 0,
    val matchType: String = "EXACT",
    val metRequirements: List<String> = emptyList(),
    val unmetRequirements: List<String> = emptyList(),
    val reason: String = "",
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class HotelSearchEvidence(
    val mode: String,
    val hotels: List<HotelEvidence>,
    val limitations: List<String> = emptyList(),
    val hasLiveAvailability: Boolean = false,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class HotelComparison(
    val hotels: List<HotelEvidence>,
    val lowestEstimatedPriceHotelId: Long? = null,
    val highestRatedHotelId: Long? = null,
    val limitations: List<String>,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class FlightEvidence(
    val id: Long,
    val flightNumber: String,
    val airline: String,
    val origin: String,
    val departure: String,
    val arrival: String,
    val durationHours: Double,
    val hasDuration: Boolean,
    val price: Double,
    val hasPrice: Boolean,
    val stops: Int,
    val hasStops: Boolean,
    val live: Boolean = false,
    val dateMatched: Boolean = false,
    val currencyKnown: Boolean = false,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class FlightSearchEvidence(
    val flights: List<FlightEvidence>,
    val limitations: List<String> = listOf(
        "Los vuelos proceden del catálogo local y no confirman disponibilidad ni precio para fechas concretas.",
    ),
)

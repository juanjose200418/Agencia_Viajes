package com.example.mcp

import java.math.BigDecimal

data class DestinationEvidence(
    val id: Long,
    val rank: Int,
    val source: String,
    val name: String,
    val country: String,
    val location: String,
    val description: String,
    val pointsOfInterest: List<String>,
    val averageCost: Double,
    val hasAverageCost: Boolean,
    val reason: String = "",
)

data class DestinationSearchEvidence(
    val destinations: List<DestinationEvidence>,
    val explanation: String,
    val detectedFilters: List<String> = emptyList(),
    val limitations: List<String> = emptyList(),
)

data class DestinationComparison(
    val destinations: List<DestinationEvidence>,
    val lowestAverageCostDestinationId: Long,
    val hasComparableAverageCosts: Boolean,
    val limitations: List<String>,
)

data class HotelEvidence(
    val id: String,
    val localHotelId: Long?,
    val name: String,
    val location: String,
    val rating: Double,
    val hasRating: Boolean,
    val availability: String,
    val totalPrice: BigDecimal,
    val hasTotalPrice: Boolean,
    val currency: String,
    val provider: String,
    val live: Boolean,
    val verifiedForRequestedDates: Boolean,
    val amenities: List<String> = emptyList(),
    val reason: String = "",
    val verified: Boolean = false,
    val dataSource: String = "UNVERIFIED_POSTGRESQL_CATALOG",
)

data class HotelSearchEvidence(
    val mode: String,
    val hotels: List<HotelEvidence>,
    val limitations: List<String>,
)

data class HotelComparison(
    val hotels: List<HotelEvidence>,
    val lowestEstimatedPriceHotelId: Long?,
    val highestRatedHotelId: Long?,
    val limitations: List<String>,
)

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

data class FlightSearchEvidence(
    val flights: List<FlightEvidence>,
    val limitations: List<String> = listOf(
        "Los vuelos proceden del catálogo local y no confirman disponibilidad ni precio para fechas concretas.",
    ),
)

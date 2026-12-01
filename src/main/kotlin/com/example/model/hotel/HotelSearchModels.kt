package com.example.model.hotel

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

enum class HotelSearchMode {
    LIVE,
    PARTIAL,
    DEMO,
}

data class HotelSearchRequest(
    val destinationId: Long,
    val checkIn: LocalDate,
    val checkOut: LocalDate,
    val adults: Int = 2,
    val childrenAges: List<Int> = emptyList(),
    val rooms: Int = 1,
    val currency: String = "EUR",
)

data class Money(
    val amount: BigDecimal,
    val currency: String,
)

data class HotelOffer(
    val provider: String,
    val providerHotelId: String,
    val available: Boolean?,
    val pricePerNight: Money?,
    val totalPrice: Money?,
    val redirectUrl: String?,
    val cancellationPolicy: String?,
    val rooms: Int,
    val live: Boolean,
)

data class HotelSearchItem(
    val id: String,
    val localHotelId: Long?,
    val name: String,
    val location: String?,
    val address: String?,
    val description: String?,
    val rating: Double?,
    val photos: List<String>,
    val amenities: List<String>,
    val offers: List<HotelOffer>,
    val destinationId: Long? = null,
)

data class HotelSearchResponse(
    val mode: HotelSearchMode,
    val hotels: List<HotelSearchItem>,
    val searchedAt: Instant = Instant.now(),
    val limitations: List<String> = emptyList(),
    val unavailableProviders: List<String> = emptyList(),
)

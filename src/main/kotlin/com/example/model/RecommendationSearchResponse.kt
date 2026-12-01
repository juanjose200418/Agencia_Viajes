package com.example.model

import com.example.model.hotel.HotelSearchItem
import com.example.model.hotel.HotelSearchMode

enum class RecommendationMode {
    AI,
    DEMO,
}

enum class SearchIntent { DESTINATIONS, HOTELS, MIXED, COMPARISON }

data class TravelComparison(
    val type: String,
    val summary: String,
    val itemIds: List<String>,
)

data class RecommendationSearchResponse(
    val destinations: List<Destination>,
    val explanation: String,
    val mode: RecommendationMode = RecommendationMode.DEMO,
    val detectedFilters: List<String> = emptyList(),
    val reasonsByDestination: Map<String, String> = emptyMap(),
    val limitations: List<String> = emptyList(),
    val intent: SearchIntent = SearchIntent.DESTINATIONS,
    val hotels: List<HotelSearchItem> = emptyList(),
    val hotelMode: HotelSearchMode? = null,
    val reasonsByHotel: Map<String, String> = emptyMap(),
    val comparison: TravelComparison? = null,
)

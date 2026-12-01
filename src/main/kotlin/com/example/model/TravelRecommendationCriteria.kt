package com.example.model

import java.time.LocalDate

data class TravelRecommendationCriteria(
    val minimumAverageCost: Double? = null,
    val maximumAverageCost: Double? = null,
    val currency: String = "EUR",
    val startDate: LocalDate? = null,
    val endDate: LocalDate? = null,
    val preferences: List<String> = emptyList(),
    val excludedPreferences: List<String> = emptyList(),
    val excludedCountries: List<String> = emptyList(),
    val accessibilityRequired: Boolean = false,
    val travelingWithPets: Boolean = false,
    val maximumResults: Int = 5,
)

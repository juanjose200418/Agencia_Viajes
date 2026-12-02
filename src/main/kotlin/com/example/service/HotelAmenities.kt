package com.example.service

import com.example.model.Hotel
import java.text.Normalizer

object HotelAmenities {
    const val WIFI = "WiFi"
    const val BREAKFAST = "Desayuno"
    const val POOL = "Piscina"
    const val PARKING = "Parking"
    const val GYM = "Gimnasio"
    const val SPA = "Spa"
    const val RESTAURANT = "Restaurante"
    const val ROOM_SERVICE = "Servicio de habitaciones"
    const val LAUNDRY = "Lavandería"
    const val AIRPORT_SHUTTLE = "Traslado aeropuerto"
    const val ACCESSIBILITY = "Accesibilidad"
    const val PETS = "Mascotas"

    private val synonyms = linkedMapOf(
        WIFI to setOf("wifi", "wi fi", "internet", "wlan", "conexion"),
        BREAKFAST to setOf("desayuno", "breakfast", "media pension", "pension completa"),
        POOL to setOf("piscina", "pool", "alberca"),
        PARKING to setOf("parking", "aparcamiento", "garaje", "estacionamiento"),
        GYM to setOf("gimnasio", "gym", "fitness"),
        SPA to setOf("spa", "balneario", "wellness"),
        RESTAURANT to setOf("restaurante", "restaurant"),
        ROOM_SERVICE to setOf("servicio de habitaciones", "room service"),
        LAUNDRY to setOf("lavanderia", "laundry", "lavado"),
        AIRPORT_SHUTTLE to setOf("traslado aeropuerto", "traslado al aeropuerto", "airport shuttle", "shuttle"),
        ACCESSIBILITY to setOf(
            "accesibilidad",
            "accesible",
            "adaptado",
            "adaptada",
            "movilidad reducida",
            "minusvalia",
            "wheelchair",
            "accessible",
        ),
        PETS to setOf("mascotas", "mascota", "pet friendly", "pets", "pet", "perro", "gato", "dog", "cat"),
    )

    fun of(hotel: Hotel): List<String> = buildList {
        if (hotel.freeWifi == true) add(WIFI)
        if (hotel.breakfastIncluded == true) add(BREAKFAST)
        if (hotel.pool == true) add(POOL)
        if (hotel.parking == true) add(PARKING)
        if (hotel.gym == true) add(GYM)
        if (hotel.spa == true) add(SPA)
        if (hotel.restaurant == true) add(RESTAURANT)
        if (hotel.roomService == true) add(ROOM_SERVICE)
        if (hotel.laundryService == true) add(LAUNDRY)
        if (hotel.airportShuttle == true) add(AIRPORT_SHUTTLE)
        if (!hotel.accessibility.isNullOrBlank()) add(ACCESSIBILITY)
    }

    fun canonicalize(raw: String): String? {
        val normalized = normalize(raw)
        if (normalized.isBlank()) return null
        return synonyms.entries.firstOrNull { (_, terms) ->
            terms.any { term -> normalized == term || " $normalized ".contains(" $term ") }
        }?.key
    }

    fun requested(values: List<String>): Set<String> {
        return values.mapNotNull { value ->
            val trimmed = value.trim()
            if (trimmed.isEmpty()) null else canonicalize(trimmed) ?: normalize(trimmed)
        }.toSet()
    }

    fun matches(hotelAmenities: List<String>, required: Set<String>): Boolean {
        if (required.isEmpty()) return true
        val normalizedAmenities = hotelAmenities.map(::normalize).toSet()
        return required.all { requirement ->
            val canonical = canonicalize(requirement) ?: requirement
            normalize(canonical) in normalizedAmenities
        }
    }

    fun detect(query: String): List<String> {
        val normalizedQuery = normalize(query)
        if (normalizedQuery.isBlank()) return emptyList()
        return synonyms.filterValues { terms ->
            terms.any { term -> " $normalizedQuery ".contains(" $term ") }
        }.keys.toList()
    }

    fun mentions(query: String, amenity: String): Boolean {
        val normalizedQuery = normalize(query)
        return synonyms[amenity].orEmpty().any { term -> " $normalizedQuery ".contains(" $term ") }
    }

    fun normalize(value: String?): String {
        return Normalizer.normalize(value.orEmpty().lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace('ñ', 'n')
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")
    }
}

package com.example.service

import com.example.model.Hotel
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class HotelAmenitiesTest {

    @Test
    fun `canonicalizes Spanish and English synonyms`() {
        assertThat(HotelAmenities.canonicalize("internet")).isEqualTo(HotelAmenities.WIFI)
        assertThat(HotelAmenities.canonicalize("alberca")).isEqualTo(HotelAmenities.POOL)
        assertThat(HotelAmenities.canonicalize("estacionamiento")).isEqualTo(HotelAmenities.PARKING)
        assertThat(HotelAmenities.canonicalize("wellness")).isEqualTo(HotelAmenities.SPA)
        assertThat(HotelAmenities.canonicalize("accesible")).isEqualTo(HotelAmenities.ACCESSIBILITY)
    }

    @Test
    fun `detects requested amenities in natural queries`() {
        val detected = HotelAmenities.detect("Quiero hotel con piscina, wifi, parking y desayuno")

        assertThat(detected).containsExactlyInAnyOrder(
            HotelAmenities.POOL,
            HotelAmenities.WIFI,
            HotelAmenities.PARKING,
            HotelAmenities.BREAKFAST,
        )
    }

    @Test
    fun `builds canonical amenities from hotel flags`() {
        val hotel = Hotel(
            id = 1,
            name = "Hotel Prueba",
            freeWifi = true,
            pool = true,
            parking = true,
            breakfastIncluded = true,
            accessibility = "Ascensor adaptado",
        )

        assertThat(HotelAmenities.of(hotel)).containsExactly(
            HotelAmenities.WIFI,
            HotelAmenities.BREAKFAST,
            HotelAmenities.POOL,
            HotelAmenities.PARKING,
            HotelAmenities.ACCESSIBILITY,
        )
    }

    @Test
    fun `matches requirements against equivalent catalog values`() {
        val hotelAmenities = listOf(HotelAmenities.WIFI, HotelAmenities.POOL, HotelAmenities.PARKING)

        assertThat(HotelAmenities.matches(hotelAmenities, HotelAmenities.requested(listOf("internet", "alberca")))).isTrue()
        assertThat(HotelAmenities.matches(hotelAmenities, HotelAmenities.requested(listOf("spa")))).isFalse()
        assertThat(HotelAmenities.matches(hotelAmenities, emptySet())).isTrue()
    }

    @Test
    fun `mentions only matches complete words`() {
        assertThat(HotelAmenities.mentions("hotel con piscina", HotelAmenities.POOL)).isTrue()
        assertThat(HotelAmenities.mentions("hotel con piscinita", HotelAmenities.POOL)).isFalse()
    }
}

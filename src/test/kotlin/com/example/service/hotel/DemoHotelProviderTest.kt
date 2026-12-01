package com.example.service.hotel

import com.example.model.Destination
import com.example.model.Hotel
import com.example.model.hotel.HotelSearchRequest
import com.example.service.HotelService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import java.math.BigDecimal
import java.time.LocalDate

class DemoHotelProviderTest {
    @Test
    fun `keeps catalog currency and includes all rooms in estimated total`() {
        val hotelService = mock(HotelService::class.java)
        `when`(hotelService.getAllByDestinationId(1)).thenReturn(
            listOf(Hotel(id = 7, name = "Hotel local", pricePerNight = 100.0, deleted = false))
        )
        val provider = DemoHotelProvider(hotelService)
        val request = HotelSearchRequest(
            destinationId = 1,
            checkIn = LocalDate.now().plusDays(1),
            checkOut = LocalDate.now().plusDays(4),
            adults = 2,
            rooms = 2,
            currency = "USD",
        )

        val offer = provider.search(request, Destination(id = 1, name = "Madrid")).single().offers.single()

        assertThat(offer.available).isNull()
        assertThat(offer.pricePerNight?.currency).isEqualTo("EUR")
        assertThat(offer.pricePerNight?.amount).isEqualByComparingTo(BigDecimal("200.00"))
        assertThat(offer.totalPrice?.amount).isEqualByComparingTo(BigDecimal("600.00"))
    }
}

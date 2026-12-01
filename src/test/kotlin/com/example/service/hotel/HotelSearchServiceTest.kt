package com.example.service.hotel

import com.example.model.Destination
import com.example.model.hotel.HotelSearchItem
import com.example.model.hotel.HotelSearchMode
import com.example.model.hotel.HotelSearchRequest
import com.example.repository.DestinationRepository
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import java.time.LocalDate
import java.util.Optional

class HotelSearchServiceTest {
    private val destination = Destination(id = 1, name = "Madrid", deleted = false)
    private val request = HotelSearchRequest(
        destinationId = 1,
        checkIn = LocalDate.now().plusDays(1),
        checkOut = LocalDate.now().plusDays(4),
    )

    @Test
    fun `uses demo without claiming availability when live search is disabled`() {
        val demo = FakeProvider(code = "DEMO", live = false, results = listOf(hotel("demo-1")))
        val response = service(listOf(demo), liveEnabled = false).search(request)

        assertThat(response.mode).isEqualTo(HotelSearchMode.DEMO)
        assertThat(response.hotels).extracting<String> { it.id }.containsExactly("demo-1")
        assertThat(response.limitations).anyMatch { it.contains("no permite confirmar disponibilidad") }
    }

    @Test
    fun `keeps an empty live response instead of showing demo prices`() {
        val live = FakeProvider(code = "BOOKING", live = true, results = emptyList())
        val demo = FakeProvider(code = "DEMO", live = false, results = listOf(hotel("demo-1")))
        val response = service(listOf(live, demo), liveEnabled = true).search(request)

        assertThat(response.mode).isEqualTo(HotelSearchMode.LIVE)
        assertThat(response.hotels).isEmpty()
        assertThat(demo.calls).isZero()
    }

    @Test
    fun `falls back to demo when configured provider fails`() {
        val live = FakeProvider(code = "BOOKING", live = true, failure = IllegalStateException("provider down"))
        val demo = FakeProvider(code = "DEMO", live = false, results = listOf(hotel("demo-1")))
        val response = service(listOf(live, demo), liveEnabled = true).search(request)

        assertThat(response.mode).isEqualTo(HotelSearchMode.DEMO)
        assertThat(response.unavailableProviders).containsExactly("BOOKING")
        assertThat(response.hotels).hasSize(1)
    }

    @Test
    fun `reports partial results when one live provider fails`() {
        val booking = FakeProvider(code = "BOOKING", live = true, results = listOf(hotel("booking-1")))
        val other = FakeProvider(code = "OTHER", live = true, failure = IllegalStateException("provider down"))
        val demo = FakeProvider(code = "DEMO", live = false)
        val response = service(listOf(booking, other, demo), liveEnabled = true).search(request)

        assertThat(response.mode).isEqualTo(HotelSearchMode.PARTIAL)
        assertThat(response.unavailableProviders).containsExactly("OTHER")
        assertThat(response.limitations).containsExactly(
            "La comparación está incompleta porque uno o más proveedores no respondieron."
        )
    }

    @Test
    fun `rejects invalid date ranges before calling providers`() {
        val demo = FakeProvider(code = "DEMO", live = false, results = emptyList())

        assertThatThrownBy {
            service(listOf(demo), liveEnabled = false).search(
                request.copy(checkOut = request.checkIn)
            )
        }.isInstanceOf(IllegalArgumentException::class.java)
        assertThat(demo.calls).isZero()
    }

    private fun service(providers: List<HotelProvider>, liveEnabled: Boolean): HotelSearchService {
        val repository = mock(DestinationRepository::class.java)
        `when`(repository.findById(1)).thenReturn(Optional.of(destination))
        return HotelSearchService(repository, providers, liveEnabled)
    }

    private fun hotel(id: String) = HotelSearchItem(
        id = id,
        localHotelId = 1,
        name = "Hotel de prueba",
        location = "Madrid",
        address = null,
        description = null,
        rating = null,
        photos = emptyList(),
        amenities = emptyList(),
        offers = emptyList(),
    )

    private class FakeProvider(
        override val code: String,
        override val live: Boolean,
        private val configured: Boolean = true,
        private val supported: Boolean = true,
        private val results: List<HotelSearchItem> = emptyList(),
        private val failure: RuntimeException? = null,
    ) : HotelProvider {
        var calls = 0

        override fun isConfigured() = configured

        override fun supports(destination: Destination) = supported

        override fun search(request: HotelSearchRequest, destination: Destination): List<HotelSearchItem> {
            calls++
            failure?.let { throw it }
            return results
        }
    }
}

package com.example.repository

import com.example.model.Destination
import com.example.model.Hotel
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest
import org.springframework.test.context.ActiveProfiles

@DataJpaTest
@ActiveProfiles("test")
class HotelRepositoryTest {
    @Autowired
    private lateinit var hotelRepository: HotelRepository

    @Autowired
    private lateinit var destinationRepository: DestinationRepository

    @Test
    fun `active catalog includes unverified hotels with legacy null deleted flag`() {
        val destination = destinationRepository.save(
            Destination(name = "Madrid", slug = "madrid-repository-test", country = "España", deleted = false)
        )
        val hotel = hotelRepository.save(
            Hotel(
                name = "Hotel Catálogo",
                destinationId = destination.id,
                pricePerNight = 80.0,
                deleted = null,
                verified = false,
                dataSource = "POSTGRESQL",
            )
        )

        assertThat(hotelRepository.findAllActive()).extracting<Long> { it.id }.contains(hotel.id)
    }
}

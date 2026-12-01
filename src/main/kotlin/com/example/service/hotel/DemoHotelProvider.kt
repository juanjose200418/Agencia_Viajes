package com.example.service.hotel

import com.example.model.Destination
import com.example.model.Hotel
import com.example.model.hotel.HotelOffer
import com.example.model.hotel.HotelSearchItem
import com.example.model.hotel.HotelSearchRequest
import com.example.model.hotel.Money
import com.example.service.HotelService
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.temporal.ChronoUnit

@Component
class DemoHotelProvider(
    private val hotelService: HotelService,
) : HotelProvider {
    override val code = "DEMO"
    override val live = false

    override fun isConfigured() = true

    override fun supports(destination: Destination) = true

    override fun search(request: HotelSearchRequest, destination: Destination): List<HotelSearchItem> {
        val nights = ChronoUnit.DAYS.between(request.checkIn, request.checkOut)
        return hotelService.getAllByDestinationId(request.destinationId).mapNotNull { hotel ->
            hotel.name?.takeIf { it.isNotBlank() }?.let { name ->
                val pricePerNight = hotel.pricePerNight?.let { amount ->
                    Money(
                        BigDecimal.valueOf(amount)
                            .multiply(BigDecimal.valueOf(request.rooms.toLong()))
                            .setScale(2, RoundingMode.HALF_UP),
                        "EUR",
                    )
                }
                HotelSearchItem(
                    id = "demo-${hotel.id}",
                    localHotelId = hotel.id,
                    name = name,
                    location = hotel.location,
                    address = hotel.address,
                    description = hotel.description,
                    rating = hotel.rating,
                    photos = listOfNotNull(hotel.imageUrl?.takeIf { it.isNotBlank() }),
                    amenities = hotel.amenities(),
                    offers = listOf(
                        HotelOffer(
                            provider = code,
                            providerHotelId = hotel.id?.toString() ?: name,
                            available = null,
                            pricePerNight = pricePerNight,
                            totalPrice = pricePerNight?.copy(
                                amount = pricePerNight.amount
                                    .multiply(BigDecimal.valueOf(nights))
                            ),
                            redirectUrl = hotel.externalUrl,
                            cancellationPolicy = hotel.cancellationPolicy,
                            rooms = request.rooms,
                            live = false,
                        )
                    ),
                    destinationId = hotel.destinationId,
                )
            }
        }
    }

    private fun Hotel.amenities(): List<String> = buildList {
        if (freeWifi == true) add("WiFi")
        if (breakfastIncluded == true) add("Desayuno")
        if (pool == true) add("Piscina")
        if (parking == true) add("Parking")
        if (gym == true) add("Gimnasio")
        if (spa == true) add("Spa")
        if (restaurant == true) add("Restaurante")
    }
}

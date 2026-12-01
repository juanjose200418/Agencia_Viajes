package com.example.service.hotel

import com.example.model.Destination
import com.example.model.hotel.HotelSearchItem
import com.example.model.hotel.HotelSearchRequest

interface HotelProvider {
    val code: String
    val live: Boolean

    fun isConfigured(): Boolean

    fun supports(destination: Destination): Boolean

    fun search(request: HotelSearchRequest, destination: Destination): List<HotelSearchItem>
}

package com.example.service

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate

class TravelQueryParserTest {

    @Test
    fun `parses exact dates budget scope guests and amenities`() {
        val profile = TravelQueryParser.analyze(
            "Hotel con piscina y wifi en Roma del 2027-07-10 al 2027-07-15 para 2 adultos y 1 niño de 8 años por menos de 120 € por noche"
        )

        assertThat(profile.startDate).isEqualTo(LocalDate.of(2027, 7, 10))
        assertThat(profile.endDate).isEqualTo(LocalDate.of(2027, 7, 15))
        assertThat(profile.nights).isEqualTo(5)
        assertThat(profile.adults).isEqualTo(2)
        assertThat(profile.childrenAges).containsExactly(8)
        assertThat(profile.childrenCount).isEqualTo(1)
        assertThat(profile.maximumBudget).isEqualTo(120.0)
        assertThat(profile.budgetCurrency).isEqualTo("EUR")
        assertThat(profile.budgetScope).isEqualTo(BudgetScope.PER_NIGHT)
        assertThat(profile.amenities).containsExactlyInAnyOrder(HotelAmenities.POOL, HotelAmenities.WIFI)
        assertThat(profile.mentionsHotels).isTrue()
        assertThat(profile.hasExactDates).isTrue()
        assertThat(profile.travelersSpecified).isTrue()
    }

    @Test
    fun `keeps total trip budget separate from nightly limits`() {
        val profile = TravelQueryParser.analyze("Presupuesto de 1500 euros en total para 2 personas en la playa")

        assertThat(profile.maximumBudget).isEqualTo(1500.0)
        assertThat(profile.budgetScope).isEqualTo(BudgetScope.TOTAL)
        assertThat(profile.adults).isEqualTo(2)
        assertThat(profile.limitations).isEmpty()
    }

    @Test
    fun `flags unknown budget scope without converting it`() {
        val profile = TravelQueryParser.analyze("Quiero viajar por menos de 800 euros")

        assertThat(profile.maximumBudget).isEqualTo(800.0)
        assertThat(profile.budgetScope).isNotEqualTo(BudgetScope.PER_NIGHT)
        assertThat(profile.limitations).anyMatch { it.contains("no se convertirá automáticamente") }
    }

    @Test
    fun `parses Spanish date ranges`() {
        val range = TravelQueryParser.parseExactDates("Quiero ir del 10 al 15 de julio de 2027")

        assertThat(range).isNotNull
        assertThat(range?.start).isEqualTo(LocalDate.of(2027, 7, 10))
        assertThat(range?.end).isEqualTo(LocalDate.of(2027, 7, 15))
    }

    @Test
    fun `detects exclusions and travel intent flags`() {
        val profile = TravelQueryParser.analyze("Quiero evitar playa, comparar destinos de montaña con vuelos desde Madrid")

        assertThat(profile.excludedPreferences).contains("playa")
        assertThat(profile.preferences).contains("montaña")
        assertThat(profile.comparisonRequested).isTrue()
        assertThat(profile.mentionsFlights).isTrue()
    }

    @Test
    fun `single traveler and pet requests are detected`() {
        val profile = TravelQueryParser.analyze("Viajo solo con mi perro y busco alojamiento")

        assertThat(profile.adults).isEqualTo(1)
        assertThat(profile.travelingWithPets).isTrue()
        assertThat(profile.limitations).anyMatch { it.contains("mascotas") }
        assertThat(profile.limitations).noneMatch { it.contains("fechas", ignoreCase = true) }
    }

    @Test
    fun `does not report default travelers when the user did not specify them`() {
        val profile = TravelQueryParser.analyze("Hotel económico con piscina en Madrid")

        assertThat(profile.travelersSpecified).isFalse()
        assertThat(profile.detectedFilters).noneMatch { it.startsWith("Viajeros:") }
        assertThat(profile.promptHints()).doesNotContainKey("adultos")
    }
}

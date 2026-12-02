package com.example.service

import com.example.model.Destination
import com.example.model.RecommendationMode
import com.example.model.TravelRecommendationCriteria
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class LocalRecommendationEngineTest {
    private lateinit var engine: LocalRecommendationEngine
    private lateinit var catalog: List<Destination>

    @BeforeEach
    fun setUp() {
        engine = LocalRecommendationEngine()
        catalog = listOf(
            destination(1, "Barcelona", "España", "Ciudad costera con playas, arquitectura y vida nocturna.", 110.0),
            destination(2, "Sevilla", "España", "Ciudad histórica conocida por el flamenco y las tapas.", 90.0),
            destination(3, "París", "Francia", "Ciudad de ambiente romántico, arte, museos y alta gastronomía.", 300.0),
            destination(4, "Zúrich", "Suiza", "Montañas nevadas, estaciones de esquí y paisajes de invierno.", 350.0),
            destination(5, "Kyoto", "Japón", "Templos, tradición y gastronomía japonesa.", 180.0),
            destination(6, "Osaka", "Japón", "Mercados, cocina local y cultura urbana.", 160.0),
            destination(7, "Cancún", "México", "Playas de arena blanca y costa caribeña.", 210.0),
            destination(8, "Buenos Aires", "Argentina", "Gran ciudad de cultura, historia y gastronomía.", 140.0),
            destination(9, "Dubai", "Emiratos Árabes Unidos", "Metrópolis de lujo, arquitectura y compras.", 450.0),
            destination(10, "Bali", "Indonesia", "Isla tropical con playas, naturaleza y surf.", 80.0),
            destination(11, "Vancouver", "Canadá", "Ciudad costera entre océano, montañas y parques naturales.", 230.0),
        )
    }

    @Test
    fun `cheap beaches in Europe keep compatible European coastal destinations`() {
        val response = engine.recommend("Quiero playas baratas en Europa", catalog)

        assertThat(response.mode).isEqualTo(RecommendationMode.AI)
        assertThat(names(response)).containsExactly("Barcelona")
        assertThat(names(response)).doesNotContain("Cancún", "Bali", "Dubai", "Buenos Aires")
        assertThat(response.detectedFilters).contains("Continente: Europa", "Preferencia: costa o playa", "Presupuesto: económico")
    }

    @Test
    fun `winter mountain query prioritizes destinations with explicit winter evidence`() {
        val response = engine.recommend("Busco unas vacaciones de montaña en invierno", catalog)

        assertThat(names(response)).containsExactly("Zúrich")
        assertThat(response.detectedFilters).contains("Preferencia: montaña", "Estación: invierno")
    }

    @Test
    fun `Japan gastronomy query never leaves the requested country`() {
        val response = engine.recommend("Quiero viajar a Japón y conocer su gastronomía", catalog)

        assertThat(names(response)).containsExactlyInAnyOrder("Kyoto", "Osaka")
        assertThat(response.destinations).allMatch { it.country == "Japón" }
        assertThat(response.reasonsByDestination).hasSize(2)
    }

    @Test
    fun `romantic high budget query requires catalog evidence and high cost`() {
        val response = engine.recommend("Busco un destino romántico con presupuesto alto", catalog)

        assertThat(names(response)).containsExactly("París")
        assertThat(names(response)).doesNotContain("Dubai", "Bali")
    }

    @Test
    fun `Spanish coastal summer query excludes inland Spanish alternatives`() {
        val response = engine.recommend("Quiero un destino costero en España para verano", catalog)

        assertThat(names(response)).containsExactly("Barcelona")
        assertThat(names(response)).doesNotContain("Sevilla")
        assertThat(response.detectedFilters).contains("País: España", "Estación: verano")
    }

    @Test
    fun `young summer coastal Europe query respects every supported criterion`() {
        val response = engine.recommend(
            "Soy un joven de 22 años que quiere ir este verano a un sitio costero dentro de Europa y a buen precio",
            catalog,
        )

        assertThat(names(response)).containsExactly("Barcelona")
        assertThat(names(response)).doesNotContain("Buenos Aires", "Cancún", "Dubai")
        assertThat(response.limitations).contains("La edad se reconoce como contexto, pero el catálogo no clasifica destinos por edad.")
    }

    @Test
    fun `missing geography returns catalog alternatives with explicit mismatch`() {
        val response = engine.recommend("Quiero playas en Nueva Zelanda", catalog)

        assertThat(response.destinations).isNotEmpty
        assertThat(response.explanation).contains("alternativas más cercanas")
        assertThat(response.reasonsByDestination.values).allMatch { it.contains("no está") }
        assertThat(response.limitations).anyMatch { it.contains("ubicación solicitada") }
    }

    @Test
    fun `known country absent from catalog is disclosed on every alternative`() {
        val response = engine.recommend("Quiero viajar a Costa Rica", catalog)

        assertThat(response.destinations).isNotEmpty
        assertThat(response.detectedFilters).contains("País: Costa Rica")
        assertThat(response.reasonsByDestination.values).allMatch { it.contains("no está en el país solicitado") }
    }

    @Test
    fun `explicit maximum budget fallback reports over-budget alternatives`() {
        val response = engine.recommend("Quiero un destino costero en España hasta 100", catalog)

        assertThat(response.destinations).extracting<Double> { it.averageCost }.containsExactly(110.0)
        assertThat(response.reasonsByDestination.values.single()).contains("superior al máximo 100 EUR")
        assertThat(response.limitations).anyMatch { it.contains("Ningún destino coincide") }
    }

    @Test
    fun `maximum budget wording with de is interpreted deterministically`() {
        val response = engine.recommend("Playa en España con presupuesto máximo de 100 euros", catalog)

        assertThat(response.destinations).isNotEmpty
        assertThat(response.detectedFilters).contains("Presupuesto máximo: 100")
    }

    @Test
    fun `negative preferences remove destinations containing forbidden evidence`() {
        val response = engine.recommend("Quiero España sin vida nocturna", catalog)

        assertThat(names(response)).contains("Sevilla")
        assertThat(names(response)).doesNotContain("Barcelona")
        assertThat(response.detectedFilters).contains("Preferencia excluida: vida nocturna")
    }

    @Test
    fun `accessibility requirement never assumes missing catalog evidence`() {
        val response = engine.recommend("Necesito un destino accesible en España", catalog)

        assertThat(response.destinations).isEmpty()
        assertThat(response.limitations).contains("No hay destinos con evidencia explícita de accesibilidad en el catálogo.")
    }

    @Test
    fun `exact dates are recognized but not presented as destination availability`() {
        val response = engine.recommend("Playa en España del 2027-07-10 al 2027-07-15", catalog)

        assertThat(names(response)).containsExactly("Barcelona")
        assertThat(response.detectedFilters).contains("Fechas: 2027-07-10 a 2027-07-15")
        assertThat(response.limitations).contains(
            "Las fechas se validan para buscar alojamiento, pero el catálogo de destinos no contiene disponibilidad por fecha."
        )
    }

    @Test
    fun `structured criteria cap and order multiple compatible destinations`() {
        val response = engine.recommend(
            "gastronomía en Japón",
            catalog,
            TravelRecommendationCriteria(maximumResults = 2),
        )

        assertThat(names(response)).containsExactly("Kyoto", "Osaka")
    }

    private fun names(response: com.example.model.RecommendationSearchResponse): List<String?> {
        return response.destinations.map { it.name }
    }

    private fun destination(id: Long, name: String, country: String, description: String, averageCost: Double): Destination {
        return Destination(
            id = id,
            name = name,
            slug = name.lowercase().replace(" ", "-"),
            country = country,
            location = country,
            description = description,
            averageCost = averageCost,
            deleted = false,
        )
    }
}

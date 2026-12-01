package com.example.service

import com.example.model.Destination
import com.example.model.RecommendationMode
import com.example.model.RecommendationSearchResponse
import com.example.model.TravelRecommendationCriteria
import org.springframework.stereotype.Component
import java.text.Normalizer
import java.time.temporal.ChronoUnit

@Component
class LocalRecommendationEngine {

    fun recommend(query: String, destinations: List<Destination>): RecommendationSearchResponse {
        return recommend(query, destinations, TravelRecommendationCriteria())
    }

    fun recommend(
        query: String,
        destinations: List<Destination>,
        providedCriteria: TravelRecommendationCriteria,
    ): RecommendationSearchResponse {
        val criteria = mergeCriteria(inferCriteria(query), providedCriteria)
        validate(criteria)
        val excludedCountries = criteria.excludedCountries.map(::normalize).filter(String::isNotBlank).toSet()
        val excludedPreferences = criteria.excludedPreferences.map(::normalize).filter(String::isNotBlank)
        val candidates = destinations.filter { destination ->
            val text = destinationText(destination)
            destination.deleted != true &&
                normalize(destination.country) !in excludedCountries &&
                excludedPreferences.none { containsTerm(text, it) } &&
                (criteria.minimumAverageCost == null || destination.averageCost?.let { it >= criteria.minimumAverageCost } == true) &&
                (!criteria.accessibilityRequired || accessibilityTerms.any { containsTerm(text, it) }) &&
                (!criteria.travelingWithPets || petTerms.any { containsTerm(text, it) })
        }
        val augmentedQuery = buildList {
            add(query)
            addAll(criteria.preferences)
            criteria.maximumAverageCost?.takeIf { criteria.currency == "EUR" }?.let { add("hasta $it") }
        }.joinToString(" ").trim()
        val result = recommendInternal(augmentedQuery, candidates)
        val criteriaLabels = buildList {
            criteria.minimumAverageCost?.let { add("Coste medio mínimo: ${formatCost(it)} ${criteria.currency}") }
            criteria.maximumAverageCost?.let { add("Coste medio máximo: ${formatCost(it)} ${criteria.currency}") }
            criteria.excludedCountries.forEach { add("País excluido: $it") }
            criteria.excludedPreferences.forEach { add("Preferencia excluida: $it") }
            if (criteria.accessibilityRequired) add("Accesibilidad requerida")
            if (criteria.travelingWithPets) add("Viaje con mascotas")
            if (criteria.startDate != null && criteria.endDate != null) add("Fechas: ${criteria.startDate} a ${criteria.endDate}")
        }
        val criteriaLimitations = buildList {
            if (criteria.startDate != null) {
                add("Las fechas se validan para buscar alojamiento, pero el catálogo de destinos no contiene disponibilidad por fecha.")
            }
            if (criteria.currency != "EUR") {
                add("Los costes medios del catálogo no se convierten de EUR a ${criteria.currency}.")
            }
            if (criteria.accessibilityRequired && candidates.isEmpty()) {
                add("No hay destinos con evidencia explícita de accesibilidad en el catálogo.")
            }
            if (criteria.travelingWithPets && candidates.isEmpty()) {
                add("No hay destinos con evidencia explícita de admisión de mascotas en el catálogo.")
            }
        }
        return result.copy(
            destinations = result.destinations.take(criteria.maximumResults),
            detectedFilters = (result.detectedFilters + criteriaLabels).distinct(),
            limitations = (result.limitations + criteriaLimitations).distinct(),
        )
    }

    private fun recommendInternal(query: String, destinations: List<Destination>): RecommendationSearchResponse {
        val activeDestinations = destinations.filter { it.deleted != true }
        if (activeDestinations.isEmpty()) {
            return RecommendationSearchResponse(
                destinations = emptyList(),
                explanation = "No hay destinos activos disponibles en el catálogo.",
            )
        }

        val intent = analyze(query, activeDestinations)
        if (intent.normalizedQuery.isBlank()) {
            return RecommendationSearchResponse(
                destinations = activeDestinations.sortedBy { normalize(it.name) },
                explanation = "Mostrando todos los destinos disponibles en el catálogo.",
                detectedFilters = emptyList(),
            )
        }

        val geographicallyValid = activeDestinations.filter { destination ->
            val country = normalize(destination.country)
            val countryMatches = intent.countries.isEmpty() || country in intent.countries
            val continentMatches = intent.continents.isEmpty() ||
                continentsFor(destination.country).any { it in intent.continents }
            countryMatches && continentMatches
        }

        if (geographicallyValid.isEmpty() && (intent.countries.isNotEmpty() || intent.continents.isNotEmpty())) {
            return RecommendationSearchResponse(
                destinations = emptyList(),
                explanation = "El catálogo no contiene destinos que coincidan con la ubicación solicitada. Prueba con otro país o continente.",
                detectedFilters = intent.labels,
                limitations = intent.limitations,
            )
        }

        val thresholds = costThresholds(geographicallyValid)
        var scored = geographicallyValid.map { score(it, intent, thresholds) }.filter { it.score > 0 }

        if (intent.facets.isNotEmpty() && scored.any { it.facetMatches > 0 }) {
            val bestCoverage = scored.maxOf { it.facetMatches }
            scored = scored.filter { it.facetMatches == bestCoverage }
        }
        if (intent.maximumCost != null) {
            scored = scored.filter { it.budgetMatches }
            if (scored.isEmpty()) {
                return RecommendationSearchResponse(
                    destinations = emptyList(),
                    explanation = "No hay destinos que combinen los criterios solicitados con el presupuesto máximo indicado. Puedes ampliar el presupuesto o quitar algún filtro.",
                    detectedFilters = intent.labels,
                    limitations = intent.limitations,
                )
            }
        } else if (intent.hasBudgetFilter && scored.any { it.budgetMatches }) {
            scored = scored.filter { it.budgetMatches }
        }
        if (intent.seasons.isNotEmpty() && scored.any { it.seasonMatches }) {
            scored = scored.filter { it.seasonMatches }
        }
        if (intent.travelerTypes.isNotEmpty() && scored.any { it.travelerMatches }) {
            scored = scored.filter { it.travelerMatches }
        }
        if (intent.activities.isNotEmpty() && scored.any { it.activityMatches > 0 }) {
            val bestCoverage = scored.maxOf { it.activityMatches }
            scored = scored.filter { it.activityMatches == bestCoverage }
        }

        val selected = scored.sortedWith(
            compareByDescending<ScoredDestination> { it.completeMatch }
                .thenByDescending { it.coveredDimensions }
                .thenByDescending { it.score }
                .thenBy { normalize(it.destination.name) }
        ).take(5)

        if (selected.isEmpty()) {
            return RecommendationSearchResponse(
                destinations = emptyList(),
                explanation = "No hay destinos con datos verificables que coincidan con la búsqueda. Prueba a quitar algún filtro o usar términos más generales.",
                detectedFilters = intent.labels,
                limitations = intent.limitations,
            )
        }

        val completeMatches = selected.count { it.completeMatch }
        val explanation = if (completeMatches > 0) {
            "He encontrado $completeMatches ${if (completeMatches == 1) "destino" else "destinos"} que cumple los criterios verificables del catálogo."
        } else {
            "No hay una coincidencia completa con todos los criterios. Estas son las alternativas más cercanas basadas en datos reales del catálogo."
        }

        return RecommendationSearchResponse(
            destinations = selected.map { it.destination },
            explanation = explanation,
            mode = RecommendationMode.DEMO,
            detectedFilters = intent.labels,
            reasonsByDestination = selected.associate { keyFor(it.destination) to it.reason },
            limitations = intent.limitations,
        )
    }

    private fun validate(criteria: TravelRecommendationCriteria) {
        require(criteria.minimumAverageCost == null || criteria.minimumAverageCost.isFinite() && criteria.minimumAverageCost >= 0) {
            "Minimum average cost must be a non-negative finite number"
        }
        require(criteria.maximumAverageCost == null || criteria.maximumAverageCost.isFinite() && criteria.maximumAverageCost >= 0) {
            "Maximum average cost must be a non-negative finite number"
        }
        require(
            criteria.minimumAverageCost == null ||
                criteria.maximumAverageCost == null ||
                criteria.minimumAverageCost <= criteria.maximumAverageCost
        ) { "Minimum average cost cannot exceed maximum average cost" }
        require(criteria.currency.matches(Regex("[A-Z]{3}"))) { "Currency must use a three-letter ISO code" }
        require((criteria.startDate == null) == (criteria.endDate == null)) { "Both travel dates must be provided together" }
        if (criteria.startDate != null && criteria.endDate != null) {
            require(criteria.endDate > criteria.startDate) { "End date must be after start date" }
            require(ChronoUnit.DAYS.between(criteria.startDate, criteria.endDate) <= 30) { "The trip cannot exceed 30 days" }
        }
        require(criteria.maximumResults in 1..5) { "Maximum results must be between 1 and 5" }
        require((criteria.preferences + criteria.excludedPreferences + criteria.excludedCountries).all { it.length <= 80 }) {
            "Criteria values cannot exceed 80 characters"
        }
    }

    private fun inferCriteria(query: String): TravelRecommendationCriteria {
        val normalized = normalize(query)
        val maximumCost = Regex(
            "(?:menos de|hasta|no mas de|maximo(?: de)?|presupuesto(?: maximo)?(?: de)?)\\s*(\\d{1,6}(?:[.,]\\d{1,2})?)"
        ).find(normalized)?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()
        val excludedPreferences = buildSet {
            (facetTerms.values + activityTerms.values).forEach { relatedTerms ->
                if (relatedTerms.any { term ->
                        containsTerm(normalized, "sin $term") ||
                            containsTerm(normalized, "evitar $term") ||
                            containsTerm(normalized, "no quiero $term")
                    }
                ) {
                    addAll(relatedTerms)
                }
            }
        }.toList()
        val dates = Regex("\\b\\d{4}-\\d{2}-\\d{2}\\b").findAll(query)
            .mapNotNull { runCatching { java.time.LocalDate.parse(it.value) }.getOrNull() }
            .take(2)
            .toList()
        val accessibilityRequired = listOf("accesible", "accesibilidad", "movilidad reducida", "silla de ruedas")
            .any { containsTerm(normalized, it) }
        val travelingWithPets = listOf("con mascota", "con mascotas", "pet friendly", "viajo con perro", "viajo con gato")
            .any { containsTerm(normalized, it) }
        val currency = when {
            "usd" in normalized || "dolar" in normalized || '$' in query -> "USD"
            "gbp" in normalized || "libra" in normalized -> "GBP"
            else -> "EUR"
        }
        return TravelRecommendationCriteria(
            maximumAverageCost = maximumCost,
            currency = currency,
            startDate = dates.getOrNull(0).takeIf { dates.size == 2 },
            endDate = dates.getOrNull(1).takeIf { dates.size == 2 },
            excludedPreferences = excludedPreferences,
            accessibilityRequired = accessibilityRequired,
            travelingWithPets = travelingWithPets,
        )
    }

    private fun mergeCriteria(
        inferred: TravelRecommendationCriteria,
        provided: TravelRecommendationCriteria,
    ): TravelRecommendationCriteria {
        return TravelRecommendationCriteria(
            minimumAverageCost = provided.minimumAverageCost ?: inferred.minimumAverageCost,
            maximumAverageCost = provided.maximumAverageCost ?: inferred.maximumAverageCost,
            currency = provided.currency.takeUnless { it == "EUR" && inferred.currency != "EUR" } ?: inferred.currency,
            startDate = provided.startDate ?: inferred.startDate,
            endDate = provided.endDate ?: inferred.endDate,
            preferences = (inferred.preferences + provided.preferences).distinct(),
            excludedPreferences = (inferred.excludedPreferences + provided.excludedPreferences).distinct(),
            excludedCountries = (inferred.excludedCountries + provided.excludedCountries).distinct(),
            accessibilityRequired = inferred.accessibilityRequired || provided.accessibilityRequired,
            travelingWithPets = inferred.travelingWithPets || provided.travelingWithPets,
            maximumResults = provided.maximumResults,
        )
    }

    private fun destinationText(destination: Destination): String {
        return normalize(
            listOfNotNull(
                destination.name,
                destination.country,
                destination.location,
                destination.description,
                destination.popularAttractions,
            ).plus(destination.pointsOfInterest).joinToString(" ")
        )
    }

    fun keyFor(destination: Destination): String {
        return destination.id?.toString()
            ?: destination.slug?.takeIf { it.isNotBlank() }
            ?: normalize(destination.name)
    }

    private fun analyze(query: String, destinations: List<Destination>): QueryIntent {
        val normalizedQuery = normalize(query)
        val catalogCountries = destinations.mapNotNull { it.country }.map(::normalize)
        val matchedCountryAliases = (catalogCountries + countryAliasGroups.keys)
            .distinct()
            .filter { it.isNotBlank() && containsTerm(normalizedQuery, it) }
        val countries = matchedCountryAliases.flatMap { countryAliasGroups[it].orEmpty().ifEmpty { setOf(it) } }.toSet()
        val continents = continentAliases.mapNotNull { (alias, continent) ->
            continent.takeIf { containsTerm(normalizedQuery, alias) }
        }.toSet()
        val facets = facetTerms.mapNotNull { (facet, terms) ->
            facet.takeIf { terms.any { containsTerm(normalizedQuery, it) } }
        }.toSet()
        val seasons = seasonTerms.mapNotNull { (season, terms) ->
            season.takeIf { terms.any { containsTerm(normalizedQuery, it) } }
        }.toSet()
        val activities = activityTerms.mapNotNull { (activity, terms) ->
            activity.takeIf { terms.any { containsTerm(normalizedQuery, it) } }
        }.toSet()

        val detectedAge = Regex("(?:tengo|de)\\s+(\\d{1,2})\\s+anos?").find(normalizedQuery)
            ?.groupValues?.get(1)?.toIntOrNull()
        val travelerTypes = travelerTerms.mapNotNull { (type, terms) ->
            type.takeIf { terms.any { containsTerm(normalizedQuery, it) } }
        }.toMutableSet()
        if (detectedAge != null && detectedAge < 30) travelerTypes += TravelerType.YOUNG

        val duration = Regex("(\\d{1,2})\\s*(dias?|semanas?)").find(normalizedQuery)?.value
        val maximumCost = Regex("(?:menos de|hasta|no mas de|maximo(?: de)?|presupuesto(?: maximo)?(?: de)?)\\s*(\\d{1,6}(?:[.,]\\d{1,2})?)")
            .find(normalizedQuery)?.groupValues?.get(1)?.toDoubleOrNull()
        val budget = when {
            maximumCost != null -> Budget.MAXIMUM
            economicTerms.any { containsTerm(normalizedQuery, it) } -> Budget.ECONOMIC
            highBudgetTerms.any { containsTerm(normalizedQuery, it) } -> Budget.HIGH
            mediumBudgetTerms.any { containsTerm(normalizedQuery, it) } -> Budget.MEDIUM
            else -> null
        }

        val labels = linkedSetOf<String>()
        matchedCountryAliases.forEach { country ->
            val equivalentCountries = countryAliasGroups[country].orEmpty().ifEmpty { setOf(country) }
            val displayName = destinations.firstOrNull { normalize(it.country) in equivalentCountries }?.country
                ?: countryDisplayNames[country]
                ?: country.split(' ').joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
            labels += "País: $displayName"
        }
        continents.forEach { labels += "Continente: ${it.label}" }
        facets.forEach { labels += "Preferencia: ${it.label}" }
        budget?.let {
            labels += if (maximumCost != null) "Presupuesto máximo: ${maximumCost.toInt()}" else "Presupuesto: ${it.label}"
        }
        seasons.forEach { labels += "Estación: ${it.label}" }
        travelerTypes.forEach { labels += "Viajero: ${it.label}" }
        detectedAge?.let { labels += "Edad: $it años" }
        duration?.let { labels += "Duración: $it" }
        activities.forEach { labels += "Interés: ${it.label}" }

        val limitations = mutableListOf<String>()
        if (detectedAge != null) {
            limitations += "La edad se reconoce como contexto, pero el catálogo no clasifica destinos por edad."
        }
        if (duration != null) {
            limitations += "La duración se reconoce, pero el catálogo no contiene una estancia recomendada verificable."
        }

        return QueryIntent(
            normalizedQuery = normalizedQuery,
            countries = countries,
            continents = continents,
            facets = facets,
            budget = budget,
            maximumCost = maximumCost,
            seasons = seasons,
            travelerTypes = travelerTypes,
            activities = activities,
            labels = labels.toList(),
            limitations = limitations,
        )
    }

    private fun score(destination: Destination, intent: QueryIntent, thresholds: CostThresholds): ScoredDestination {
        val profile = profile(destination)
        var score = 0
        var coveredDimensions = 0
        val reasons = mutableListOf<String>()

        if (intent.countries.isNotEmpty() && profile.country in intent.countries) {
            score += 100
            coveredDimensions++
            reasons += "está en ${destination.country}"
        }
        if (intent.continents.isNotEmpty() && profile.continents.any { it in intent.continents }) {
            score += 60
            coveredDimensions++
            reasons += "pertenece a ${profile.continents.first { it in intent.continents }.label}"
        }

        val matchedFacets = intent.facets.filter { it in profile.facets }
        if (matchedFacets.isNotEmpty()) {
            score += matchedFacets.size * 25
            coveredDimensions++
            reasons += "el catálogo menciona ${matchedFacets.joinToString { it.label }}"
        }

        val budgetMatches = budgetMatches(destination.averageCost, intent, thresholds)
        if (budgetMatches) {
            score += 20
            coveredDimensions++
            reasons += "su coste medio registrado (${formatCost(destination.averageCost)}) encaja con el presupuesto"
        }

        val seasonMatches = intent.seasons.any { it in profile.seasons }
        if (seasonMatches) {
            score += 12
            coveredDimensions++
            reasons += "hay evidencia en el catálogo compatible con ${intent.seasons.first { it in profile.seasons }.label}"
        }

        val travelerMatches = intent.travelerTypes.any { it in profile.travelerTypes }
        if (travelerMatches) {
            score += 8
            coveredDimensions++
            reasons += "incluye opciones afines a ${intent.travelerTypes.first { it in profile.travelerTypes }.label}"
        }

        val matchedActivities = intent.activities.filter { it in profile.activities }
        if (matchedActivities.isNotEmpty()) {
            score += matchedActivities.size * 10
            coveredDimensions++
            reasons += "ofrece ${matchedActivities.joinToString { it.label }} según su descripción"
        }

        val textMatches = significantWords(intent.normalizedQuery).count { containsTerm(profile.text, it) }.coerceAtMost(3)
        if (textMatches > 0) {
            score += textMatches * 4
            if (coveredDimensions == 0) coveredDimensions++
        }

        val supportedChecks = listOfNotNull(
            intent.facets.takeIf { it.isNotEmpty() }?.let { matchedFacets.size == it.size },
            true.takeIf { intent.hasBudgetFilter }?.let { budgetMatches },
            intent.seasons.takeIf { it.isNotEmpty() }?.let { seasons -> seasons.any { it in profile.seasons } },
            intent.travelerTypes.takeIf { it.isNotEmpty() }?.let { types -> types.any { it in profile.travelerTypes } },
            intent.activities.takeIf { it.isNotEmpty() }?.let { activities -> matchedActivities.size == activities.size },
        )
        val completeMatch = supportedChecks.isNotEmpty() && supportedChecks.all { it }
        val reason = if (reasons.isEmpty()) {
            "coincide con términos presentes en los datos del destino"
        } else {
            reasons.joinToString(prefix = "Se recomienda porque ", separator = "; ", postfix = ".")
        }

        return ScoredDestination(
            destination = destination,
            score = score,
            coveredDimensions = coveredDimensions,
            facetMatches = matchedFacets.size,
            activityMatches = matchedActivities.size,
            budgetMatches = budgetMatches,
            seasonMatches = seasonMatches,
            travelerMatches = travelerMatches,
            completeMatch = completeMatch,
            reason = reason,
        )
    }

    private fun profile(destination: Destination): DestinationProfile {
        val points = destination.pointsOfInterest + validatedLegacyPoints(destination.popularAttractions)
        val text = normalize(
            listOfNotNull(destination.name, destination.slug, destination.country, destination.location, destination.description)
                .plus(points)
                .joinToString(" ")
        )
        return DestinationProfile(
            text = text,
            country = normalize(destination.country),
            continents = continentsFor(destination.country),
            facets = facetTerms.filterValues { terms -> terms.any { containsTerm(text, it) } }.keys,
            seasons = seasonEvidence.filterValues { terms -> terms.any { containsTerm(text, it) } }.keys,
            travelerTypes = travelerEvidence.filterValues { terms -> terms.any { containsTerm(text, it) } }.keys,
            activities = activityTerms.filterValues { terms -> terms.any { containsTerm(text, it) } }.keys,
        )
    }

    private fun validatedLegacyPoints(raw: String?): List<String> {
        return raw.orEmpty().split(Regex("[\\n,;|]+"))
            .map { it.trim() }
            .filter { point ->
                point.length in 3..80 && point.count { it.isLetter() } >= 3 && point.toSet().size > 2
            }
    }

    private fun budgetMatches(cost: Double?, intent: QueryIntent, thresholds: CostThresholds): Boolean {
        if (!intent.hasBudgetFilter || cost == null) return false
        intent.maximumCost?.let { return cost <= it }
        return when (intent.budget) {
            Budget.ECONOMIC -> thresholds.low != null && cost <= thresholds.low
            Budget.MEDIUM -> thresholds.low != null && thresholds.high != null && cost > thresholds.low && cost < thresholds.high
            Budget.HIGH -> thresholds.high != null && cost >= thresholds.high
            else -> false
        }
    }

    private fun costThresholds(destinations: List<Destination>): CostThresholds {
        val costs = destinations.mapNotNull { it.averageCost }.sorted()
        if (costs.isEmpty()) return CostThresholds(null, null)
        return CostThresholds(
            low = costs[(costs.lastIndex / 3).coerceAtLeast(0)],
            high = costs[((costs.lastIndex * 2) / 3).coerceAtLeast(0)],
        )
    }

    private fun continentsFor(country: String?): Set<Continent> {
        return countryContinents[normalize(country)].orEmpty()
    }

    private fun significantWords(query: String): Set<String> {
        return query.split(' ').filter { it.length > 2 && it !in stopWords && it.toIntOrNull() == null }.toSet()
    }

    private fun containsTerm(text: String, term: String): Boolean {
        val normalizedTerm = normalize(term)
        return " $text ".contains(" $normalizedTerm ")
    }

    private fun normalize(value: String?): String {
        return Normalizer.normalize(value.orEmpty().lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace('ñ', 'n')
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")
    }

    private fun formatCost(cost: Double?): String {
        if (cost == null) return "sin dato"
        return if (cost % 1.0 == 0.0) cost.toInt().toString() else "%.2f".format(cost)
    }

    private data class QueryIntent(
        val normalizedQuery: String,
        val countries: Set<String>,
        val continents: Set<Continent>,
        val facets: Set<Facet>,
        val budget: Budget?,
        val maximumCost: Double?,
        val seasons: Set<Season>,
        val travelerTypes: Set<TravelerType>,
        val activities: Set<Activity>,
        val labels: List<String>,
        val limitations: List<String>,
    ) {
        val hasBudgetFilter: Boolean get() = budget != null || maximumCost != null
    }

    private data class DestinationProfile(
        val text: String,
        val country: String,
        val continents: Set<Continent>,
        val facets: Set<Facet>,
        val seasons: Set<Season>,
        val travelerTypes: Set<TravelerType>,
        val activities: Set<Activity>,
    )

    private data class ScoredDestination(
        val destination: Destination,
        val score: Int,
        val coveredDimensions: Int,
        val facetMatches: Int,
        val activityMatches: Int,
        val budgetMatches: Boolean,
        val seasonMatches: Boolean,
        val travelerMatches: Boolean,
        val completeMatch: Boolean,
        val reason: String,
    )

    private data class CostThresholds(val low: Double?, val high: Double?)

    private enum class Budget(val label: String) { ECONOMIC("económico"), MEDIUM("medio"), HIGH("alto"), MAXIMUM("máximo indicado") }
    private enum class Continent(val label: String) { EUROPE("Europa"), ASIA("Asia"), AFRICA("África"), NORTH_AMERICA("Norteamérica"), SOUTH_AMERICA("Sudamérica"), OCEANIA("Oceanía") }
    private enum class Facet(val label: String) { BEACH("costa o playa"), MOUNTAIN("montaña"), CITY("ciudad"), NATURE("naturaleza"), GASTRONOMY("gastronomía"), ROMANTIC("ambiente romántico") }
    private enum class Season(val label: String) { SUMMER("verano"), WINTER("invierno"), SPRING("primavera"), AUTUMN("otoño") }
    private enum class TravelerType(val label: String) { YOUNG("viajeros jóvenes"), COUPLE("parejas"), FAMILY("familias"), SENIOR("viajeros sénior"), SOLO("viajes en solitario") }
    private enum class Activity(val label: String) { CULTURE("cultura"), HISTORY("historia"), MUSEUMS("museos"), NIGHTLIFE("vida nocturna"), ADVENTURE("aventura"), HIKING("senderismo"), SURF("surf"), RELAX("relax") }

    private val facetTerms = mapOf(
        Facet.BEACH to setOf("playa", "playas", "costa", "costero", "costera", "mar", "oceano", "isla", "calas", "litoral"),
        Facet.MOUNTAIN to setOf("montana", "montanas", "sierra", "alpes", "andes", "volcan", "volcanes", "esqui", "ski"),
        Facet.CITY to setOf("ciudad", "urbano", "urbana", "metropoli", "capital", "arquitectura"),
        Facet.NATURE to setOf("naturaleza", "natural", "parque", "bosque", "selva", "safari", "fiordo", "cascada", "lago", "aurora", "paisaje"),
        Facet.GASTRONOMY to setOf("gastronomia", "gastronomico", "gastronomica", "comida", "cocina", "tapas", "vino", "cafe", "mercado", "culinario", "culinaria"),
        Facet.ROMANTIC to setOf("romantico", "romantica", "romance", "pareja", "luna de miel", "amor"),
    )
    private val seasonTerms = mapOf(
        Season.SUMMER to setOf("verano", "estival"),
        Season.WINTER to setOf("invierno", "invernal"),
        Season.SPRING to setOf("primavera"),
        Season.AUTUMN to setOf("otono"),
    )
    private val seasonEvidence = mapOf(
        Season.SUMMER to facetTerms.getValue(Facet.BEACH) + setOf("soleado", "soleada", "verano"),
        Season.WINTER to setOf("nieve", "nevado", "nevada", "esqui", "ski", "aurora", "invierno"),
        Season.SPRING to setOf("flores", "floral", "jardin", "jardines", "primavera"),
        Season.AUTUMN to setOf("otono", "bosque", "vino", "vinedo", "vinedos"),
    )
    private val travelerTerms = mapOf(
        TravelerType.YOUNG to setOf("joven", "jovenes", "universitario", "universitarios"),
        TravelerType.COUPLE to setOf("pareja", "parejas", "luna de miel", "romantico", "romantica"),
        TravelerType.FAMILY to setOf("familia", "familiar", "ninos", "ninas"),
        TravelerType.SENIOR to setOf("senior", "jubilado", "jubilados", "mayores"),
        TravelerType.SOLO to setOf("solo", "sola", "solitario", "solitaria"),
    )
    private val travelerEvidence = mapOf(
        TravelerType.YOUNG to setOf("vida nocturna", "aventura", "surf", "festival"),
        TravelerType.COUPLE to facetTerms.getValue(Facet.ROMANTIC),
        TravelerType.FAMILY to setOf("familiar", "familia", "ninos", "parque tematico"),
        TravelerType.SENIOR to setOf("accesible", "tranquilo", "tranquila"),
        TravelerType.SOLO to setOf("seguro", "segura", "mochilero", "mochilera"),
    )
    private val activityTerms = mapOf(
        Activity.CULTURE to setOf("cultura", "cultural", "arte", "tradicion", "tradiciones"),
        Activity.HISTORY to setOf("historia", "historico", "historica", "ruinas", "monumento", "monumentos"),
        Activity.MUSEUMS to setOf("museo", "museos", "galeria", "galerias"),
        Activity.NIGHTLIFE to setOf("vida nocturna", "fiesta", "discoteca", "bares"),
        Activity.ADVENTURE to setOf("aventura", "rafting", "escalada", "buceo"),
        Activity.HIKING to setOf("senderismo", "rutas", "trekking"),
        Activity.SURF to setOf("surf", "surfear"),
        Activity.RELAX to setOf("relax", "descanso", "tranquilo", "tranquila", "spa"),
    )
    private val economicTerms = setOf("barato", "barata", "baratos", "baratas", "economico", "economica", "buen precio", "poco presupuesto", "low cost")
    private val mediumBudgetTerms = setOf("presupuesto medio", "precio medio", "moderado", "moderada")
    private val highBudgetTerms = setOf("presupuesto alto", "alto presupuesto", "lujo", "premium", "sin limite")
    private val accessibilityTerms = setOf("accesible", "accesibilidad", "movilidad reducida", "silla de ruedas")
    private val petTerms = setOf("mascotas", "admite mascotas", "pet friendly")
    private val continentAliases = mapOf(
        "europa" to Continent.EUROPE,
        "europeo" to Continent.EUROPE,
        "europea" to Continent.EUROPE,
        "asia" to Continent.ASIA,
        "asiatico" to Continent.ASIA,
        "asiatica" to Continent.ASIA,
        "africa" to Continent.AFRICA,
        "africano" to Continent.AFRICA,
        "africana" to Continent.AFRICA,
        "norteamerica" to Continent.NORTH_AMERICA,
        "america del norte" to Continent.NORTH_AMERICA,
        "sudamerica" to Continent.SOUTH_AMERICA,
        "america del sur" to Continent.SOUTH_AMERICA,
        "oceania" to Continent.OCEANIA,
    )
    private val countryContinents = buildMap<String, Set<Continent>> {
        fun add(continent: Continent, vararg countries: String) = countries.forEach { put(normalize(it), setOf(continent)) }
        add(Continent.EUROPE, "España", "Spain", "Francia", "France", "Italia", "Italy", "Portugal", "Alemania", "Germany", "Reino Unido", "United Kingdom", "Irlanda", "Ireland", "Países Bajos", "Netherlands", "Grecia", "Greece", "Croacia", "Croatia", "República Checa", "Czech Republic", "Czechia", "Hungría", "Hungary", "Austria", "Suiza", "Switzerland", "Noruega", "Norway", "Finlandia", "Finland", "Islandia", "Iceland", "Suecia", "Sweden", "Dinamarca", "Denmark", "Bélgica", "Belgium", "Polonia", "Poland")
        add(Continent.ASIA, "Japón", "Japan", "China", "Corea del Sur", "South Korea", "Tailandia", "Thailand", "Vietnam", "India", "Indonesia", "Singapur", "Singapore", "Maldivas", "Maldives", "Emiratos Árabes Unidos", "United Arab Emirates")
        add(Continent.AFRICA, "Egipto", "Egypt", "Marruecos", "Morocco", "Kenia", "Kenya", "Sudáfrica", "South Africa", "Ghana", "Nigeria", "Reunión", "Reunion")
        add(Continent.NORTH_AMERICA, "México", "Mexico", "Canadá", "Canada", "Estados Unidos", "United States", "Cuba", "Jamaica")
        add(Continent.SOUTH_AMERICA, "Argentina", "Brasil", "Brazil", "Colombia", "Chile", "Perú", "Peru", "Ecuador")
        add(Continent.OCEANIA, "Australia", "Nueva Zelanda", "New Zealand")
        put(normalize("Turquía"), setOf(Continent.EUROPE, Continent.ASIA))
        put(normalize("Turkey"), setOf(Continent.EUROPE, Continent.ASIA))
        put(normalize("Rusia"), setOf(Continent.EUROPE, Continent.ASIA))
        put(normalize("Russia"), setOf(Continent.EUROPE, Continent.ASIA))
    }
    private val countryAliasGroups = buildMap<String, Set<String>> {
        fun aliases(vararg names: String) {
            val normalized = names.map(::normalize).toSet()
            normalized.forEach { put(it, normalized) }
        }
        aliases("España", "Spain")
        aliases("Francia", "France")
        aliases("Italia", "Italy")
        aliases("Alemania", "Germany")
        aliases("Reino Unido", "United Kingdom")
        aliases("Irlanda", "Ireland")
        aliases("Países Bajos", "Netherlands")
        aliases("Grecia", "Greece")
        aliases("Croacia", "Croatia")
        aliases("República Checa", "Czech Republic", "Czechia")
        aliases("Hungría", "Hungary")
        aliases("Suiza", "Switzerland")
        aliases("Noruega", "Norway")
        aliases("Finlandia", "Finland")
        aliases("Islandia", "Iceland")
        aliases("Suecia", "Sweden")
        aliases("Dinamarca", "Denmark")
        aliases("Bélgica", "Belgium")
        aliases("Polonia", "Poland")
        aliases("Turquía", "Turkey")
        aliases("Rusia", "Russia")
        aliases("Japón", "Japan")
        aliases("Corea del Sur", "South Korea")
        aliases("Tailandia", "Thailand")
        aliases("Singapur", "Singapore")
        aliases("Maldivas", "Maldives")
        aliases("Emiratos Árabes Unidos", "United Arab Emirates", "UAE")
        aliases("Egipto", "Egypt")
        aliases("Marruecos", "Morocco")
        aliases("Kenia", "Kenya")
        aliases("Sudáfrica", "South Africa")
        aliases("Reunión", "Reunion")
        aliases("México", "Mexico")
        aliases("Canadá", "Canada")
        aliases("Estados Unidos", "United States", "USA")
        aliases("Brasil", "Brazil")
        aliases("Perú", "Peru")
        aliases("Nueva Zelanda", "New Zealand")
        aliases("Costa Rica")
    }
    private val countryDisplayNames = countryAliasGroups.flatMap { (_, aliases) ->
        val display = when {
            "espana" in aliases -> "España"
            "japon" in aliases -> "Japón"
            "mexico" in aliases -> "México"
            "nueva zelanda" in aliases -> "Nueva Zelanda"
            "costa rica" in aliases -> "Costa Rica"
            else -> aliases.first().split(' ').joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
        }
        aliases.map { it to display }
    }.toMap()
    private val stopWords = setOf("quiero", "busco", "viajar", "viaje", "vacaciones", "destino", "sitio", "lugar", "para", "con", "que", "una", "uno", "unos", "unas", "del", "las", "los", "por", "este", "esta", "dentro", "conocer", "soy", "tengo", "ir")
}

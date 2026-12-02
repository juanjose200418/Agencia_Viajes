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
                (!criteria.accessibilityRequired || accessibilityTerms.any { containsTerm(text, it) }) &&
                (!criteria.travelingWithPets || petTerms.any { containsTerm(text, it) })
        }
        val budgetScope = TravelQueryParser.parseBudget(query)?.scope
        val augmentedQuery = buildList {
            add(query)
            addAll(criteria.preferences)
            criteria.startDate?.let { add(TravelQueryParser.monthName(it.monthValue)) }
            criteria.minimumAverageCost?.takeIf { criteria.currency == "EUR" }?.let { add("desde $it euros") }
            criteria.maximumAverageCost?.takeIf { criteria.currency == "EUR" }?.let { add("hasta $it") }
        }.joinToString(" ").trim()
        val result = recommendInternal(augmentedQuery, candidates)
        val criteriaLabels = buildList {
            criteria.minimumAverageCost?.let { add("Coste medio mínimo: ${formatCost(it)} ${criteria.currency}") }
            criteria.maximumAverageCost?.let { add("Coste medio máximo: ${formatCost(it)} ${criteria.currency}") }
            if (budgetScope != null && budgetScope != BudgetScope.UNKNOWN &&
                (criteria.maximumAverageCost != null || criteria.minimumAverageCost != null)
            ) {
                add("Ámbito del presupuesto: ${budgetScope.label}")
            }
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

        val geographyRequested = intent.countries.isNotEmpty() || intent.continents.isNotEmpty()
        val candidatePool = geographicallyValid.ifEmpty { activeDestinations }
        val geographyFallback = geographyRequested && geographicallyValid.isEmpty()
        val thresholds = costThresholds(candidatePool)
        var scored = candidatePool.map { score(it, intent, thresholds) }

        if (intent.facets.isNotEmpty() && scored.any { it.facetMatches > 0 }) {
            val bestCoverage = scored.maxOf { it.facetMatches }
            scored = scored.filter { it.facetMatches == bestCoverage }
        }
        if (intent.maximumCost != null) {
            val withinBudget = scored.filter { it.budgetMatches }
            if (withinBudget.isNotEmpty()) scored = withinBudget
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
                .thenBy { it.budgetDeviation }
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
            mode = RecommendationMode.AI,
            detectedFilters = intent.labels,
            reasonsByDestination = selected.associate { keyFor(it.destination) to it.reason },
            limitations = buildList {
                addAll(intent.limitations)
                if (geographyFallback) {
                    add("No hay destinos en la ubicación solicitada; se muestran alternativas del catálogo y cada una indica esta diferencia.")
                }
                if (intent.hasBudgetFilter && selected.none { it.budgetMatches }) {
                    add("Ningún destino coincide con el presupuesto indicado; las alternativas explican la diferencia.")
                }
            },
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
        val budget = TravelQueryParser.parseBudget(query)
        val dates = TravelQueryParser.parseExactDates(query)
        val excludedPreferences = buildSet {
            (facetTerms.values + activityTerms.values + travelerTerms.values).forEach { relatedTerms ->
                if (relatedTerms.any { term ->
                        listOf("sin", "evitar", "no quiero", "no me interesa", "without", "avoid").any { prefix ->
                            containsTerm(normalized, "$prefix $term")
                        }
                    }
                ) {
                    addAll(relatedTerms)
                }
            }
        }.toList()
        val accessibilityRequired = accessibilityTerms.any { containsTerm(normalized, it) }
        val travelingWithPets = petTerms.any { containsTerm(normalized, it) }
        return TravelRecommendationCriteria(
            minimumAverageCost = budget?.minimum,
            maximumAverageCost = budget?.maximum,
            currency = budget?.currency ?: "EUR",
            startDate = dates?.start,
            endDate = dates?.end,
            excludedPreferences = excludedPreferences,
            accessibilityRequired = accessibilityRequired,
            travelingWithPets = travelingWithPets,
        )
    }

    fun explain(
        destination: Destination,
        query: String,
        catalog: List<Destination>,
    ): String {
        val criteria = inferCriteria(query)
        val enrichedQuery = buildList {
            add(query)
            criteria.startDate?.let { add(TravelQueryParser.monthName(it.monthValue)) }
        }.joinToString(" ").trim()
        val activeCatalog = catalog.filter { it.deleted != true }
        val intent = analyze(enrichedQuery, activeCatalog.ifEmpty { listOf(destination) })
        val scored = score(destination, intent, costThresholds(activeCatalog.ifEmpty { listOf(destination) }))
        val reason = scored.reason.ifBlank { "coincide con datos verificados del catálogo" }
        val costFact = destination.averageCost?.takeIf { !reason.contains("coste", ignoreCase = true) }?.let {
            " Coste medio orientativo del catálogo: ${formatCost(it)} EUR."
        }.orEmpty()
        return reason.replaceFirstChar(Char::uppercase) + costFact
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

        val duration = Regex("(\\d{1,2})\\s*(dias?|semanas?|days?|weeks?)").find(normalizedQuery)?.value
        val parsedBudget = TravelQueryParser.parseBudget(query)
        val maximumCost = parsedBudget?.maximum?.takeIf { parsedBudget.currency == "EUR" }
        val minimumCost = parsedBudget?.minimum?.takeIf { parsedBudget.currency == "EUR" }
        val budget = when {
            maximumCost != null || minimumCost != null -> Budget.MAXIMUM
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
            labels += when {
                maximumCost != null -> "Presupuesto máximo: ${maximumCost.toInt()}"
                minimumCost != null -> "Presupuesto mínimo: ${minimumCost.toInt()}"
                else -> "Presupuesto: ${it.label}"
            }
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
            minimumCost = minimumCost,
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
        val metRequirements = mutableListOf<String>()
        val unmetRequirements = mutableListOf<String>()

        if (intent.countries.isNotEmpty() && profile.country in intent.countries) {
            score += 100
            coveredDimensions++
            reasons += "está en ${destination.country}"
            metRequirements += "ubicación en ${destination.country}"
        } else if (intent.countries.isNotEmpty()) {
            unmetRequirements += "no está en el país solicitado"
        }
        if (intent.continents.isNotEmpty() && profile.continents.any { it in intent.continents }) {
            score += 60
            coveredDimensions++
            reasons += "pertenece a ${profile.continents.first { it in intent.continents }.label}"
            metRequirements += "ubicación en ${profile.continents.first { it in intent.continents }.label}"
        } else if (intent.continents.isNotEmpty()) {
            unmetRequirements += "no está en el continente solicitado"
        }

        val matchedFacets = intent.facets.filter { it in profile.facets }
        if (matchedFacets.isNotEmpty()) {
            score += matchedFacets.size * 25
            coveredDimensions++
            reasons += "el catálogo menciona ${matchedFacets.joinToString { it.label }}"
            metRequirements += matchedFacets.map { "preferencia ${it.label}" }
        }
        (intent.facets - matchedFacets.toSet()).forEach { unmetRequirements += "sin evidencia de ${it.label}" }

        val budgetMatches = budgetMatches(destination.averageCost, intent, thresholds)
        if (budgetMatches) {
            score += 20
            coveredDimensions++
            reasons += "su coste medio registrado (${formatCost(destination.averageCost)}) encaja con el presupuesto"
            metRequirements += "presupuesto compatible"
        } else if (intent.hasBudgetFilter) {
            unmetRequirements += when {
                destination.averageCost == null -> "coste medio no disponible"
                intent.maximumCost != null -> "coste medio ${formatCost(destination.averageCost)} EUR superior al máximo ${formatCost(intent.maximumCost)} EUR"
                intent.minimumCost != null -> "coste medio ${formatCost(destination.averageCost)} EUR inferior al mínimo ${formatCost(intent.minimumCost)} EUR"
                else -> "coste medio fuera del rango solicitado"
            }
        }

        val seasonMatches = intent.seasons.any { it in profile.seasons }
        if (seasonMatches) {
            score += 12
            coveredDimensions++
            reasons += "hay evidencia en el catálogo compatible con ${intent.seasons.first { it in profile.seasons }.label}"
            metRequirements += "temporada ${intent.seasons.first { it in profile.seasons }.label}"
        } else if (intent.seasons.isNotEmpty()) {
            unmetRequirements += "sin evidencia para ${intent.seasons.joinToString { it.label }}"
        }

        val travelerMatches = intent.travelerTypes.any { it in profile.travelerTypes }
        if (travelerMatches) {
            score += 8
            coveredDimensions++
            reasons += "incluye opciones afines a ${intent.travelerTypes.first { it in profile.travelerTypes }.label}"
            metRequirements += "perfil ${intent.travelerTypes.first { it in profile.travelerTypes }.label}"
        } else if (intent.travelerTypes.isNotEmpty()) {
            unmetRequirements += "sin evidencia específica para ${intent.travelerTypes.joinToString { it.label }}"
        }

        val matchedActivities = intent.activities.filter { it in profile.activities }
        if (matchedActivities.isNotEmpty()) {
            score += matchedActivities.size * 10
            coveredDimensions++
            reasons += "ofrece ${matchedActivities.joinToString { it.label }} según su descripción"
            metRequirements += matchedActivities.map { "interés ${it.label}" }
        }
        (intent.activities - matchedActivities.toSet()).forEach { unmetRequirements += "sin evidencia de ${it.label}" }

        val textMatches = significantWords(intent.normalizedQuery).count { containsTerm(profile.text, it) }.coerceAtMost(3)
        if (textMatches > 0) {
            score += textMatches * 4
            if (coveredDimensions == 0) coveredDimensions++
        }

        val supportedChecks = listOfNotNull(
            intent.countries.takeIf { it.isNotEmpty() }?.let { profile.country in it },
            intent.continents.takeIf { it.isNotEmpty() }?.let { requested -> profile.continents.any { it in requested } },
            intent.facets.takeIf { it.isNotEmpty() }?.let { matchedFacets.size == it.size },
            true.takeIf { intent.hasBudgetFilter }?.let { budgetMatches },
            intent.seasons.takeIf { it.isNotEmpty() }?.let { seasons -> seasons.any { it in profile.seasons } },
            intent.travelerTypes.takeIf { it.isNotEmpty() }?.let { types -> types.any { it in profile.travelerTypes } },
            intent.activities.takeIf { it.isNotEmpty() }?.let { activities -> matchedActivities.size == activities.size },
        )
        val completeMatch = supportedChecks.isNotEmpty() && supportedChecks.all { it }
        val reason = buildString {
            if (metRequirements.isNotEmpty()) append("Cumple: ${metRequirements.distinct().joinToString(", ")}.")
            else append("Es una alternativa existente del catálogo.")
            if (unmetRequirements.isNotEmpty()) append(" No cumple o no puede verificarse: ${unmetRequirements.distinct().joinToString(", ")}.")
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
            budgetDeviation = when {
                destination.averageCost == null -> Double.MAX_VALUE
                intent.maximumCost != null -> (destination.averageCost!! - intent.maximumCost).coerceAtLeast(0.0)
                intent.minimumCost != null -> (intent.minimumCost - destination.averageCost!!).coerceAtLeast(0.0)
                else -> 0.0
            },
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
        intent.minimumCost?.let { return cost >= it }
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
        val minimumCost: Double?,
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
        val budgetDeviation: Double,
    )

    private data class CostThresholds(val low: Double?, val high: Double?)

    private enum class Budget(val label: String) { ECONOMIC("económico"), MEDIUM("medio"), HIGH("alto"), MAXIMUM("máximo indicado") }
    private enum class Continent(val label: String) { EUROPE("Europa"), ASIA("Asia"), AFRICA("África"), NORTH_AMERICA("Norteamérica"), SOUTH_AMERICA("Sudamérica"), OCEANIA("Oceanía") }
    private enum class Facet(val label: String) { BEACH("costa o playa"), MOUNTAIN("montaña"), CITY("ciudad"), NATURE("naturaleza"), GASTRONOMY("gastronomía"), ROMANTIC("ambiente romántico") }
    private enum class Season(val label: String) { SUMMER("verano"), WINTER("invierno"), SPRING("primavera"), AUTUMN("otoño") }
    private enum class TravelerType(val label: String) { YOUNG("viajeros jóvenes"), COUPLE("parejas"), FAMILY("familias"), SENIOR("viajeros sénior"), SOLO("viajes en solitario") }
    private enum class Activity(val label: String) { CULTURE("cultura"), HISTORY("historia"), MUSEUMS("museos"), NIGHTLIFE("vida nocturna"), ADVENTURE("aventura"), HIKING("senderismo"), SURF("surf"), RELAX("relax") }

    private val facetTerms = mapOf(
        Facet.BEACH to setOf("playa", "playas", "costa", "costero", "costera", "mar", "oceano", "isla", "calas", "litoral", "beach", "coast", "sea", "island"),
        Facet.MOUNTAIN to setOf("montana", "montanas", "sierra", "alpes", "andes", "volcan", "volcanes", "esqui", "ski", "mountain", "mountains"),
        Facet.CITY to setOf("ciudad", "urbano", "urbana", "metropoli", "capital", "arquitectura", "city", "urban"),
        Facet.NATURE to setOf("naturaleza", "natural", "parque", "bosque", "selva", "safari", "fiordo", "cascada", "lago", "aurora", "paisaje", "nature", "forest", "lake", "waterfall"),
        Facet.GASTRONOMY to setOf("gastronomia", "gastronomico", "gastronomica", "comida", "cocina", "tapas", "vino", "cafe", "mercado", "culinario", "culinaria", "food", "cuisine", "wine", "gastronomy"),
        Facet.ROMANTIC to setOf("romantico", "romantica", "romance", "pareja", "luna de miel", "amor", "romantic", "honeymoon"),
    )
    private val seasonTerms = mapOf(
        Season.SUMMER to setOf("verano", "estival", "junio", "julio", "agosto", "summer", "june", "july", "august"),
        Season.WINTER to setOf("invierno", "invernal", "diciembre", "enero", "febrero", "winter", "december", "january", "february"),
        Season.SPRING to setOf("primavera", "marzo", "abril", "mayo", "spring", "march", "april", "may"),
        Season.AUTUMN to setOf("otono", "septiembre", "octubre", "noviembre", "autumn", "fall", "september", "october", "november"),
    )
    private val seasonEvidence = mapOf(
        Season.SUMMER to facetTerms.getValue(Facet.BEACH) + setOf("soleado", "soleada", "verano", "summer"),
        Season.WINTER to setOf("nieve", "nevado", "nevada", "esqui", "ski", "aurora", "invierno", "winter", "snow"),
        Season.SPRING to setOf("flores", "floral", "jardin", "jardines", "primavera", "spring", "blossom"),
        Season.AUTUMN to setOf("otono", "bosque", "vino", "vinedo", "vinedos", "autumn", "fall"),
    )
    private val travelerTerms = mapOf(
        TravelerType.YOUNG to setOf("joven", "jovenes", "universitario", "universitarios", "young", "students"),
        TravelerType.COUPLE to setOf("pareja", "parejas", "luna de miel", "romantico", "romantica", "couple", "couples"),
        TravelerType.FAMILY to setOf("familia", "familiar", "ninos", "ninas", "family", "kids", "children"),
        TravelerType.SENIOR to setOf("senior", "jubilado", "jubilados", "mayores", "retired"),
        TravelerType.SOLO to setOf("viajo solo", "viajo sola", "solitario", "solitaria", "solo traveler", "solo trip"),
    )
    private val travelerEvidence = mapOf(
        TravelerType.YOUNG to setOf("vida nocturna", "aventura", "surf", "festival", "nightlife", "adventure"),
        TravelerType.COUPLE to facetTerms.getValue(Facet.ROMANTIC),
        TravelerType.FAMILY to setOf("familiar", "familia", "ninos", "parque tematico", "family", "theme park"),
        TravelerType.SENIOR to setOf("accesible", "tranquilo", "tranquila", "accessible", "quiet"),
        TravelerType.SOLO to setOf("seguro", "segura", "mochilero", "mochilera", "safe", "backpacker"),
    )
    private val activityTerms = mapOf(
        Activity.CULTURE to setOf("cultura", "cultural", "arte", "tradicion", "tradiciones", "culture", "art"),
        Activity.HISTORY to setOf("historia", "historico", "historica", "ruinas", "monumento", "monumentos", "history", "historic", "ruins"),
        Activity.MUSEUMS to setOf("museo", "museos", "galeria", "galerias", "museum", "museums", "gallery"),
        Activity.NIGHTLIFE to setOf("vida nocturna", "fiesta", "discoteca", "bares", "nightlife", "party", "bars"),
        Activity.ADVENTURE to setOf("aventura", "rafting", "escalada", "buceo", "adventure", "diving", "climbing"),
        Activity.HIKING to setOf("senderismo", "rutas", "trekking", "hiking", "trails"),
        Activity.SURF to setOf("surf", "surfear", "surfing"),
        Activity.RELAX to setOf("relax", "descanso", "tranquilo", "tranquila", "spa", "relaxation", "quiet"),
    )
    private val economicTerms = setOf(
        "barato", "barata", "baratos", "baratas", "economico", "economica", "buen precio",
        "poco presupuesto", "low cost", "cheap", "budget", "affordable",
    )
    private val mediumBudgetTerms = setOf("presupuesto medio", "precio medio", "moderado", "moderada", "mid range", "moderate")
    private val highBudgetTerms = setOf("presupuesto alto", "alto presupuesto", "lujo", "premium", "sin limite", "luxury", "high end")
    private val accessibilityTerms = setOf(
        "accesible", "accesibilidad", "movilidad reducida", "silla de ruedas",
        "wheelchair", "accessible", "reduced mobility",
    )
    private val petTerms = setOf("mascotas", "admite mascotas", "pet friendly", "viajo con perro", "viajo con gato", "pets allowed")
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

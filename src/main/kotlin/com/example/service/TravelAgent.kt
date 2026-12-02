package com.example.service

import com.example.shared.exception.AiSearchUnavailableException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.slf4j.LoggerFactory
import org.springframework.ai.chat.messages.AssistantMessage
import org.springframework.ai.chat.messages.SystemMessage
import org.springframework.ai.chat.messages.ToolResponseMessage
import org.springframework.ai.chat.messages.UserMessage
import org.springframework.ai.chat.model.ChatModel
import org.springframework.ai.chat.model.ChatResponse
import org.springframework.ai.chat.model.Generation
import org.springframework.ai.chat.prompt.Prompt
import org.springframework.ai.converter.BeanOutputConverter
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider
import org.springframework.ai.model.tool.ToolCallingManager
import org.springframework.ai.openai.OpenAiChatOptions
import org.springframework.ai.openai.api.OpenAiApi
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

data class TravelAgentSelection(
    val destinationIds: List<Long> = emptyList(),
    val hotelIds: List<Long> = emptyList(),
    val explanation: String = "",
    val intent: String = "DESTINATIONS",
    val detectedFilters: List<String> = emptyList(),
)

data class TravelAgentOutcome(
    val selection: TravelAgentSelection,
    val limitations: List<String> = emptyList(),
    val reasonsByDestination: Map<Long, String> = emptyMap(),
    val reasonsByHotel: Map<Long, String> = emptyMap(),
)

@Component
class TravelAgent(
    private val chatModelProvider: ObjectProvider<ChatModel>,
    private val mcpToolsProvider: ObjectProvider<SyncMcpToolCallbackProvider>,
    private val usageRecorder: AgentUsageRecorder,
    @Value("\${spring.ai.openai.chat.options.max-completion-tokens:1200}") private val maximumOutputTokens: Int,
    @Value("\${recommendations.agent.max-tool-rounds:4}") private val configuredMaximumToolRounds: Int,
    @Value("\${recommendations.agent.max-tool-executions:6}") private val configuredMaximumToolExecutions: Int,
) {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val toolCallingManager = ToolCallingManager.builder().build()
    private val converter = BeanOutputConverter(TravelAgentSelection::class.java)
    private val objectMapper = jacksonObjectMapper()
    private val systemPrompt = """
        Eres el planificador de viajes de una agencia. Solo puedes usar la evidencia devuelta por las herramientas MCP adjuntas. Nunca inventes destinos, hoteles, precios, disponibilidad, fechas, servicios ni identificadores.

        Selección de herramientas:
        - recommend_destinations: peticiones abiertas y naturales ("playa barata en Europa", "dónde ir en julio").
        - search_destinations: búsquedas explícitas del catálogo por texto, país, ubicación o coste.
        - get_destination: detalles de un destino ya identificado.
        - compare_destinations: comparar de dos a cinco destinos.
        - search_catalog_hotels: todos los alojamientos activos de PostgreSQL, con o sin fechas. Pasa la solicitud original en query para ordenar por preferencias; las fechas nunca son obligatorias y no confirman disponibilidad.
        - compare_hotels: comparar de dos a cinco hoteles activos del catálogo.
        - list_flights: solo si el usuario pide vuelos.
        Puedes encadenar herramientas: primero resuelve destinationId y después consulta alojamientos. No uses proveedores externos ni inventes disponibilidad. Emite en una misma ronda las llamadas independientes para reducir latencia. No repitas una llamada idéntica.

        Presupuesto:
        - Distingue presupuesto total del viaje, por persona, de alojamiento y por noche.
        - No conviertas un presupuesto total en precio por noche. Solo usa límites nocturnos cuando el usuario los exprese explícitamente.
        - Los precios del catálogo local están en EUR. No inventes conversiones de moneda.

        Reglas de evidencia:
        - Recomienda exclusivamente hoteles y destinos del catálogo de PostgreSQL.
        - Utiliza hotelIds para identificar los alojamientos.
        - Si no encuentras coincidencias exactas, recomienda las alternativas más similares del catálogo.
        - Explica qué preferencias cumple cada alternativa y cuáles no.
        - Respeta los límites de presupuesto obligatorios.
        - No exijas fechas para recomendar hoteles.
        - No consultes proveedores externos.
        Respuesta:
        - Devuelve JSON con los ids seleccionados ordenados por compatibilidad.
        - explanation: una a tres frases en español, basada solo en evidencia, mencionando compromisos o datos ausentes.
        - detectedFilters: filtros entendidos.
        - intent: DESTINATIONS, HOTELS, MIXED o COMPARISON. MIXED incluye destino y alojamiento; COMPARISON implica comparar dos o más elementos.

        ${converter.format}
    """.trimIndent()

    fun selectDestinations(query: String): TravelAgentSelection {
        return planTrip(query).selection
    }

    fun planTrip(query: String): TravelAgentOutcome {
        val chatModel = chatModelProvider.ifAvailable ?: throw AiSearchUnavailableException("OPENAI_CLIENT_UNAVAILABLE")
        val mcpTools = mcpToolsProvider.ifAvailable ?: throw AiSearchUnavailableException("MCP_CLIENT_UNAVAILABLE")
        val profile = TravelQueryParser.analyze(query)
        val selectedToolNames = selectTools(profile)
        val startedAt = System.nanoTime()
        var outcome = "MODEL_ERROR"
        var modelCalls = 0
        var promptTokens = 0
        var cachedPromptTokens = 0
        var completionTokens = 0
        var estimatedCostUsd = 0.0
        var costAvailable = true
        val executedTools = mutableListOf<String>()
        val toolResults = mutableListOf<ToolExecutionSummary>()
        val providerRequestIds = mutableListOf<String>()
        var actualModel = "unknown"

        val result = runCatching<TravelAgentOutcome> {
            val availableCallbacks = mcpTools.toolCallbacks
            check(availableCallbacks.groupingBy { it.toolDefinition.name() }.eachCount().values.all { it == 1 }) {
                "Duplicate travel MCP tool names are not allowed"
            }
            val callbacks = availableCallbacks.filter { it.toolDefinition.name() in selectedToolNames }
            check(callbacks.isNotEmpty()) { "The required travel MCP tools are not available" }

            val toolOptions = OpenAiChatOptions.builder()
                .maxCompletionTokens(minOf(maximumOutputTokens, TOOL_ROUND_MAX_TOKENS).coerceAtLeast(TOOL_ROUND_MIN_TOKENS))
                .reasoningEffort("none")
                .internalToolExecutionEnabled(false)
                .outputSchema(converter.jsonSchema)
                .toolCallbacks(callbacks)
                .build()
            val finalOptions = OpenAiChatOptions.builder()
                .maxCompletionTokens(maximumOutputTokens.coerceIn(500, 4_000))
                .reasoningEffort("none")
                .internalToolExecutionEnabled(false)
                .outputSchema(converter.jsonSchema)
                .build()
            val hints = runCatching { objectMapper.writeValueAsString(profile.promptHints()) }.getOrDefault("{}")
            var prompt = Prompt(
                listOf(
                    SystemMessage(systemPrompt),
                    UserMessage(
                        """
                        Solicitud del usuario:
                        $query

                        Contexto detectado de forma determinista (úsalo para los parámetros de las herramientas; no lo inventes):
                        $hints
                        """.trimIndent(),
                    ),
                ),
                toolOptions,
            )
            var rounds = 0
            var executions = 0
            val maximumToolRounds = configuredMaximumToolRounds.coerceIn(1, HARD_MAXIMUM_TOOL_ROUNDS)
            val maximumToolExecutions = configuredMaximumToolExecutions.coerceIn(1, HARD_MAXIMUM_TOOL_EXECUTIONS)
            val callSignatures = mutableSetOf<String>()
            val evidencedDestinationIds = mutableSetOf<Long>()
            val evidencedHotelIds = mutableSetOf<Long>()
            val destinationRanks = mutableMapOf<Long, Int>()
            val hotelRanks = mutableMapOf<Long, Int>()
            val destinationReasons = mutableMapOf<Long, String>()
            val hotelReasons = mutableMapOf<Long, String>()
            val evidenceLimitations = mutableListOf<String>()
            var retriedUnexpectedFinalToolCall = false

            while (rounds <= maximumToolRounds) {
                val toolsEnabled = (prompt.options as? OpenAiChatOptions)?.toolCallbacks?.isNotEmpty() == true
                val response = chatModel.call(prompt)
                modelCalls++
                response.metadata.id?.takeIf(String::isNotBlank)?.let(providerRequestIds::add)
                response.metadata.model?.takeIf(String::isNotBlank)?.let { actualModel = it }
                val usage = response.metadata.usage
                val responsePromptTokens = usage.promptTokens ?: 0
                val responseCompletionTokens = usage.completionTokens ?: 0
                val nativeUsage = usage.nativeUsage as? OpenAiApi.Usage
                val responseCachedTokens = nativeUsage?.promptTokensDetails()?.cachedTokens() ?: 0
                promptTokens += responsePromptTokens
                completionTokens += responseCompletionTokens
                cachedPromptTokens += responseCachedTokens
                val responseCost = estimateCost(
                    response.metadata.model.orEmpty(),
                    responsePromptTokens,
                    responseCachedTokens,
                    responseCompletionTokens,
                )
                if (responseCost == null) costAvailable = false else estimatedCostUsd += responseCost

                if (!response.hasToolCalls()) {
                    check(executions > 0) { "The model answered without consulting MCP" }
                    val text = response.result.output.text ?: error("The model returned an empty response")
                    val selection = requireNotNull(converter.convert(text)) { "The model returned invalid JSON" }
                    check(selection.destinationIds.all { it in evidencedDestinationIds }) {
                        "The model selected a destination that was not present in MCP evidence: selected=${selection.destinationIds} evidenced=$evidencedDestinationIds"
                    }
                    check(selection.hotelIds.all { it in evidencedHotelIds }) {
                        "The model selected a hotel that was not present in MCP evidence"
                    }
                    check(selection.intent in setOf("DESTINATIONS", "HOTELS", "MIXED", "COMPARISON")) { "The model returned an invalid intent" }
                    outcome = "SUCCESS"
                    val finalSelection = selection.copy(
                        destinationIds = selection.destinationIds.distinct().sortedBy { destinationRanks[it] ?: Int.MAX_VALUE }.take(5),
                        hotelIds = selection.hotelIds.distinct().sortedBy { hotelRanks[it] ?: Int.MAX_VALUE }.take(10),
                        detectedFilters = (selection.detectedFilters + profile.detectedFilters).distinct(),
                    )
                    return@runCatching TravelAgentOutcome(
                        selection = finalSelection,
                        limitations = (profile.limitations + evidenceLimitations).distinct(),
                        reasonsByDestination = finalSelection.destinationIds.mapNotNull { id -> destinationReasons[id]?.let { id to it } }.toMap(),
                        reasonsByHotel = finalSelection.hotelIds.mapNotNull { id -> hotelReasons[id]?.let { id to it } }.toMap(),
                    )
                }

                val allRequestedCalls = response.results
                    .firstOrNull { it.output.hasToolCalls() }
                    ?.output
                    ?.toolCalls
                    .orEmpty()
                check(allRequestedCalls.isNotEmpty()) { "The model returned an empty tool request" }
                if (!toolsEnabled) {
                    check(!retriedUnexpectedFinalToolCall) { "The model repeatedly requested tools during finalization" }
                    logger.warn("Model requested tools during finalization; retrying once without tools")
                    retriedUnexpectedFinalToolCall = true
                    continue
                }
                allRequestedCalls.forEach { call ->
                    check(call.name() in selectedToolNames) { "Tool ${call.name()} is not allowed for this request" }
                }
                val remainingExecutions = maximumToolExecutions - executions
                if (rounds >= maximumToolRounds || remainingExecutions <= 0) {
                    logger.warn("MCP budget exhausted; requesting the final response without tools")
                    prompt = Prompt(prompt.instructions, finalOptions)
                    continue
                }
                val batchSignatures = mutableSetOf<String>()
                val callsToExecute = allRequestedCalls
                    .filter { call ->
                        val signature = "${call.name()}:${call.arguments()}"
                        signature !in callSignatures && batchSignatures.add(signature)
                    }
                    .take(remainingExecutions)
                if (callsToExecute.isEmpty()) {
                    logger.warn("Model only repeated known MCP calls; forcing the final response")
                    rounds++
                    prompt = Prompt(prompt.instructions, finalOptions)
                } else {
                    if (callsToExecute.size < allRequestedCalls.size) {
                        logger.warn(
                            "Executing {} of {} requested MCP tool call(s); skipped repeats or calls beyond the execution budget",
                            callsToExecute.size,
                            allRequestedCalls.size,
                        )
                    }
                    callsToExecute.forEach { call ->
                        logger.info("MCP tool call requested: {} arguments={}", call.name(), call.arguments())
                        callSignatures.add("${call.name()}:${call.arguments()}")
                        executedTools += call.name()
                    }
                    val responseToExecute = if (callsToExecute.size == allRequestedCalls.size) {
                        response
                    } else {
                        responseWithToolCalls(response, callsToExecute)
                    }

                    val toolResult = toolCallingManager.executeToolCalls(prompt, responseToExecute)
                    check(!toolResult.returnDirect()) { "Unexpected direct MCP response" }
                    var forceFinalResponse = false
                    toolResult.conversationHistory()
                        .filterIsInstance<ToolResponseMessage>()
                        .lastOrNull()
                        ?.responses
                        ?.forEach { toolResponse ->
                            evidencedDestinationIds += extractDestinationIds(toolResponse.name(), toolResponse.responseData())
                            evidencedHotelIds += extractHotelIds(toolResponse.name(), toolResponse.responseData())
                            val evidence = extractRankedEvidence(toolResponse.responseData())
                            evidence.destinations.forEach { item ->
                                destinationRanks.putIfAbsent(item.id, item.rank)
                                destinationReasons.putIfAbsent(item.id, item.reason)
                            }
                            evidence.hotels.forEach { item ->
                                hotelRanks.putIfAbsent(item.id, item.rank)
                                hotelReasons.putIfAbsent(item.id, item.reason)
                            }
                            evidenceLimitations += evidence.limitations
                            toolResults += ToolExecutionSummary(toolResponse.name(), true, "MCP result received (${toolResponse.responseData().length} characters)")
                            val emptyHotelResult = hasEmptyHotelResult(toolResponse.responseData())
                            if (toolResponse.name() == "search_catalog_hotels" && emptyHotelResult) {
                                forceFinalResponse = true
                            }
                            if (toolResponse.name() in setOf("compare_destinations", "compare_hotels")) forceFinalResponse = true
                        }
                    rounds++
                    executions += callsToExecute.size
                    prompt = Prompt(
                        toolResult.conversationHistory(),
                        if (forceFinalResponse || executions >= maximumToolExecutions || rounds >= maximumToolRounds) {
                            finalOptions
                        } else {
                            toolOptions
                        },
                    )
                }
            }
            error("MCP tool round limit reached")
        }.onFailure {
            outcome = when {
                it.message?.contains("limit", ignoreCase = true) == true -> "LIMIT"
                it.message?.contains("tool", ignoreCase = true) == true -> "TOOL_ERROR"
                else -> "MODEL_ERROR"
            }
            logger.error("AI travel search failed code={} type={} message={}", outcome, it.javaClass.simpleName, it.message)
        }
        usageRecorder.record(
            AgentUsage(
                outcome = outcome,
                modelCalls = modelCalls,
                toolExecutions = executedTools.size,
                tools = executedTools.toList(),
                promptTokens = promptTokens,
                cachedPromptTokens = cachedPromptTokens,
                completionTokens = completionTokens,
                estimatedCostUsd = estimatedCostUsd.takeIf { costAvailable },
                model = actualModel,
                providerRequestIds = providerRequestIds.distinct(),
                executionTimeMillis = (System.nanoTime() - startedAt) / 1_000_000,
                toolResults = toolResults,
                failureCode = outcome.takeUnless { it == "SUCCESS" },
                responseOrigin = when {
                    executedTools.isNotEmpty() -> "OPENAI_MCP_POSTGRESQL"
                    else -> "OPENAI_NO_MCP_RESULT"
                },
            )
        )
        return result.getOrElse { throw AiSearchUnavailableException(outcome, it) }
    }

    private fun selectTools(profile: TravelRequestProfile): Set<String> {
        return linkedSetOf<String>().apply {
            add("recommend_destinations")
            add("search_destinations")
            if (profile.mentionsHotels || profile.hasExactDates) add("search_catalog_hotels")
            if (profile.comparisonRequested) {
                add("compare_destinations")
                if (profile.mentionsHotels || profile.hasExactDates) add("compare_hotels")
            }
            if (profile.detailsRequested) add("get_destination")
            if (profile.mentionsFlights) add("list_flights")
        }.intersect(ALLOWED_TOOLS)
    }

    private fun responseWithToolCalls(
        response: ChatResponse,
        toolCalls: List<AssistantMessage.ToolCall>,
    ): ChatResponse {
        var limited = false
        val results = response.results.map { generation ->
            if (limited || !generation.output.hasToolCalls()) {
                generation
            } else {
                limited = true
                val original = generation.output
                val builder = AssistantMessage.builder()
                    .properties(original.metadata)
                    .toolCalls(toolCalls)
                original.text?.let(builder::content)
                val filtered = builder.build()
                Generation(filtered, generation.metadata)
            }
        }
        return ChatResponse(results, response.metadata)
    }

    private fun extractDestinationIds(toolName: String, responseData: String): Set<Long> {
        if (toolName !in DESTINATION_EVIDENCE_TOOLS) return emptySet()
        return buildSet {
            roots(responseData).forEach { candidate ->
                if (toolName == "get_destination") {
                    candidate.findValues("id").mapNotNullTo(this) { it.asLong().takeIf { id -> id > 0 } }
                } else {
                    candidate.findValues("destinations")
                        .filter(JsonNode::isArray)
                        .flatMap { it.toList() }
                        .mapNotNullTo(this) { it.path("id").asLong().takeIf { id -> id > 0 } }
                }
            }
        }
    }

    private fun extractHotelIds(toolName: String, responseData: String): Set<Long> {
        if (toolName !in HOTEL_EVIDENCE_TOOLS) return emptySet()
        return roots(responseData)
            .flatMap { it.findValues("localHotelId") }
            .mapNotNull { it.asLong().takeIf { id -> id > 0 } }
            .toSet()
    }

    private fun extractRankedEvidence(responseData: String): RankedEvidence {
        val destinations = mutableListOf<RankedItem>()
        val hotels = mutableListOf<RankedItem>()
        val limitations = mutableListOf<String>()
        roots(responseData).forEach { root ->
            root.path("destinations").takeIf(JsonNode::isArray)?.forEachIndexed { index, node ->
                val id = node.path("id").asLong().takeIf { it > 0 } ?: return@forEachIndexed
                destinations += RankedItem(id, node.path("rank").asInt(index + 1), evidenceReason(node))
            }
            root.path("hotels").takeIf(JsonNode::isArray)?.forEachIndexed { index, node ->
                val id = node.path("localHotelId").asLong().takeIf { it > 0 } ?: return@forEachIndexed
                hotels += RankedItem(id, index + 1, evidenceReason(node))
            }
            root.path("limitations").takeIf(JsonNode::isArray)?.mapNotNullTo(limitations) {
                it.asText().takeIf(String::isNotBlank)
            }
        }
        return RankedEvidence(destinations, hotels, limitations)
    }

    private fun evidenceReason(node: JsonNode): String {
        val reason = node.path("reason").asText().trim()
        if (reason.isNotBlank()) return reason
        val met = node.path("metRequirements").mapNotNull { it.asText().takeIf(String::isNotBlank) }
        val unmet = node.path("unmetRequirements").mapNotNull { it.asText().takeIf(String::isNotBlank) }
        return buildString {
            if (met.isNotEmpty()) append("Cumple: ${met.joinToString(", ")}.")
            if (unmet.isNotEmpty()) append(" No cumple o no puede verificarse: ${unmet.joinToString(", ")}.")
        }.trim()
    }

    private fun hasEmptyHotelResult(responseData: String): Boolean {
        return roots(responseData).any { root -> root.findValues("hotels").any { it.isArray && it.isEmpty } }
    }

    private fun roots(responseData: String): List<JsonNode> {
        val root = runCatching { objectMapper.readTree(responseData) }.getOrNull() ?: return emptyList()
        return buildList {
            add(root)
            if (root.isTextual) runCatching { objectMapper.readTree(root.asText()) }.getOrNull()?.let(::add)
            root.findValues("text").filter(JsonNode::isTextual).forEach { textNode ->
                runCatching { objectMapper.readTree(textNode.asText()) }.getOrNull()?.let(::add)
            }
            root.findValues("structuredContent").filter(JsonNode::isObject).forEach(::add)
        }
    }

    private fun estimateCost(
        model: String,
        promptTokens: Int,
        cachedPromptTokens: Int,
        completionTokens: Int,
    ): Double? {
        val prices = when {
            model.startsWith("gpt-5.4-mini") -> TokenPrices(input = 0.75, cachedInput = 0.075, output = 4.50)
            model.startsWith("gpt-4o-mini") -> TokenPrices(input = 0.15, cachedInput = 0.075, output = 0.60)
            model.startsWith("gpt-4.1-mini") -> TokenPrices(input = 0.40, cachedInput = 0.10, output = 1.60)
            model.startsWith("gpt-5-nano") -> TokenPrices(input = 0.05, cachedInput = 0.005, output = 0.40)
            model.startsWith("gpt-5-mini") -> TokenPrices(input = 0.25, cachedInput = 0.025, output = 2.00)
            else -> return null
        }
        val uncachedPromptTokens = (promptTokens - cachedPromptTokens).coerceAtLeast(0)
        return (uncachedPromptTokens * prices.input +
            cachedPromptTokens * prices.cachedInput +
            completionTokens * prices.output) / 1_000_000.0
    }

    private companion object {
        const val HARD_MAXIMUM_TOOL_ROUNDS = 6
        const val HARD_MAXIMUM_TOOL_EXECUTIONS = 8
        const val TOOL_ROUND_MAX_TOKENS = 800
        const val TOOL_ROUND_MIN_TOKENS = 400

        val ALLOWED_TOOLS = setOf(
            "recommend_destinations",
            "search_destinations",
            "get_destination",
            "compare_destinations",
            "search_catalog_hotels",
            "compare_hotels",
            "list_flights",
        )
        val DESTINATION_EVIDENCE_TOOLS = setOf(
            "recommend_destinations",
            "search_destinations",
            "get_destination",
            "compare_destinations",
        )
        val HOTEL_EVIDENCE_TOOLS = setOf("search_catalog_hotels", "compare_hotels")
    }

    private data class TokenPrices(val input: Double, val cachedInput: Double, val output: Double)
    private data class RankedItem(val id: Long, val rank: Int, val reason: String)
    private data class RankedEvidence(
        val destinations: List<RankedItem>,
        val hotels: List<RankedItem>,
        val limitations: List<String>,
    )
}

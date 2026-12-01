package com.example.service

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.slf4j.LoggerFactory
import org.springframework.ai.chat.messages.SystemMessage
import org.springframework.ai.chat.messages.ToolResponseMessage
import org.springframework.ai.chat.messages.UserMessage
import org.springframework.ai.chat.model.ChatModel
import org.springframework.ai.chat.prompt.Prompt
import org.springframework.ai.converter.BeanOutputConverter
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider
import org.springframework.ai.model.tool.ToolCallingManager
import org.springframework.ai.openai.OpenAiChatOptions
import org.springframework.ai.openai.api.OpenAiApi
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import com.example.shared.exception.AiSearchUnavailableException

data class TravelAgentSelection(
    val destinationIds: List<Long> = emptyList(),
    val hotelIds: List<Long> = emptyList(),
    val explanation: String = "",
    val intent: String = "DESTINATIONS",
    val detectedFilters: List<String> = emptyList(),
)

@Component
class TravelAgent(
    private val chatModelProvider: ObjectProvider<ChatModel>,
    private val mcpToolsProvider: ObjectProvider<SyncMcpToolCallbackProvider>,
    private val usageRecorder: AgentUsageRecorder,
    @Value("\${spring.ai.openai.chat.options.max-tokens:500}") private val maximumOutputTokens: Int,
    @Value("\${recommendations.agent.max-tool-rounds:4}") private val configuredMaximumToolRounds: Int,
    @Value("\${recommendations.agent.max-tool-executions:4}") private val configuredMaximumToolExecutions: Int,
) {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val toolCallingManager = ToolCallingManager.builder().build()
    private val converter = BeanOutputConverter(TravelAgentSelection::class.java)
    private val objectMapper = jacksonObjectMapper()

    fun selectDestinations(query: String): TravelAgentSelection {
        val chatModel = chatModelProvider.ifAvailable ?: throw AiSearchUnavailableException("OPENAI_CLIENT_UNAVAILABLE")
        val mcpTools = mcpToolsProvider.ifAvailable ?: throw AiSearchUnavailableException("MCP_CLIENT_UNAVAILABLE")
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

        val result = runCatching<TravelAgentSelection> {
            val callbacks = mcpTools.toolCallbacks.filter { it.toolDefinition.name() in ALLOWED_TOOLS }
            check(callbacks.map { it.toolDefinition.name() }.toSet() == ALLOWED_TOOLS) {
                "The complete travel MCP tool set is not available"
            }
            check(callbacks.groupingBy { it.toolDefinition.name() }.eachCount().values.all { it == 1 }) {
                "Duplicate travel MCP tool names are not allowed"
            }

            val options = OpenAiChatOptions.builder()
                .maxTokens(maximumOutputTokens.coerceIn(100, 1_000))
                .parallelToolCalls(false)
                .internalToolExecutionEnabled(false)
                .outputSchema(converter.jsonSchema)
                .toolCallbacks(callbacks)
                .build()
            val finalOptions = OpenAiChatOptions.builder()
                .maxTokens(maximumOutputTokens.coerceIn(100, 1_000))
                .internalToolExecutionEnabled(false)
                .outputSchema(converter.jsonSchema)
                .build()
            var prompt = Prompt(
                listOf(
                    SystemMessage(
                        """
                        Eres un agente de viajes que solo usa datos verificables obtenidos mediante herramientas MCP.
                        Debes consultar al menos una herramienta y elegir solo las necesarias para la petición.
                        Usa recommend_destinations para recomendaciones abiertas y search_destinations para búsquedas explícitas del catálogo.
                        Usa get_destination para verificar un destino y compare_destinations cuando el usuario solicite comparar.
                        Usa search_catalog_hotels para peticiones de hoteles sin fechas y search_hotels solo con fechas exactas de entrada y salida.
                        Usa compare_hotels cuando el usuario pida comparar alojamientos concretos.
                        No busques vuelos: esa capacidad queda reservada para una futura ampliación.
                        Puedes encadenar herramientas: primero consigue identificadores y después compara o consulta hoteles o vuelos.
                        Distingue presupuesto total del viaje, presupuesto de alojamiento, precio por noche y precio por viajero.
                        Solo aplica maximumPricePerNight si el usuario expresa explícitamente un límite por noche. Nunca conviertas un presupuesto total en precio nocturno.
                        Identifica la intención como DESTINATIONS, HOTELS, MIXED o COMPARISON.
                        DESTINATIONS significa que solo se solicitan lugares. HOTELS significa que solo se solicitan alojamientos.
                        MIXED significa que se pide un destino y también alojamiento, incluso si ya se menciona una ciudad concreta: "visitar Roma y alojarme" es MIXED.
                        COMPARISON significa que se comparan dos o más destinos o alojamientos.
                        Devuelve únicamente identificadores de destinos y hoteles presentes en la evidencia MCP, ordenados por compatibilidad.
                        Los hoteles del catálogo solo son utilizables si la herramienta los devuelve como verificados. Si no hay hoteles verificados, devuelve hotelIds vacío y explica la limitación.
                        Si search_catalog_hotels devuelve hotels vacío, finaliza inmediatamente: no repitas esa herramienta ni pruebes herramientas de destinos para sustituir hoteles inexistentes.
                        Para una búsqueda solo de hoteles, usa search_destinations únicamente si necesitas resolver el identificador de un lugar mencionado y después ejecuta search_catalog_hotels una sola vez.
                        Una ausencia de resultados verificados es una respuesta válida, no un motivo para consumir más herramientas.
                        No inventes disponibilidad, precios, fechas, accesibilidad, admisión de mascotas ni características ausentes.
                        Si una restricción no puede comprobarse, no afirmes que se cumple.

                        ${converter.format}
                        """.trimIndent()
                    ),
                    UserMessage(query),
                ),
                options,
            )
            var rounds = 0
            var executions = 0
            val maximumToolRounds = configuredMaximumToolRounds.coerceIn(1, HARD_MAXIMUM_TOOL_ROUNDS)
            val maximumToolExecutions = configuredMaximumToolExecutions.coerceIn(1, HARD_MAXIMUM_TOOL_EXECUTIONS)
            val callSignatures = mutableSetOf<String>()
            val evidencedDestinationIds = mutableSetOf<Long>()
            val evidencedHotelIds = mutableSetOf<Long>()

            while (rounds <= maximumToolRounds) {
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
                        "The model selected a destination that was not present in MCP evidence"
                    }
                    check(selection.hotelIds.all { it in evidencedHotelIds }) {
                        "The model selected a hotel that was not present in MCP evidence"
                    }
                    check(selection.intent in setOf("DESTINATIONS", "HOTELS", "MIXED", "COMPARISON")) { "The model returned an invalid intent" }
                    outcome = "SUCCESS"
                    return@runCatching selection.copy(destinationIds = selection.destinationIds.distinct().take(5), hotelIds = selection.hotelIds.distinct().take(10))
                }

                val requestedCalls = response.results
                    .firstOrNull { it.output.hasToolCalls() }
                    ?.output
                    ?.toolCalls
                    .orEmpty()
                check(requestedCalls.isNotEmpty() && rounds < maximumToolRounds) { "MCP tool round limit reached" }
                check(executions + requestedCalls.size <= maximumToolExecutions) { "MCP tool execution limit reached" }
                requestedCalls.forEach { call ->
                    check(call.name() in ALLOWED_TOOLS) { "Tool ${call.name()} is not allowed" }
                    check(callSignatures.add("${call.name()}:${call.arguments()}")) {
                        "Repeated identical MCP tool call is not allowed"
                    }
                    executedTools += call.name()
                }

                val toolResult = toolCallingManager.executeToolCalls(prompt, response)
                check(!toolResult.returnDirect()) { "Unexpected direct MCP response" }
                var forceFinalResponse = false
                toolResult.conversationHistory()
                    .filterIsInstance<ToolResponseMessage>()
                    .lastOrNull()
                    ?.responses
                    ?.forEach { toolResponse ->
                        evidencedDestinationIds += extractDestinationIds(toolResponse.name(), toolResponse.responseData())
                        evidencedHotelIds += extractHotelIds(toolResponse.name(), toolResponse.responseData())
                        toolResults += ToolExecutionSummary(toolResponse.name(), true, "MCP result received (${toolResponse.responseData().length} characters)")
                        if (toolResponse.name() == "search_catalog_hotels" && hasEmptyHotelResult(toolResponse.responseData())) {
                            forceFinalResponse = true
                        }
                        if (toolResponse.name() in setOf("compare_destinations", "compare_hotels")) forceFinalResponse = true
                    }
                rounds++
                executions += requestedCalls.size
                prompt = Prompt(
                    toolResult.conversationHistory(),
                    if (forceFinalResponse || executions >= maximumToolExecutions) finalOptions else options,
                )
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
                        "search_hotels" in executedTools -> "OPENAI_MCP_HOTEL_PROVIDER"
                        executedTools.isNotEmpty() -> "OPENAI_MCP_POSTGRESQL"
                        else -> "OPENAI_NO_MCP_RESULT"
                    },
                )
            )
        return result.getOrElse { throw AiSearchUnavailableException(outcome, it) }
    }

    private fun extractDestinationIds(toolName: String, responseData: String): Set<Long> {
        if (toolName !in DESTINATION_EVIDENCE_TOOLS) return emptySet()
        val root = runCatching { objectMapper.readTree(responseData) }.getOrNull() ?: return emptySet()
        val roots = buildList {
            add(root)
            if (root.isTextual) runCatching { objectMapper.readTree(root.asText()) }.getOrNull()?.let(::add)
            root.findValues("text").filter(JsonNode::isTextual).forEach { textNode ->
                runCatching { objectMapper.readTree(textNode.asText()) }.getOrNull()?.let(::add)
            }
        }
        return buildSet {
            roots.forEach { candidate ->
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
        val root = runCatching { objectMapper.readTree(responseData) }.getOrNull() ?: return emptySet()
        val roots = buildList {
            add(root)
            if (root.isTextual) runCatching { objectMapper.readTree(root.asText()) }.getOrNull()?.let(::add)
            root.findValues("text").filter(JsonNode::isTextual).forEach { node -> runCatching { objectMapper.readTree(node.asText()) }.getOrNull()?.let(::add) }
        }
        return roots.flatMap { it.findValues("localHotelId") }.mapNotNull { it.asLong().takeIf { id -> id > 0 } }.toSet()
    }

    private fun hasEmptyHotelResult(responseData: String): Boolean {
        val roots = buildList {
            runCatching { objectMapper.readTree(responseData) }.getOrNull()?.let { root ->
                add(root)
                if (root.isTextual) runCatching { objectMapper.readTree(root.asText()) }.getOrNull()?.let(::add)
                root.findValues("text").filter(JsonNode::isTextual).forEach { node -> runCatching { objectMapper.readTree(node.asText()) }.getOrNull()?.let(::add) }
            }
        }
        return roots.any { root -> root.findValues("hotels").any { it.isArray && it.isEmpty } }
    }

    private fun estimateCost(
        model: String,
        promptTokens: Int,
        cachedPromptTokens: Int,
        completionTokens: Int,
    ): Double? {
        val prices = when {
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
        val ALLOWED_TOOLS = setOf(
            "recommend_destinations",
            "search_destinations",
            "get_destination",
            "compare_destinations",
            "search_hotels",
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
        val HOTEL_EVIDENCE_TOOLS = setOf("search_hotels", "search_catalog_hotels", "compare_hotels")
    }

    private data class TokenPrices(val input: Double, val cachedInput: Double, val output: Double)
}

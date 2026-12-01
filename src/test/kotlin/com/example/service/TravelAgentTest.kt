package com.example.service

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.ArgumentMatchers.any
import org.springframework.ai.chat.messages.AssistantMessage
import org.springframework.ai.chat.metadata.ChatResponseMetadata
import org.springframework.ai.chat.metadata.DefaultUsage
import org.springframework.ai.chat.model.ChatModel
import org.springframework.ai.chat.model.ChatResponse
import org.springframework.ai.chat.model.Generation
import org.springframework.ai.chat.prompt.Prompt
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider
import org.springframework.ai.tool.ToolCallback
import org.springframework.ai.tool.definition.ToolDefinition
import org.springframework.beans.factory.ObjectProvider
import java.util.ArrayDeque

class TravelAgentTest {

    @Test
    fun `agent dynamically selects one tool for a general recommendation`() {
        val result = runScenario(
            query = "Quiero playas económicas en España",
            requestedTools = listOf("recommend_destinations"),
        )

        assertThat(result.invocations).containsExactly("recommend_destinations")
        assertThat(result.selection?.destinationIds).containsExactly(1L, 2L)
    }

    @Test
    fun `agent combines recommendation and comparison tools`() {
        val result = runScenario(
            query = "Compara dos destinos de playa en España",
            requestedTools = listOf("recommend_destinations", "compare_destinations"),
        )

        assertThat(result.invocations).containsExactly("recommend_destinations", "compare_destinations")
        assertThat(result.usage.modelCalls).isEqualTo(3)
        assertThat(result.usage.toolExecutions).isEqualTo(2)
        assertThat(result.usage.promptTokens).isEqualTo(60)
        assertThat(result.usage.completionTokens).isEqualTo(9)
        assertThat(result.usage.totalTokens).isEqualTo(69)
        assertThat(result.usage.estimatedCostUsd).isNotNull.isPositive()
    }

    @Test
    fun `agent selects catalog search for an explicit lookup`() {
        val result = runScenario(
            query = "Busca destinos del catálogo en Japón por debajo de 200 euros",
            requestedTools = listOf("search_destinations"),
        )

        assertThat(result.invocations).containsExactly("search_destinations")
    }

    @Test
    fun `agent combines search and destination details for a concrete lookup`() {
        val result = runScenario(
            query = "Busca Barcelona y comprueba sus puntos de interés",
            requestedTools = listOf("search_destinations", "get_destination"),
        )

        assertThat(result.invocations).containsExactly("search_destinations", "get_destination")
    }

    @Test
    fun `agent combines destination and hotel tools when exact dates exist`() {
        val result = runScenario(
            query = "Playa con hotel del 2027-07-10 al 2027-07-15",
            requestedTools = listOf("recommend_destinations", "search_hotels"),
        )

        assertThat(result.invocations).containsExactly("recommend_destinations", "search_hotels")
    }

    @Test
    fun `agent combines destination and flight tools for a flight request`() {
        val result = runScenario(
            query = "Destino cultural con vuelos desde Madrid",
            requestedTools = listOf("recommend_destinations", "list_flights"),
        )

        assertThat(result.invocations).containsExactly("recommend_destinations", "list_flights")
    }

    @Test
    fun `answer without MCP execution returns explicit failure and records consumed tokens`() {
        val model = QueueChatModel(textResponse(10, 4))
        val recorder = AgentUsageRecorder()
        val agent = agent(model, allCallbacks(mutableListOf()), recorder)

        assertThatThrownBy { agent.selectDestinations("Recomiéndame un destino") }
            .isInstanceOf(com.example.shared.exception.AiSearchUnavailableException::class.java)
        assertThat(recorder.latest()?.outcome).isEqualTo("MODEL_ERROR")
        assertThat(recorder.latest()?.modelCalls).isEqualTo(1)
        assertThat(recorder.latest()?.totalTokens).isEqualTo(14)
    }

    @Test
    fun `destination absent from MCP evidence is rejected`() {
        val model = QueueChatModel(
            toolCallResponse(
                id = "call-1",
                name = "recommend_destinations",
                arguments = argumentsFor("recommend_destinations"),
                promptTokens = 10,
                completionTokens = 2,
            ),
            response(
                AssistantMessage("""{"destinationIds":[999],"explanation":"Inventado"}"""),
                promptTokens = 10,
                completionTokens = 3,
            ),
        )
        val recorder = AgentUsageRecorder()
        val agent = agent(model, allCallbacks(mutableListOf()), recorder)

        assertThatThrownBy { agent.selectDestinations("Recomiéndame un destino") }
            .isInstanceOf(com.example.shared.exception.AiSearchUnavailableException::class.java)
        assertThat(recorder.latest()?.modelCalls).isEqualTo(2)
    }

    @Test
    fun `OpenAI connection failure is explicit and recorded`() {
        val model = mock(ChatModel::class.java)
        `when`(model.call(any(Prompt::class.java))).thenThrow(IllegalStateException("connection refused"))
        val recorder = AgentUsageRecorder()

        assertThatThrownBy { agent(model, allCallbacks(mutableListOf()), recorder).selectDestinations("playa") }
            .isInstanceOf(com.example.shared.exception.AiSearchUnavailableException::class.java)
        assertThat(recorder.latest()?.outcome).isEqualTo("MODEL_ERROR")
    }

    @Test
    fun `MCP execution failure is explicit and recorded`() {
        val model = QueueChatModel(toolCallResponse("call-1", "recommend_destinations", argumentsFor("recommend_destinations"), 10, 2))
        val recorder = AgentUsageRecorder()

        assertThatThrownBy { agent(model, allCallbacks(mutableListOf(), "recommend_destinations"), recorder).selectDestinations("playa") }
            .isInstanceOf(com.example.shared.exception.AiSearchUnavailableException::class.java)
        assertThat(recorder.latest()?.outcome).isEqualTo("TOOL_ERROR")
    }

    private fun runScenario(query: String, requestedTools: List<String>): ScenarioResult {
        val invocations = mutableListOf<String>()
        val responses = requestedTools.mapIndexed { index, tool ->
            toolCallResponse(
                id = "call-$index",
                name = tool,
                arguments = argumentsFor(tool),
                promptTokens = 20,
                completionTokens = 2,
            )
        } + textResponse(promptTokens = 20, completionTokens = 5)
        val model = QueueChatModel(*responses.toTypedArray())
        val recorder = AgentUsageRecorder()
        val agent = agent(model, allCallbacks(invocations), recorder)

        return ScenarioResult(
            selection = agent.selectDestinations(query),
            invocations = invocations,
            usage = requireNotNull(recorder.latest()),
        )
    }

    private fun agent(
        model: ChatModel,
        callbacks: List<ToolCallback>,
        recorder: AgentUsageRecorder,
    ): TravelAgent {
        @Suppress("UNCHECKED_CAST")
        val chatModelProvider = mock(ObjectProvider::class.java) as ObjectProvider<ChatModel>
        @Suppress("UNCHECKED_CAST")
        val mcpProvider = mock(ObjectProvider::class.java) as ObjectProvider<SyncMcpToolCallbackProvider>
        val callbackProvider = mock(SyncMcpToolCallbackProvider::class.java)
        `when`(chatModelProvider.ifAvailable).thenReturn(model)
        `when`(mcpProvider.ifAvailable).thenReturn(callbackProvider)
        `when`(callbackProvider.toolCallbacks).thenReturn(callbacks.toTypedArray())
        return TravelAgent(chatModelProvider, mcpProvider, recorder, 500, 4, 4)
    }

    private fun allCallbacks(invocations: MutableList<String>, failingTool: String? = null): List<ToolCallback> {
        return listOf(
            "recommend_destinations",
            "search_destinations",
            "get_destination",
            "compare_destinations",
            "search_hotels",
            "search_catalog_hotels",
            "compare_hotels",
            "list_flights",
        ).map { name ->
            object : ToolCallback {
                private val definition = ToolDefinition.builder()
                    .name(name)
                    .description("Test tool $name")
                    .inputSchema("""{"type":"object","additionalProperties":true}""")
                    .build()

                override fun getToolDefinition(): ToolDefinition = definition

                override fun call(toolInput: String): String {
                    invocations += name
                    if (name == failingTool) error("MCP tool unavailable")
                    return when (name) {
                        "get_destination" -> """{"id":1,"name":"Barcelona"}"""
                        else -> """{"destinations":[{"id":1},{"id":2}],"limitations":[]}"""
                    }
                }
            }
        }
    }

    private fun argumentsFor(tool: String): String {
        return when (tool) {
            "recommend_destinations" -> """{"query":"playa","maximumResults":2}"""
            "search_destinations" -> """{"text":"playa","maximumResults":2}"""
            "get_destination" -> """{"destinationId":1}"""
            "compare_destinations" -> """{"destinationIds":[1,2]}"""
            "search_hotels" -> """{"destinationId":1,"checkIn":"2027-07-10","checkOut":"2027-07-15"}"""
            "search_catalog_hotels" -> """{"destinationId":1,"maximumPricePerNight":80}"""
            "compare_hotels" -> """{"hotelIds":[1,2]}"""
            "list_flights" -> """{"destinationId":1,"origin":"Madrid"}"""
            else -> error("Unknown test tool")
        }
    }

    private fun toolCallResponse(
        id: String,
        name: String,
        arguments: String,
        promptTokens: Int,
        completionTokens: Int,
    ): ChatResponse {
        val message = AssistantMessage.builder()
            .content("")
            .toolCalls(listOf(AssistantMessage.ToolCall(id, "function", name, arguments)))
            .build()
        return response(message, promptTokens, completionTokens)
    }

    private fun textResponse(promptTokens: Int, completionTokens: Int): ChatResponse {
        return response(
            AssistantMessage("""{"destinationIds":[1,2],"explanation":"Selección verificada"}"""),
            promptTokens,
            completionTokens,
        )
    }

    private fun response(
        message: AssistantMessage,
        promptTokens: Int,
        completionTokens: Int,
    ): ChatResponse {
        return ChatResponse(
            listOf(Generation(message)),
            ChatResponseMetadata.builder()
                .model("gpt-4o-mini-2024-07-18")
                .usage(DefaultUsage(promptTokens, completionTokens))
                .build(),
        )
    }

    private data class ScenarioResult(
        val selection: TravelAgentSelection?,
        val invocations: List<String>,
        val usage: AgentUsage,
    )

    private class QueueChatModel(vararg responses: ChatResponse) : ChatModel {
        private val responses = ArrayDeque<ChatResponse>().apply { addAll(responses.asList()) }

        override fun call(prompt: Prompt): ChatResponse {
            check(responses.isNotEmpty()) { "Unexpected model call" }
            return responses.removeFirst()
        }
    }
}

package com.example.service

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.ConcurrentLinkedDeque
import java.time.Instant
import java.util.UUID

data class ToolExecutionSummary(val tool: String, val successful: Boolean, val summary: String)

data class AgentUsage(
    val diagnosticId: String = UUID.randomUUID().toString(),
    val recordedAt: Instant = Instant.now(),
    val outcome: String,
    val provider: String = "OpenAI",
    val model: String = "unknown",
    val providerRequestIds: List<String> = emptyList(),
    val modelCalls: Int,
    val toolExecutions: Int,
    val tools: List<String>,
    val promptTokens: Int,
    val cachedPromptTokens: Int,
    val completionTokens: Int,
    val estimatedCostUsd: Double?,
    val executionTimeMillis: Long = 0,
    val toolResults: List<ToolExecutionSummary> = emptyList(),
    val responseOrigin: String = "OPENAI_MCP_POSTGRESQL",
    val failureCode: String? = null,
) {
    val totalTokens: Int get() = promptTokens + completionTokens
}

@Component
class AgentUsageRecorder {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val latest = AtomicReference<AgentUsage?>()
    private val history = ConcurrentLinkedDeque<AgentUsage>()

    fun record(usage: AgentUsage) {
        latest.set(usage)
        history.addFirst(usage)
        while (history.size > 100) history.pollLast()
        logger.info(
            "AI usage diagnosticId={} outcome={} provider={} model={} modelCalls={} toolExecutions={} tools={} promptTokens={} cachedPromptTokens={} completionTokens={} totalTokens={} estimatedCostUsd={} executionTimeMillis={} failureCode={}",
            usage.diagnosticId,
            usage.outcome,
            usage.provider,
            usage.model,
            usage.modelCalls,
            usage.toolExecutions,
            usage.tools,
            usage.promptTokens,
            usage.cachedPromptTokens,
            usage.completionTokens,
            usage.totalTokens,
            usage.estimatedCostUsd?.let { String.format(Locale.ROOT, "%.6f", it) } ?: "unavailable",
            usage.executionTimeMillis,
            usage.failureCode,
        )
    }

    fun latest(): AgentUsage? = latest.get()
    fun history(): List<AgentUsage> = history.toList()
}

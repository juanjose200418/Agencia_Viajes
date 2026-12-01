package com.example.mcp

import io.modelcontextprotocol.client.McpSyncClient
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.ApplicationListener
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class McpClientInitializer(
    @Qualifier("mcpSyncClients") private val clientsProvider: ObjectProvider<List<McpSyncClient>>,
) : ApplicationListener<ApplicationReadyEvent> {
    private val logger = LoggerFactory.getLogger(javaClass)

    override fun onApplicationEvent(event: ApplicationReadyEvent) {
        clientsProvider.getIfAvailable { emptyList() }.filterNot { it.isInitialized }.forEach { client ->
            runCatching { client.initialize() }
                .onSuccess { logger.info("MCP client initialized") }
                .onFailure { logger.error("MCP client initialization failed; AI search will remain unavailable: {}", it.message) }
        }
    }
}

package com.example.mcp

import com.example.CrudApplication
import com.example.model.Destination
import com.example.service.DestinationService
import io.modelcontextprotocol.client.McpClient
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport
import io.modelcontextprotocol.spec.McpSchema
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.mock.mockito.MockBean
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.test.context.ActiveProfiles
import java.time.Duration

@SpringBootTest(
    classes = [CrudApplication::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "spring.ai.mcp.client.enabled=false",
        "spring.ai.mcp.server.enabled=true",
        "spring.ai.mcp.server.protocol=STREAMABLE",
        "spring.ai.mcp.server.annotation-scanner.enabled=true",
        "spring.ai.mcp.server.tool-callback-converter=false",
    ],
)
@ActiveProfiles("test")
class TravelMcpIntegrationTest {

    @LocalServerPort
    private var port: Int = 0

    @MockBean
    private lateinit var destinationService: DestinationService

    @Autowired
    private lateinit var tools: TravelMcpTools

    @Test
    fun `streamable HTTP server lists and invokes travel tools`() {
        `when`(destinationService.getAllCatalogRecords()).thenReturn(
            listOf(
                Destination(
                    id = 1,
                    name = "Barcelona",
                    slug = "barcelona",
                    country = "España",
                    description = "Ciudad costera con playas y cultura.",
                    pointsOfInterest = mutableListOf("Sagrada Familia"),
                    averageCost = 120.0,
                    deleted = false,
                )
            )
        )
        assertThat(tools).isNotNull

        val transport = HttpClientStreamableHttpTransport.builder("http://127.0.0.1:$port")
            .endpoint("/mcp")
            .connectTimeout(Duration.ofSeconds(5))
            .build()
        val client = McpClient.sync(transport)
            .clientInfo(McpSchema.Implementation("travel-mcp-integration-test", "1.0.0"))
            .initializationTimeout(Duration.ofSeconds(5))
            .requestTimeout(Duration.ofSeconds(5))
            .build()

        try {
            client.initialize()
            val toolNames = client.listTools().tools().map { it.name() }

            assertThat(toolNames).containsExactlyInAnyOrder(
                "recommend_destinations",
                "search_destinations",
                "get_destination",
                "compare_destinations",
                "search_catalog_hotels",
                "compare_hotels",
                "list_flights",
            )

            val result = client.callTool(
                McpSchema.CallToolRequest.builder()
                    .name("recommend_destinations")
                    .arguments(mapOf("query" to "playa en España", "maximumResults" to 3))
                    .build()
            )

            assertThat(result.isError()).isNotEqualTo(true)
            assertThat(result.content().filterIsInstance<McpSchema.TextContent>().joinToString { it.text() })
                .contains("Barcelona")

            val hotels = client.callTool(
                McpSchema.CallToolRequest.builder()
                    .name("search_catalog_hotels")
                    .arguments(mapOf("query" to "hotel económico", "destinationId" to 1, "maximumPricePerNight" to 80))
                    .build()
            )
            assertThat(hotels.isError()).isNotEqualTo(true)
            assertThat(hotels.content().filterIsInstance<McpSchema.TextContent>().joinToString { it.text() })
                .contains("precios del catálogo son orientativos")
        } finally {
            if (!client.closeGracefully()) client.close()
        }
    }
}

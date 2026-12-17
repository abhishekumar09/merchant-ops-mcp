package io.github.abhishekumar09.merchantops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/** Drives the server over real MCP Streamable HTTP, the way Claude or another agent would. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "merchant-ops.jwt.secret=" + McpServerIntegrationTest.SECRET)
class McpServerIntegrationTest {

    static final String SECRET = "test-secret-that-is-at-least-32-bytes-long";

    @LocalServerPort
    int port;

    private String token(String merchantId, String scopes) {
        return DevTokens.mint(SECRET, "merchant-ops-auth", "merchant-ops-mcp", merchantId, scopes);
    }

    private McpSyncClient client(String token) {
        var transport = HttpClientStreamableHttpTransport.builder("http://localhost:" + port)
                .customizeRequest(r -> r.header("Authorization", "Bearer " + token))
                .build();
        McpSyncClient client = McpClient.sync(transport).build();
        client.initialize();
        return client;
    }

    private static String text(CallToolResult result) {
        return ((TextContent) result.content().getFirst()).text();
    }

    @Test
    void listsAllTools() {
        try (var client = client(token("M-PINE-01", "mcp:read"))) {
            assertThat(client.listTools().tools()).extracting(Tool::name).containsExactlyInAnyOrder(
                    "get_transaction", "search_transactions", "settlement_summary", "initiate_refund");
        }
    }

    @Test
    void readsOnlyTheCallersMerchantData() {
        try (var client = client(token("M-PINE-01", "mcp:read"))) {
            var own = client.callTool(new CallToolRequest("get_transaction", Map.of("transactionId", "TXN-1002")));
            assertThat(own.isError()).isFalse();
            assertThat(text(own)).contains("\"amountPaise\":1150000");

            var other = client.callTool(new CallToolRequest("get_transaction", Map.of("transactionId", "TXN-2001")));
            assertThat(other.isError()).isTrue();
            assertThat(text(other)).contains("not found");

            var summary = client.callTool(new CallToolRequest("settlement_summary", Map.of("date", "2026-12-15")));
            assertThat(text(summary)).contains("\"grossPaise\":1399900").contains("\"failedCount\":1");
        }
    }

    @Test
    void refundNeedsRefundScopeAndIsIdempotent() {
        var args = Map.<String, Object>of("transactionId", "TXN-1004", "amountPaise", 99_900,
                "idempotencyKey", "order-77-return", "reason", "Item returned");

        try (var readOnly = client(token("M-PINE-01", "mcp:read"))) {
            var denied = readOnly.callTool(new CallToolRequest("initiate_refund", args));
            assertThat(denied.isError()).isTrue();
            assertThat(text(denied)).contains("mcp:refund");
        }
        try (var client = client(token("M-PINE-01", "mcp:read mcp:refund"))) {
            String first = text(client.callTool(new CallToolRequest("initiate_refund", args)));
            String retry = text(client.callTool(new CallToolRequest("initiate_refund", args)));
            assertThat(retry).isEqualTo(first);

            var txn = client.callTool(new CallToolRequest("get_transaction", Map.of("transactionId", "TXN-1004")));
            assertThat(text(txn)).contains("\"refundedPaise\":99900").contains("PARTIALLY_REFUNDED");
        }
    }

    @Test
    void rejectsMissingOrForeignTokens() throws Exception {
        var http = HttpClient.newHttpClient();
        var noToken = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/mcp"))
                .POST(HttpRequest.BodyPublishers.ofString("{}")).header("Content-Type", "application/json").build();
        assertThat(http.send(noToken, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(401);

        String wrongAudience = DevTokens.mint(SECRET, "merchant-ops-auth", "some-other-api", "M-PINE-01", "mcp:read");
        assertThatThrownBy(() -> client(wrongAudience)).isInstanceOf(RuntimeException.class);
    }
}

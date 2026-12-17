package io.github.abhishekumar09.merchantops;

import java.time.LocalDate;
import java.util.List;

import io.github.abhishekumar09.merchantops.PaymentStore.Refund;
import io.github.abhishekumar09.merchantops.PaymentStore.Status;
import io.github.abhishekumar09.merchantops.PaymentStore.Transaction;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;

/**
 * MCP tools for AI agents. The merchant is never a tool argument: it comes from the verified
 * JWT, so a prompt-injected agent cannot read or refund another merchant's payments.
 */
@Service
class MerchantOpsTools {

    static final String READ = "mcp:read";
    static final String REFUND = "mcp:refund";
    private static final int MAX_RESULTS = 50;

    private final PaymentStore store;

    MerchantOpsTools(PaymentStore store) {
        this.store = store;
    }

    record SettlementSummary(String merchantId, LocalDate date, int capturedCount, long grossPaise,
                             long refundedPaise, long netPaise, int failedCount) {}

    @Tool(name = "get_transaction", description = "Get one payment transaction of the caller's merchant by its ID.")
    Transaction getTransaction(@ToolParam(description = "Transaction ID, e.g. TXN-1001") String transactionId) {
        String merchantId = merchant(READ);
        return store.find(merchantId, transactionId)
                .orElseThrow(() -> new IllegalArgumentException("Transaction not found: " + transactionId));
    }

    @Tool(name = "search_transactions",
          description = "List the caller's merchant transactions, newest first, optionally filtered by status.")
    List<Transaction> searchTransactions(
            @ToolParam(required = false, description = "CAPTURED, PARTIALLY_REFUNDED, REFUNDED or FAILED") Status status,
            @ToolParam(required = false, description = "Max results, 1-50, default 20") Integer limit) {
        String merchantId = merchant(READ);
        int n = limit == null ? 20 : Math.clamp(limit, 1, MAX_RESULTS);
        return store.search(merchantId, status, n);
    }

    @Tool(name = "settlement_summary",
          description = "Daily settlement summary (IST calendar day) for the caller's merchant: gross captured, refunds and net, in paise.")
    SettlementSummary settlementSummary(@ToolParam(description = "Date in ISO format, e.g. 2026-12-15") String date) {
        String merchantId = merchant(READ);
        LocalDate day = LocalDate.parse(date);
        List<Transaction> txns = store.onDate(merchantId, day);
        List<Transaction> settled = txns.stream().filter(t -> t.status() != Status.FAILED).toList();
        long gross = settled.stream().mapToLong(Transaction::amountPaise).sum();
        long refunded = settled.stream().mapToLong(Transaction::refundedPaise).sum();
        return new SettlementSummary(merchantId, day, settled.size(), gross, refunded, gross - refunded,
                txns.size() - settled.size());
    }

    @Tool(name = "initiate_refund",
          description = "Refund all or part of a captured transaction. Idempotent: retrying with the same idempotencyKey returns the original refund instead of refunding twice.")
    Refund initiateRefund(
            @ToolParam(description = "Transaction ID to refund") String transactionId,
            @ToolParam(description = "Refund amount in paise; must not exceed the remaining refundable amount") long amountPaise,
            @ToolParam(description = "Unique key for this refund intent; reuse it only when retrying the same refund") String idempotencyKey,
            @ToolParam(description = "Short reason shown to the customer") String reason) {
        String merchantId = merchant(REFUND);
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("idempotencyKey is required");
        }
        return store.refund(merchantId, transactionId, amountPaise, idempotencyKey, reason);
    }

    /** Returns the caller's merchant ID after checking the token carries the required scope. */
    private static String merchant(String scope) {
        if (!(SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken auth)) {
            throw new AccessDeniedException("Unauthenticated");
        }
        boolean hasScope = auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("SCOPE_" + scope));
        if (!hasScope) {
            throw new AccessDeniedException("Token lacks scope " + scope);
        }
        String merchantId = auth.getToken().getClaimAsString("merchant_id");
        if (merchantId == null || merchantId.isBlank()) {
            throw new AccessDeniedException("Token has no merchant_id claim");
        }
        return merchantId;
    }
}

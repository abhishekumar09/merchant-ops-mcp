package io.github.abhishekumar09.merchantops;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Component;

/**
 * In-memory payment ledger seeded with demo data.
 * ponytail: in-memory + one lock; swap for PostgreSQL with a unique (merchant_id, idempotency_key)
 * constraint and row locks when this holds real data or runs more than one instance.
 */
@Component
class PaymentStore {

    static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    enum Status { CAPTURED, PARTIALLY_REFUNDED, REFUNDED, FAILED }

    record Transaction(String id, String merchantId, long amountPaise, long refundedPaise, String currency,
                       String method, Status status, Instant createdAt) {}

    record Refund(String id, String transactionId, long amountPaise, String reason, Instant createdAt) {}

    private final Map<String, Transaction> transactions = new HashMap<>();
    /** key: merchantId + ":" + idempotencyKey */
    private final Map<String, Refund> refundsByKey = new HashMap<>();

    PaymentStore() {
        seed("TXN-1001", "M-PINE-01", 249_900, "UPI", Status.CAPTURED, "2026-12-15T10:15:00Z");
        seed("TXN-1002", "M-PINE-01", 1_150_000, "CARD", Status.CAPTURED, "2026-12-15T12:40:00Z");
        seed("TXN-1003", "M-PINE-01", 89_900, "UPI", Status.FAILED, "2026-12-15T13:05:00Z");
        seed("TXN-1004", "M-PINE-01", 499_900, "CARD", Status.CAPTURED, "2026-12-16T09:30:00Z");
        seed("TXN-1005", "M-PINE-01", 75_000, "WALLET", Status.CAPTURED, "2026-12-16T15:45:00Z");
        seed("TXN-2001", "M-CAFE-02", 32_000, "UPI", Status.CAPTURED, "2026-12-15T08:10:00Z");
        seed("TXN-2002", "M-CAFE-02", 54_500, "CARD", Status.CAPTURED, "2026-12-16T08:20:00Z");
    }

    private void seed(String id, String merchantId, long paise, String method, Status status, String at) {
        transactions.put(id, new Transaction(id, merchantId, paise, 0, "INR", method, status, Instant.parse(at)));
    }

    /** Only returns the transaction if it belongs to the merchant, so one merchant cannot probe another's IDs. */
    synchronized Optional<Transaction> find(String merchantId, String transactionId) {
        return Optional.ofNullable(transactions.get(transactionId)).filter(t -> t.merchantId().equals(merchantId));
    }

    synchronized List<Transaction> search(String merchantId, Status status, int limit) {
        return transactions.values().stream()
                .filter(t -> t.merchantId().equals(merchantId))
                .filter(t -> status == null || t.status() == status)
                .sorted(Comparator.comparing(Transaction::createdAt).reversed())
                .limit(limit)
                .toList();
    }

    synchronized List<Transaction> onDate(String merchantId, LocalDate date) {
        return transactions.values().stream()
                .filter(t -> t.merchantId().equals(merchantId))
                .filter(t -> LocalDate.ofInstant(t.createdAt(), IST).equals(date))
                .toList();
    }

    /**
     * Idempotent refund. Same key + same request returns the original refund (safe agent retries);
     * same key with a different request is rejected.
     */
    synchronized Refund refund(String merchantId, String transactionId, long amountPaise,
                               String idempotencyKey, String reason) {
        String key = merchantId + ":" + idempotencyKey;
        Refund previous = refundsByKey.get(key);
        if (previous != null) {
            if (previous.transactionId().equals(transactionId) && previous.amountPaise() == amountPaise) {
                return previous;
            }
            throw new IllegalStateException("idempotencyKey was already used for a different refund");
        }
        if (amountPaise <= 0) {
            throw new IllegalArgumentException("amountPaise must be positive");
        }
        Transaction txn = find(merchantId, transactionId)
                .orElseThrow(() -> new IllegalArgumentException("Transaction not found: " + transactionId));
        if (txn.status() != Status.CAPTURED && txn.status() != Status.PARTIALLY_REFUNDED) {
            throw new IllegalStateException("Transaction " + transactionId + " is " + txn.status() + " and cannot be refunded");
        }
        long refundable = txn.amountPaise() - txn.refundedPaise();
        if (amountPaise > refundable) {
            throw new IllegalArgumentException("Refund " + amountPaise + " exceeds refundable amount " + refundable);
        }
        long refunded = txn.refundedPaise() + amountPaise;
        Status status = refunded == txn.amountPaise() ? Status.REFUNDED : Status.PARTIALLY_REFUNDED;
        transactions.put(txn.id(), new Transaction(txn.id(), txn.merchantId(), txn.amountPaise(), refunded,
                txn.currency(), txn.method(), status, txn.createdAt()));
        Refund refund = new Refund("RFD-" + UUID.randomUUID(), transactionId, amountPaise, reason, Instant.now());
        refundsByKey.put(key, refund);
        return refund;
    }
}

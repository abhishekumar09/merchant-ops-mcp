package io.github.abhishekumar09.merchantops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.abhishekumar09.merchantops.PaymentStore.Status;
import org.junit.jupiter.api.Test;

class PaymentStoreTest {

    private final PaymentStore store = new PaymentStore();

    @Test
    void retryWithSameKeyDoesNotRefundTwice() {
        var first = store.refund("M-PINE-01", "TXN-1001", 100_000, "k1", "damaged");
        var retry = store.refund("M-PINE-01", "TXN-1001", 100_000, "k1", "damaged");

        assertThat(retry).isEqualTo(first);
        var txn = store.find("M-PINE-01", "TXN-1001").orElseThrow();
        assertThat(txn.refundedPaise()).isEqualTo(100_000);
        assertThat(txn.status()).isEqualTo(Status.PARTIALLY_REFUNDED);
    }

    @Test
    void sameKeyForDifferentRefundIsRejected() {
        store.refund("M-PINE-01", "TXN-1001", 100_000, "k1", "damaged");
        assertThatThrownBy(() -> store.refund("M-PINE-01", "TXN-1001", 50_000, "k1", "damaged"))
                .hasMessageContaining("already used");
    }

    @Test
    void cannotRefundMoreThanRemaining() {
        store.refund("M-PINE-01", "TXN-1001", 200_000, "k1", "partial");
        assertThatThrownBy(() -> store.refund("M-PINE-01", "TXN-1001", 49_901, "k2", "too much"))
                .hasMessageContaining("exceeds refundable amount 49900");

        store.refund("M-PINE-01", "TXN-1001", 49_900, "k3", "rest");
        assertThat(store.find("M-PINE-01", "TXN-1001").orElseThrow().status()).isEqualTo(Status.REFUNDED);
    }

    @Test
    void cannotRefundFailedOrNonPositive() {
        assertThatThrownBy(() -> store.refund("M-PINE-01", "TXN-1003", 1_000, "k1", "x"))
                .hasMessageContaining("FAILED");
        assertThatThrownBy(() -> store.refund("M-PINE-01", "TXN-1001", 0, "k2", "x"))
                .hasMessageContaining("positive");
    }

    @Test
    void merchantCannotSeeOrRefundAnotherMerchantsTransaction() {
        assertThat(store.find("M-CAFE-02", "TXN-1001")).isEmpty();
        assertThatThrownBy(() -> store.refund("M-CAFE-02", "TXN-1001", 1_000, "k1", "x"))
                .hasMessageContaining("not found");
    }
}

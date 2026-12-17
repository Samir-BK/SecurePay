package com.securepay.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class TransferWorkflowPropertiesTest {
    @Test void synchronousDefaultRequiresNoFabricatedPolicy() {
        assertDoesNotThrow(() -> new TransferWorkflowProperties(false,"",Duration.ofMinutes(5)));
    }
    @Test void asyncRequiresExplicitPolicy() {
        assertThrows(IllegalArgumentException.class,() -> new TransferWorkflowProperties(true,"",Duration.ofMinutes(5)));
    }
    @Test void assessmentDeadlineMustBePositiveAndBounded() {
        assertThrows(IllegalArgumentException.class,() -> new TransferWorkflowProperties(true,"approved",Duration.ZERO));
        assertThrows(IllegalArgumentException.class,() -> new TransferWorkflowProperties(true,"approved",Duration.ofMinutes(6)));
    }
}

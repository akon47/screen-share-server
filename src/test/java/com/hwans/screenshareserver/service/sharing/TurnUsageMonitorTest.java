package com.hwans.screenshareserver.service.sharing;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TurnUsageMonitorTest {

    @Test
    void guardIsDisabledWithoutCredentials() {
        var monitor = new TurnUsageMonitor();
        assertFalse(monitor.isEnabled());
        assertTrue(monitor.isRelayAllowed(), "without analytics config the guard must not block relaying");
    }

    @Test
    void budgetComparisonUsesDecimalGigabytes() {
        var monitor = new TurnUsageMonitor();
        ReflectionTestUtils.setField(monitor, "monthlyBudgetGb", 800d);
        assertTrue(monitor.isWithinBudget(799_999_999_999L));
        assertFalse(monitor.isWithinBudget(800_000_000_000L));
        assertFalse(monitor.isWithinBudget(1_000_000_000_000L));
    }
}

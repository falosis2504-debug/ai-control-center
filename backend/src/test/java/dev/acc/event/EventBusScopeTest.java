package dev.acc.event;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class EventBusScopeTest {
    @Test
    void fanOutRespectsProjectScope() {
        EventBus bus = new EventBus();
        bus.subscribe(null);                    // unscoped operator
        bus.subscribe(Set.of("prj_a"));         // scoped to A
        assertThat(bus.recipients("prj_a")).isEqualTo(2);
        assertThat(bus.recipients("prj_b")).isEqualTo(1);   // only the unscoped subscriber
        assertThat(bus.recipients(null)).isEqualTo(1);      // project-less events never reach scoped clients
    }
}

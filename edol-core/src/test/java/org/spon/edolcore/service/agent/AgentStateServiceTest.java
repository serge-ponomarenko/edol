package org.spon.edolcore.service.agent;

import org.junit.jupiter.api.Test;
import org.spon.edolcore.model.dto.AgentHeartbeatDto;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AgentStateServiceTest {
    private final MutableClock clock = new MutableClock();
    private final AgentStateService service = new AgentStateService(clock);
    private final UUID printer = UUID.randomUUID();

    @Test
    void poweredOffPrinterNeverBecomesOnlineFromHeartbeatsOrUploadGrace() {
        for (int i = 0; i < 300; i++) {
            service.update(printer, heartbeat(false));
            service.suppressOffline(printer, Duration.ofMinutes(5));
            assertThat(service.isAgentOnline(printer)).isTrue();
            assertThat(service.isPrinterOnline(printer)).isFalse();
            clock.advance(30);
        }
    }

    @Test
    void evenHealthyHeartbeatsRequireAnObservedPrinterReport() {
        service.update(printer, heartbeat(true));
        assertThat(service.isPrinterOnline(printer)).isFalse();
        service.recordPrinterReport(printer);
        assertThat(service.isPrinterOnline(printer)).isTrue();
        assertThat(service.isPrinterOnline(UUID.randomUUID())).isFalse();
    }

    @Test
    void heartbeatsAndOtherActivityCannotRefreshPrinterTelemetry() {
        service.recordPrinterReport(printer);
        clock.advance(30);
        service.update(printer, heartbeat(true));
        clock.advance(30);
        service.recordActivity(printer);
        assertThat(service.isAgentOnline(printer)).isTrue();
        assertThat(service.isPrinterOnline(printer)).isFalse();
        service.update(printer, heartbeat(true));
        assertThat(service.isPrinterOnline(printer)).isFalse();
        service.recordPrinterReport(printer);
        assertThat(service.isPrinterOnline(printer)).isTrue();
        clock.advance(60);
        assertThat(service.isAgentOnline(printer)).isFalse();
        assertThat(service.isPrinterOnline(printer)).isFalse();
    }

    @Test
    void explicitPrinterDisconnectInvalidatesOldTelemetryAndUploadGrace() {
        service.recordPrinterReport(printer);
        service.suppressOffline(printer, Duration.ofMinutes(5));
        service.update(printer, heartbeat(false));
        assertThat(service.isPrinterOnline(printer)).isFalse();
        service.update(printer, heartbeat(true));
        assertThat(service.isPrinterOnline(printer)).isFalse();
        service.recordPrinterReport(printer);
        assertThat(service.isPrinterOnline(printer)).isTrue();
    }

    @Test
    void uploadGracePreservesOnlyPreviouslyOnlinePrinterAndExpires() {
        service.recordPrinterReport(printer);
        service.suppressOffline(printer, Duration.ofMinutes(5));
        clock.advance(61);
        assertThat(service.isAgentOnline(printer)).isFalse();
        assertThat(service.isPrinterOnline(printer)).isTrue();
        service.clearOfflineSuppression(printer);
        assertThat(service.isPrinterOnline(printer)).isFalse();
        service.suppressOffline(printer, Duration.ofMinutes(5));
        assertThat(service.isPrinterOnline(printer)).isFalse();
        service.recordPrinterReport(printer);
        service.suppressOffline(printer, Duration.ofMinutes(5));
        clock.advance(300);
        assertThat(service.isPrinterOnline(printer)).isFalse();
    }

    private static AgentHeartbeatDto heartbeat(boolean printerHealthy) {
        var heartbeat = new AgentHeartbeatDto();
        heartbeat.setWifiConnected(true);
        heartbeat.setEdolConnected(true);
        heartbeat.setBambuConnected(printerHealthy);
        heartbeat.setBambuHealthy(printerHealthy);
        return heartbeat;
    }

    private static class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-11-29T10:00:00Z");
        void advance(long seconds) { now = now.plusSeconds(seconds); }
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
    }
}

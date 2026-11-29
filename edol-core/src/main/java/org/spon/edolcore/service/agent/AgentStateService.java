package org.spon.edolcore.service.agent;

import org.spon.edolcore.model.dto.AgentHeartbeatDto;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class AgentStateService {
    private static final Duration FRESHNESS = Duration.ofSeconds(60);
    private final Map<UUID, AgentState> states = new ConcurrentHashMap<>();
    private final Clock clock;

    public AgentStateService() {
        this(Clock.systemUTC());
    }

    AgentStateService(Clock clock) {
        this.clock = clock;
    }

    public void update(UUID printerId, AgentHeartbeatDto heartbeat) {
        Instant now = clock.instant();
        boolean printerHealthy = heartbeat.isWifiConnected()
                && heartbeat.isBambuConnected() && heartbeat.isBambuHealthy();
        states.compute(printerId, (id, previous) -> new AgentState(now,
                printerHealthy && previous != null ? previous.lastPrinterReport() : null,
                printerHealthy && previous != null ? previous.suppressOfflineUntil() : null));
    }

    public boolean isAgentOnline(UUID printerId) {
        AgentState state = states.get(printerId);
        return state != null && fresh(state.lastActivity(), clock.instant());
    }

    public boolean isPrinterOnline(UUID printerId) {
        AgentState state = states.get(printerId);
        if (state == null || state.lastPrinterReport() == null) return false;
        Instant now = clock.instant();
        return (fresh(state.lastActivity(), now) && fresh(state.lastPrinterReport(), now))
                || (state.suppressOfflineUntil() != null && now.isBefore(state.suppressOfflineUntil()));
    }

    public void recordPrinterReport(UUID printerId) {
        Instant now = clock.instant();
        states.compute(printerId, (id, previous) -> new AgentState(now, now,
                previous == null ? null : previous.suppressOfflineUntil()));
    }

    public void recordActivity(UUID printerId) {
        Instant now = clock.instant();
        states.compute(printerId, (id, previous) -> new AgentState(now,
                previous == null ? null : previous.lastPrinterReport(),
                previous == null ? null : previous.suppressOfflineUntil()));
    }

    public void suppressOffline(UUID printerId, Duration duration) {
        Instant now = clock.instant();
        states.computeIfPresent(printerId, (id, previous) ->
                fresh(previous.lastPrinterReport(), now)
                        ? new AgentState(previous.lastActivity(), previous.lastPrinterReport(), now.plus(duration))
                        : previous);
    }

    public void clearOfflineSuppression(UUID printerId) {
        states.computeIfPresent(printerId, (id, previous) ->
                new AgentState(previous.lastActivity(), previous.lastPrinterReport(), null));
    }

    private static boolean fresh(Instant observed, Instant now) {
        return observed != null && now.isBefore(observed.plus(FRESHNESS));
    }

    private record AgentState(Instant lastActivity, Instant lastPrinterReport, Instant suppressOfflineUntil) { }
}

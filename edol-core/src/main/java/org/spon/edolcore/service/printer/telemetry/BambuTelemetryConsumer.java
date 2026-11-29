package org.spon.edolcore.service.printer.telemetry;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.spon.edolcore.persistence.printer.PrinterConnectionMode;
import org.spon.edolcore.service.LogContextFactory;
import org.spon.edolcore.service.PrinterStateService;
import org.spon.edolcore.service.agent.AgentStateService;
import org.spon.edolcore.service.printer.connectivity.PrinterConnectivityStateService;
import org.spon.edolcore.service.printer.management.PrinterManagementService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class BambuTelemetryConsumer {

    private final PrinterStateService stateService;
    private final PrinterManagementService printerManagementService;
    private final ObjectMapper mapper = new ObjectMapper();
    private final LogContextFactory logContextFactory;
    private final PrinterConnectivityStateService printerConnectivityStateService;
    private final AgentStateService agentStateService;

    @Value("${bambu.show-raw-mqtt}")
    private boolean showRawMqttMessages;

    public void consume(
            UUID printerId,
            byte[] payload
    ) {
        try {
            JsonNode root = mapper.readTree(payload);

            PrinterConnectionMode connectionMode = printerManagementService
                    .getPrinter(printerId)
                    .getConnectionMode();

            String connection = PrinterConnectionMode.AGENT.equals(connectionMode) ? "A" : "D";  // D - direct connection, A - agent connectio

            if (showRawMqttMessages) {
                logContextFactory
                        .session(
                                log.atInfo(),
                                printerId,
                                stateService.getState(printerId).getSessionId()
                        )
                        .log(
                                "[{}] {}", connection, root
                        );
            }

            if (root != null && root.path("print").isObject()) {
                stateService.update(
                        printerId,
                        root.get("print")
                );
                if (connectionMode == PrinterConnectionMode.AGENT) {
                    agentStateService.recordPrinterReport(printerId);
                }
                if (connectionMode != PrinterConnectionMode.AGENT || agentStateService.isPrinterOnline(printerId)) {
                    printerConnectivityStateService.setConnected(printerId);
                }
            }

        } catch (Exception e) {
            logContextFactory
                    .session(
                            log.atError(),
                            printerId,
                            stateService.getState(printerId).getSessionId()
                    )
                    .log(
                            "Cannot process printer telemetry", e
                    );
        }
    }
}

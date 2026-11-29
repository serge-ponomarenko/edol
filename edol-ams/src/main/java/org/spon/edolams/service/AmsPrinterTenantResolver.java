package org.spon.edolams.service;

import jakarta.annotation.PostConstruct;
import org.spon.edol.deployment.DeploymentMode;
import org.spon.edolams.config.AmsPrinterTenantProperties;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.web.client.RestClient;
import org.springframework.http.HttpStatus;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

@Component
public class AmsPrinterTenantResolver {

    private final DeploymentMode deploymentMode;
    private final AmsPrinterTenantProperties properties;
    private final AmsTenantContext tenantContext;
    private final RestClient coreClient;
    private Map<UUID, UUID> tenantsByPrinter = Map.of();

    public AmsPrinterTenantResolver(
            DeploymentMode deploymentMode,
            AmsPrinterTenantProperties properties,
            AmsTenantContext tenantContext,
            @Qualifier("edolCoreRestClient") RestClient coreClient
    ) {
        this.deploymentMode = deploymentMode;
        this.properties = properties;
        this.tenantContext = tenantContext;
        this.coreClient = coreClient;
    }

    @PostConstruct
    void validateMappings() {
        if (deploymentMode != DeploymentMode.SECURE_MULTI_TENANT) {
            return;
        }
        Map<UUID, UUID> mappings = new HashMap<>();
        for (AmsPrinterTenantProperties.PrinterTenant mapping : properties.mappings()) {
            if (mapping.printerId() == null || mapping.tenantId() == null
                    || mappings.putIfAbsent(mapping.printerId(), mapping.tenantId()) != null) {
                throw new IllegalStateException("AMS printer tenant mappings must be complete and unique");
            }
        }
        tenantsByPrinter = Map.copyOf(mappings);
    }

    public <T> T withPrinter(UUID printerId, Supplier<T> work) {
        AmsTenantContext.Scope scope = openForPrinter(printerId);
        try {
            return work.get();
        } finally {
            if (scope != null) {
                scope.close();
            }
        }
    }

    public void withPrinter(UUID printerId, Runnable work) {
        withPrinter(printerId, () -> {
            work.run();
            return null;
        });
    }

    public AmsTenantContext.Scope openForEnvelope(UUID printerId, UUID tenantId) {
        if (deploymentMode != DeploymentMode.SECURE_MULTI_TENANT) {
            return null;
        }
        UUID mappedTenant = tenantsByPrinter.get(printerId);
        if (mappedTenant != null && !mappedTenant.equals(tenantId)) {
            throw new IllegalArgumentException("AMS MQTT tenant does not own mapped printer " + printerId);
        }
        AmsTenantContext.Scope scope = tenantContext.open(tenantId);
        try {
            // Core verifies persisted ownership under this candidate tenant before any handler runs.
            // Do not cache event-derived mappings or use them for trusted-LAN ingress.
            var response = coreClient.get().uri("/api/printers/{printerId}/state", printerId)
                    .retrieve().toBodilessEntity();
            if (response.getStatusCode() != HttpStatus.OK) {
                throw new IllegalStateException("Core did not confirm printer ownership");
            }
            return scope;
        } catch (RuntimeException exception) {
            scope.close();
            throw exception;
        }
    }

    private AmsTenantContext.Scope openForPrinter(UUID printerId) {
        if (deploymentMode != DeploymentMode.SECURE_MULTI_TENANT) {
            return null;
        }
        return tenantContext.open(mappedTenant(printerId));
    }

    private UUID mappedTenant(UUID printerId) {
        UUID tenantId = tenantsByPrinter.get(printerId);
        if (tenantId == null) {
            throw new UnmappedAmsPrinterException(printerId);
        }
        return tenantId;
    }
}

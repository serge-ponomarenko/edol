package org.spon.edolams.service;

import org.junit.jupiter.api.Test;
import org.spon.edol.deployment.DeploymentMode;
import org.spon.edolams.config.AmsPrinterTenantProperties;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AmsPrinterTenantResolverTest {

    @Test
    void opensOnlyTheMappedTenantForAPrinter() {
        UUID printerId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        AmsTenantContext context = new AmsTenantContext();
        AmsPrinterTenantResolver resolver = resolver(context, printerId, tenantId);

        resolver.withPrinter(printerId, () -> assertThat(context.currentTenantId()).isEqualTo(tenantId));

        AtomicBoolean downstreamWorkRan = new AtomicBoolean();

        UUID unknownPrinter = UUID.randomUUID();
        assertThatThrownBy(() -> resolver.withPrinter(unknownPrinter, () -> {
            downstreamWorkRan.set(true);
        }))
                .isInstanceOf(UnmappedAmsPrinterException.class);
        assertThat(downstreamWorkRan).isFalse();
    }

    @Test
    void rejectsEnvelopeWhoseTenantDoesNotOwnTheMappedPrinter() {
        UUID printerId = UUID.randomUUID();
        AmsPrinterTenantResolver resolver = resolver(new AmsTenantContext(), printerId, UUID.randomUUID());

        UUID foreignTenant = UUID.randomUUID();
        assertThatThrownBy(() -> resolver.openForEnvelope(printerId, foreignTenant))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void startsWithoutMappingsAndFailsClosedWhenCoreIsUnavailable() {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.registerBean(AmsPrinterTenantResolver.class, () -> new AmsPrinterTenantResolver(
                DeploymentMode.SECURE_MULTI_TENANT,
                new AmsPrinterTenantProperties(List.of()),
                new AmsTenantContext(), rejectingCoreClient()
        ));

        context.refresh();
        AmsPrinterTenantResolver resolver = context.getBean(AmsPrinterTenantResolver.class);
        AtomicBoolean workRan = new AtomicBoolean();
        UUID unknownPrinter = UUID.randomUUID();
        UUID unknownTenant = UUID.randomUUID();
        assertThatThrownBy(() -> resolver.withPrinter(unknownPrinter, () -> workRan.set(true)))
                .isInstanceOf(UnmappedAmsPrinterException.class);
        assertThatThrownBy(() -> resolver.openForEnvelope(unknownPrinter, unknownTenant))
                .isInstanceOf(org.springframework.web.client.ResourceAccessException.class);
        assertThat(workRan).isFalse();
        context.close();
    }

    private org.springframework.web.client.RestClient rejectingCoreClient() {
        return org.springframework.web.client.RestClient.builder().baseUrl("https://core.test")
                .requestInterceptor((request, body, execution) -> {
                    throw new org.springframework.web.client.ResourceAccessException("Core unavailable");
                }).build();
    }

    @Test
    void verifiesUnmappedEnvelopeWithCoreAndRestoresScopeOnEveryFailure() {
        UUID printer = UUID.randomUUID();
        UUID tenant = UUID.randomUUID();
        AmsTenantContext context = new AmsTenantContext();
        var tokens = org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        var provider = org.mockito.Mockito.mock(AmsServiceAccessTokenProvider.class);
        org.mockito.Mockito.when(tokens.getIfAvailable()).thenReturn(provider);
        org.mockito.Mockito.when(provider.accessTokenValue()).thenReturn("synthetic-service-token");
        var builder = org.springframework.web.client.RestClient.builder().baseUrl("https://core.test")
                .requestInterceptor(new org.spon.edolams.config.AmsTenantPropagationInterceptor(context, tokens));
        var server = org.springframework.test.web.client.MockRestServiceServer.bindTo(builder).build();
        var resolver = new AmsPrinterTenantResolver(DeploymentMode.SECURE_MULTI_TENANT,
                new AmsPrinterTenantProperties(List.of()), context, builder.build());
        resolver.validateMappings();
        String uri = "https://core.test/api/printers/" + printer + "/state";
        server.expect(org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo(uri))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.header("X-EDOL-Tenant-Id", tenant.toString()))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.header("Authorization", "Bearer synthetic-service-token"))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess("{}", org.springframework.http.MediaType.APPLICATION_JSON));
        for (int status : List.of(403, 404, 500, 302, 204)) {
            server.expect(org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo(uri))
                    .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withStatus(org.springframework.http.HttpStatus.valueOf(status)));
        }
        try (var scope = resolver.openForEnvelope(printer, tenant)) {
            assertThat(context.currentTenantId()).isEqualTo(tenant);
        }
        assertThatThrownBy(context::currentTenantId).isInstanceOf(IllegalStateException.class);
        for (int attempt = 0; attempt < 5; attempt++) {
            UUID foreignTenant = UUID.randomUUID();
            assertThatThrownBy(() -> resolver.openForEnvelope(printer, foreignTenant)).isInstanceOf(RuntimeException.class);
            assertThatThrownBy(context::currentTenantId).isInstanceOf(IllegalStateException.class);
        }
        assertThatThrownBy(() -> resolver.withPrinter(printer, () -> {})).isInstanceOf(UnmappedAmsPrinterException.class);
        server.verify();
    }

    private AmsPrinterTenantResolver resolver(AmsTenantContext context, UUID printerId, UUID tenantId) {
        AmsPrinterTenantResolver resolver = new AmsPrinterTenantResolver(
                DeploymentMode.SECURE_MULTI_TENANT,
                new AmsPrinterTenantProperties(List.of(new AmsPrinterTenantProperties.PrinterTenant(printerId, tenantId))),
                context, rejectingCoreClient()
        );
        resolver.validateMappings();
        return resolver;
    }
}

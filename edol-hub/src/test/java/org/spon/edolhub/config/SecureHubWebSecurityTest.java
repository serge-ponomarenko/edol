package org.spon.edolhub.config;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.spon.edolhub.controller.TenantSelectionController;
import org.spon.edolhub.model.entity.Tenant;
import org.spon.edolhub.model.entity.TenantMembership;
import org.spon.edolhub.service.IdentityContext;
import org.spon.edolhub.service.JitProvisioningService;
import org.spon.edolhub.service.PrinterAccessService;
import org.spon.edolhub.service.TenantContext;
import org.spon.edolhub.service.TenantMembershipService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.security.oauth2.client.autoconfigure.OAuth2ClientAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.web.OAuth2LoginAuthenticationFilter;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.oidc.IdTokenClaimNames;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.session.ChangeSessionIdAuthenticationStrategy;
import org.springframework.security.web.authentication.session.CompositeSessionAuthenticationStrategy;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.util.UriComponentsBuilder;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;

@WebMvcTest(
        controllers = {org.spon.edolhub.controller.SpoolChangeController.class, TenantSelectionController.class, org.spon.edolhub.controller.CorePrinterProxyController.class,
                org.spon.edolhub.controller.TelegramSettingsController.class,
                org.spon.edolhub.controller.NotifyTelegramConfigurationController.class},
        properties = {"edol.deployment.mode=secure-multi-tenant", "edol-core.url=http://synthetic.invalid"},
        excludeAutoConfiguration = OAuth2ClientAutoConfiguration.class
)
@Import({
        SecurityConfig.class,
        OidcLoginSuccessHandler.class,
        HubSessionExpiryFilter.class,
        ActiveTenantContextFilter.class,
        AmsCompatibilityIngressFilter.class,
        IdentityContext.class,
        TenantContext.class,
        org.spon.edolhub.service.TenantOwnerAuthorizationService.class,
        SecureHubWebSecurityTest.OAuthClientTestConfiguration.class
})
class SecureHubWebSecurityTest {

    private static final String ISSUER = "https://identity.example/realms/edol";
    private static final String SUBJECT = "subject-1";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private SecurityFilterChain secureSecurityFilterChain;

    @Autowired
    private TenantContext tenantContext;

    @Autowired
    private org.springframework.web.context.WebApplicationContext webContext;

    @BeforeEach
    void installSecurityChainWithoutDuplicateServletFilterRegistration() {
        mockMvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(webContext)
                .apply(org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity())
                .build();
    }

    @MockitoBean
    private org.springframework.web.client.RestTemplate restTemplate;

    @MockitoBean
    private TenantMembershipService membershipService;

    @MockitoBean
    private JitProvisioningService provisioningService;

    @MockitoBean
    private PrinterAccessService printerAccessService;

    @MockitoBean
    private org.spon.edolhub.service.TenantTelegramSettingsService telegramSettings;

    @MockitoBean
    private org.spon.edolhub.repository.FilamentSpoolRepository spoolRepository;

    @Test
    void spoolButtonRequiresActiveBrowserTenantCsrfAndOwnedResources() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID printer = UUID.randomUUID();
        MockHttpSession session = authenticatedSession();
        session.setAttribute(HubSessionAttributes.ACTIVE_TENANT_ID, tenant);
        when(membershipService.hasActiveMembership(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(tenant)))
                .thenReturn(true);
        var material = new org.spon.edolhub.model.entity.MaterialType();
        material.setName("PLA");
        var filament = new org.spon.edolhub.model.entity.Filament();
        filament.setColorHex("#123456");
        filament.setMaterialType(material);
        var spool = new org.spon.edolhub.model.entity.FilamentSpool();
        spool.setFilament(filament);
        when(spoolRepository.findByIdAndFilamentTenantId(9L, tenant)).thenAnswer(invocation -> {
            org.assertj.core.api.Assertions.assertThat(tenantContext.getCurrentTenantId()).isEqualTo(tenant);
            return java.util.Optional.of(spool);
        });
        String path = "/s/" + printer + "/9/3";
        mockMvc.perform(post(path).session(session)).andExpect(status().isForbidden());
        mockMvc.perform(post(path).session(session).with(csrf().useInvalidToken())).andExpect(status().isForbidden());
        org.mockito.Mockito.verifyNoInteractions(restTemplate, spoolRepository, printerAccessService);
        mockMvc.perform(post(path).session(session).with(csrf())).andExpect(redirectedUrl("/s/9"));
        verify(printerAccessService).getPrinter(printer);
        verify(restTemplate).exchange(org.mockito.ArgumentMatchers.eq("http://synthetic.invalid/api/printers/" + printer + "/commands/spool-change"),
                org.mockito.ArgumentMatchers.eq(org.springframework.http.HttpMethod.POST),
                org.mockito.ArgumentMatchers.any(org.springframework.http.HttpEntity.class), org.mockito.ArgumentMatchers.eq(String.class));
        org.mockito.Mockito.clearInvocations(restTemplate);
        mockMvc.perform(post("/s/" + printer + "/10/3").session(session).with(csrf())).andExpect(status().isNotFound());
        UUID foreignPrinter = UUID.randomUUID();
        doThrow(new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND))
                .when(printerAccessService).getPrinter(foreignPrinter);
        mockMvc.perform(post("/s/" + foreignPrinter + "/9/3").session(session).with(csrf())).andExpect(status().isNotFound());
        when(membershipService.hasActiveMembership(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(tenant)))
                .thenReturn(false);
        mockMvc.perform(post(path).session(session).with(csrf())).andExpect(redirectedUrl("/tenants/select"));
        mockMvc.perform(post(path).session(authenticatedSession()).with(csrf())).andExpect(redirectedUrl("/tenants/select"));
        mockMvc.perform(post(path).with(csrf()).with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()
                .jwt(jwt -> jwt.claim("azp", "edol-ams-service"))
                .authorities(AuthorityUtils.createAuthorityList("SCOPE_tenant.context")))
                .header("X-EDOL-Tenant-Id", tenant.toString())).andExpect(status().isForbidden());
        org.mockito.Mockito.verifyNoInteractions(restTemplate);
    }

    @Test
    void amsBearerIngressRequiresClientScopesTenantAndIgnoresBrowserSession() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID printer = UUID.randomUUID();
        String path = "/s/" + printer + "/9/3";
        var material = new org.spon.edolhub.model.entity.MaterialType();
        material.setName("PLA");
        var filament = new org.spon.edolhub.model.entity.Filament();
        filament.setColorHex("#123456");
        filament.setMaterialType(material);
        var spool = new org.spon.edolhub.model.entity.FilamentSpool();
        spool.setFilament(filament);
        when(spoolRepository.findByIdAndFilamentTenantId(9L, tenant)).thenAnswer(invocation -> {
            org.assertj.core.api.Assertions.assertThat(tenantContext.getCurrentTenantId()).isEqualTo(tenant);
            return java.util.Optional.of(spool);
        });
        mockMvc.perform(post(path).header("Authorization", "Bearer trusted-ams")
                        .header("X-EDOL-Tenant-Id", tenant.toString()))
                .andExpect(redirectedUrl("/s/9"));
        verify(restTemplate).exchange(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq(org.springframework.http.HttpMethod.POST),
                org.mockito.ArgumentMatchers.any(org.springframework.http.HttpEntity.class), org.mockito.ArgumentMatchers.eq(String.class));
        org.mockito.Mockito.clearInvocations(restTemplate);
        for (String token : java.util.List.of("wrong-client", "missing-tenant-scope", "missing-spool-scope")) {
            mockMvc.perform(post(path).header("Authorization", "Bearer " + token)
                    .header("X-EDOL-Tenant-Id", tenant.toString())).andExpect(status().isForbidden());
        }
        mockMvc.perform(post(path).header("Authorization", "Bearer trusted-ams")).andExpect(status().isBadRequest());
        mockMvc.perform(post(path).header("Authorization", "Bearer trusted-ams")
                .header("X-EDOL-Tenant-Id", tenant.toString(), UUID.randomUUID().toString())).andExpect(status().isBadRequest());
        mockMvc.perform(post("/s/" + printer + "/10/3").header("Authorization", "Bearer trusted-ams")
                .header("X-EDOL-Tenant-Id", UUID.randomUUID().toString())).andExpect(status().isNotFound());
        MockHttpSession browser = authenticatedSession();
        browser.setAttribute(HubSessionAttributes.ACTIVE_TENANT_ID, tenant);
        mockMvc.perform(post(path).session(browser).header("Authorization", "Bearer invalid-token")
                .header("X-EDOL-Tenant-Id", tenant.toString())).andExpect(status().isUnauthorized());
        org.mockito.Mockito.verifyNoInteractions(restTemplate);
        org.assertj.core.api.Assertions.assertThat(tenantContext.hasCurrentTenant()).isFalse();
    }

    @Test
    void telegramSettingsRequireOwnerAndCsrfAndNeverReturnTheStoredToken() throws Exception {
        UUID tenant = UUID.randomUUID();
        MockHttpSession session = authenticatedSession();
        session.setAttribute(HubSessionAttributes.ACTIVE_TENANT_ID, tenant);
        when(membershipService.hasActiveMembership(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(tenant)))
                .thenReturn(true);
        mockMvc.perform(get("/settings/telegram").session(session)).andExpect(status().isForbidden());
        when(membershipService.hasActiveOwnerMembership(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(tenant)))
                .thenReturn(true);
        when(telegramSettings.status()).thenReturn(new org.spon.edolhub.service.TenantTelegramSettingsService.Status(true, -100L, true, true));
        mockMvc.perform(get("/settings/telegram").session(session))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().string(containsString("A token is saved.")));
        mockMvc.perform(post("/settings/telegram").session(session).param("botToken", "fake-test-token"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/settings/telegram").session(session).with(csrf())
                        .param("enabled", "true").param("chatId", "-100").param("botToken", "fake-test-token"))
                .andExpect(redirectedUrl("/settings/telegram?saved"));
        verify(telegramSettings).save(true, -100L, "fake-test-token", false);
        verify(telegramSettings, never()).runtimeSettings();
    }

    @Test
    void telegramInternalSettingsRequireExactNotifyClientScopesAndTenantHeader() throws Exception {
        UUID tenant = UUID.randomUUID();
        var trusted = org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()
                .jwt(jwt -> jwt.claim("azp", "edol-notify-service"))
                .authorities(AuthorityUtils.createAuthorityList("SCOPE_tenant.context", "SCOPE_hub.notify.read"));
        when(telegramSettings.runtimeSettings()).thenAnswer(invocation -> {
            org.assertj.core.api.Assertions.assertThat(tenantContext.getCurrentTenantId()).isEqualTo(tenant);
            return new org.spon.edolhub.service.TenantTelegramSettingsService.RuntimeSettings(true, -100L, "fake-test-token");
        });
        mockMvc.perform(get("/internal/notify/telegram/settings").with(trusted)
                        .header("X-EDOL-Tenant-Id", tenant.toString()))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"));
        mockMvc.perform(get("/internal/notify/telegram/settings").with(trusted))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/internal/notify/telegram/settings").with(trusted)
                        .header("X-EDOL-Tenant-Id", tenant.toString(), UUID.randomUUID().toString()))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/internal/notify/telegram/tenants")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()
                                .jwt(jwt -> jwt.claim("azp", "edol-ams-service"))
                                .authorities(AuthorityUtils.createAuthorityList("SCOPE_tenant.context", "SCOPE_hub.notify.read"))))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/internal/notify/telegram/tenants")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()
                                .jwt(jwt -> jwt.claim("azp", "edol-notify-service"))
                                .authorities(AuthorityUtils.createAuthorityList("SCOPE_hub.notify.read"))))
                .andExpect(status().isForbidden());
        MockHttpSession browser = authenticatedSession();
        browser.setAttribute(HubSessionAttributes.ACTIVE_TENANT_ID, tenant);
        when(membershipService.hasActiveMembership(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(tenant)))
                .thenReturn(true);
        mockMvc.perform(get("/internal/notify/telegram/tenants").session(browser))
                .andExpect(status().isForbidden());
    }

    @Test
    void startsAuthorizationCodeLoginWithStateAndPkce() throws Exception {
        mockMvc.perform(get("/oauth2/authorization/edol-keycloak"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", containsString("https://identity.example/authorize?")))
                .andExpect(header().string("Location", containsString("state=")))
                .andExpect(header().string("Location", containsString("code_challenge=")))
                .andExpect(header().string("Location", containsString("code_challenge_method=S256")));
    }

    @Test
    void rejectsTenantSelectionWithoutCsrfToken() throws Exception {
        UUID tenantId = UUID.randomUUID();

        mockMvc.perform(post("/tenants/select")
                        .param("tenantId", tenantId.toString())
                        .session(authenticatedSession()))
                .andExpect(status().isForbidden());

        verify(membershipService, never()).hasActiveMembership(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void rendersTenantNamesForTheSelectionPage() throws Exception {
        Tenant tenant = new Tenant();
        tenant.setId(UUID.randomUUID());
        tenant.setName("Personal tenant");
        TenantMembership membership = new TenantMembership();
        membership.setTenant(tenant);
        when(membershipService.activeMemberships(org.mockito.ArgumentMatchers.any()))
                .thenReturn(java.util.List.of(membership));

        mockMvc.perform(get("/tenants/select").session(authenticatedSession()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Personal tenant")));
    }

    @Test
    void storesOnlyMembershipValidatedTenantInServerSession() throws Exception {
        UUID tenantId = UUID.randomUUID();
        when(membershipService.hasActiveMembership(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(tenantId)))
                .thenReturn(true);
        MockHttpSession session = authenticatedSession();

        mockMvc.perform(post("/tenants/select")
                        .param("tenantId", tenantId.toString())
                        .with(csrf())
                        .session(session))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/"));

        verify(membershipService).hasActiveMembership(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(tenantId));
        org.assertj.core.api.Assertions.assertThat(session.getAttribute(HubSessionAttributes.ACTIVE_TENANT_ID))
                .isEqualTo(tenantId);
    }

    @Test
    void postsLogoutOnlyWithCsrfAndRedirectsAwayFromHub() throws Exception {
        MockHttpSession session = authenticatedSession();

        mockMvc.perform(post("/logout")
                        .with(csrf())
                        .session(session))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", containsString("/")))
                .andExpect(result -> org.assertj.core.api.Assertions.assertThat(
                                UriComponentsBuilder.fromUriString(result.getResponse().getRedirectedUrl())
                                        .build()
                                        .getQueryParams()
                                        .getFirst("post_logout_redirect_uri")
                        )
                        .isEqualTo("http://localhost/"));

        org.assertj.core.api.Assertions.assertThat(session.isInvalid()).isTrue();
    }

    @Test
    void changesTheServerSessionIdWhenOidcAuthenticationSucceeds() {
        OAuth2LoginAuthenticationFilter loginFilter = secureSecurityFilterChain.getFilters().stream()
                .filter(OAuth2LoginAuthenticationFilter.class::isInstance)
                .map(OAuth2LoginAuthenticationFilter.class::cast)
                .findFirst()
                .orElseThrow();
        Object strategy = ReflectionTestUtils.getField(loginFilter, "sessionStrategy");
        org.assertj.core.api.Assertions.assertThat(strategy).isInstanceOf(CompositeSessionAuthenticationStrategy.class);
        java.util.List<?> delegates = (java.util.List<?>) ReflectionTestUtils.getField(strategy, "delegateStrategies");
        org.assertj.core.api.Assertions.assertThat(delegates)
                .anyMatch(ChangeSessionIdAuthenticationStrategy.class::isInstance);

        MockHttpSession session = new MockHttpSession();
        String originalId = session.getId();
        org.springframework.mock.web.MockHttpServletRequest request = new org.springframework.mock.web.MockHttpServletRequest();
        request.setSession(session);

        ((SessionAuthenticationStrategy) strategy).onAuthentication(
                new OAuth2AuthenticationToken(oidcUser(), oidcUser().getAuthorities(), "edol-keycloak"),
                request,
                new org.springframework.mock.web.MockHttpServletResponse()
        );

        org.assertj.core.api.Assertions.assertThat(session.getId()).isNotEqualTo(originalId);
    }

    @Test
    void dashboardCommandRequiresCsrfBeforeAnyCoreCall() throws Exception {
        UUID printer = UUID.randomUUID();
        mockMvc.perform(post("/api/printers/" + printer + "/commands/pause")
                        .session(authenticatedSession()))
                .andExpect(status().isForbidden());
        org.mockito.Mockito.verifyNoInteractions(restTemplate);
    }

    @Test
    void dashboardCommandWithCsrfUsesThePrinterScopedCoreRoute() throws Exception {
        UUID printer = UUID.randomUUID();
        UUID tenant = UUID.randomUUID();
        MockHttpSession session = authenticatedSession();
        session.setAttribute(HubSessionAttributes.ACTIVE_TENANT_ID, tenant);
        when(membershipService.hasActiveMembership(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(tenant)))
                .thenReturn(true);
        when(restTemplate.exchange("http://synthetic.invalid/api/printers/" + printer + "/commands/pause",
                org.springframework.http.HttpMethod.POST, null, String.class))
                .thenReturn(org.springframework.http.ResponseEntity.ok("{}"));
        mockMvc.perform(post("/api/printers/" + printer + "/commands/pause").with(csrf()).session(session))
                .andExpect(status().isOk());
        verify(printerAccessService, org.mockito.Mockito.times(2)).getPrinter(printer);
        verify(restTemplate).exchange("http://synthetic.invalid/api/printers/" + printer + "/commands/pause",
                org.springframework.http.HttpMethod.POST, null, String.class);
    }

    private MockHttpSession authenticatedSession() {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(
                HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
                new SecurityContextImpl(new OAuth2AuthenticationToken(oidcUser(), oidcUser().getAuthorities(), "edol-keycloak"))
        );
        return session;
    }

    private OidcUser oidcUser() {
        OidcIdToken idToken = new OidcIdToken(
                "id-token",
                Instant.now().minusSeconds(60),
                Instant.now().plusSeconds(300),
                Map.of(IdTokenClaimNames.ISS, ISSUER, IdTokenClaimNames.SUB, SUBJECT)
        );
        return new DefaultOidcUser(AuthorityUtils.createAuthorityList("ROLE_USER"), idToken);
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableWebSecurity
    static class OAuthClientTestConfiguration {

        @Bean
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }

        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                if (!java.util.Set.of("trusted-ams", "wrong-client", "missing-tenant-scope", "missing-spool-scope").contains(token)) {
                    throw new org.springframework.security.oauth2.jwt.BadJwtException("Invalid synthetic token");
                }
                String scopes = switch (token) {
                    case "missing-tenant-scope" -> "hub.spool.change";
                    case "missing-spool-scope" -> "tenant.context";
                    default -> "tenant.context hub.spool.read hub.spool.change";
                };
                return org.springframework.security.oauth2.jwt.Jwt.withTokenValue(token)
                        .header("alg", "RS256").subject("service")
                        .claim("azp", token.equals("wrong-client") ? "other-service" : "edol-ams-service")
                        .claim("scope", scopes).issuedAt(Instant.now().minusSeconds(60))
                        .expiresAt(Instant.now().plusSeconds(300)).build();
            };
        }

        @Bean
        ClientRegistrationRepository clientRegistrationRepository() {
            ClientRegistration registration = ClientRegistration.withRegistrationId("edol-keycloak")
                    .clientId("edol-hub-web")
                    .clientSecret("test-only-secret")
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                    .scope("openid", "profile", "email")
                    .authorizationUri("https://identity.example/authorize")
                    .tokenUri("https://identity.example/token")
                    .jwkSetUri("https://identity.example/jwks")
                    .userInfoUri("https://identity.example/userinfo")
                    .userNameAttributeName("sub")
                    .providerConfigurationMetadata(Map.of("end_session_endpoint", "https://identity.example/logout"))
                    .clientName("EDOL Keycloak")
                    .build();
            return new InMemoryClientRegistrationRepository(registration);
        }
    }
}

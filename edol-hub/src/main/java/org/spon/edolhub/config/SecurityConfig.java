package org.spon.edolhub.config;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.annotation.web.configurers.HeadersConfigurer;
import org.springframework.security.oauth2.client.oidc.web.logout.OidcClientInitiatedLogoutSuccessHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.http.HttpMethod;
import org.spon.edolhub.service.TenantContext;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.context.NullSecurityContextRepository;

@Configuration
@RequiredArgsConstructor
public class SecurityConfig {

    private static final String SPOOL_FIND = "/api/spools/find";
    private static final String SPOOL_FIND_BY_ID = "/api/spools/find-by-id";

    private final OidcLoginSuccessHandler oidcLoginSuccessHandler;
    private final HubSessionExpiryFilter hubSessionExpiryFilter;
    private final ActiveTenantContextFilter activeTenantContextFilter;
    private final HubServiceTenantContextFilter hubServiceTenantContextFilter;
    private final ObjectProvider<AmsCompatibilityIngressFilter> amsCompatibilityIngressFilter;
    private final TenantContext tenantContext;

    @Bean
    @ConditionalOnProperty(name = "edol.deployment.mode", havingValue = "home")
    SecurityFilterChain homeSecurityFilterChain(HttpSecurity http) {
        http.csrf(AbstractHttpConfigurer::disable)
                .headers(headers -> headers.frameOptions(HeadersConfigurer.FrameOptionsConfig::sameOrigin))
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll());
        return http.build();
    }

    @Bean
    @Order(1)
    @ConditionalOnProperty(name = "edol.deployment.mode", havingValue = "secure-multi-tenant")
    SecurityFilterChain amsBearerSecurityFilterChain(HttpSecurity http) {
        // Explicit bearer credentials only: never use a browser session on this ingress.
        http.securityMatcher(request -> {
                    String authorization = request.getHeader("Authorization");
                    String path = request.getRequestURI();
                    boolean route = ("POST".equals(request.getMethod()) && path.matches("/s/[^/]+/[^/]+/[^/]+"))
                            || ("GET".equals(request.getMethod())
                            && (path.equals(SPOOL_FIND) || path.equals(SPOOL_FIND_BY_ID)));
                    return route && authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7);
                })
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .securityContext(context -> context.securityContextRepository(new NullSecurityContextRepository()))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, SPOOL_FIND, SPOOL_FIND_BY_ID)
                        .hasAuthority("SCOPE_hub.spool.read")
                        .requestMatchers(HttpMethod.POST, "/s/*/*/*").hasAuthority("SCOPE_hub.spool.change")
                        .anyRequest().denyAll())
                .oauth2ResourceServer(resourceServer -> resourceServer.jwt(jwt -> { }))
                .addFilterAfter(hubServiceTenantContextFilter, BearerTokenAuthenticationFilter.class);
        return http.build();
    }

    @Bean
    @Order(2)
    @ConditionalOnProperty(name = "edol.deployment.mode", havingValue = "secure-multi-tenant")
    SecurityFilterChain secureSecurityFilterChain(
            HttpSecurity http,
            ClientRegistrationRepository clientRegistrationRepository,
            HttpSessionOAuth2AuthorizedClientRepository authorizedClientRepository,
            OAuth2AuthorizationRequestResolver authorizationRequestResolver
    ) {
        OidcClientInitiatedLogoutSuccessHandler logoutHandler =
                new OidcClientInitiatedLogoutSuccessHandler(clientRegistrationRepository);
        logoutHandler.setPostLogoutRedirectUri("{baseUrl}/");
        AmsCompatibilityIngressFilter amsIngress = amsCompatibilityIngressFilter.getObject();

        http.csrf(csrf -> csrf.ignoringRequestMatchers(amsIngress))
                .headers(headers -> headers.frameOptions(HeadersConfigurer.FrameOptionsConfig::sameOrigin))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/", "/favicon.svg", "/favicon_*.svg", "/img/**", "/css/**", "/js/**", "/error").permitAll()
                        .requestMatchers("/oauth2/**", "/login/**").permitAll()
                        .requestMatchers("/tenants/select").authenticated()
                        .requestMatchers(HttpMethod.GET, "/internal/notify/telegram/tenants", "/internal/notify/telegram/settings")
                        .hasAuthority("SCOPE_hub.notify.read")
                        .requestMatchers(HttpMethod.GET, SPOOL_FIND, SPOOL_FIND_BY_ID)
                        .hasAnyAuthority("SCOPE_hub.spool.read", "ROLE_AMS_COMPATIBILITY")
                        .requestMatchers(HttpMethod.POST, "/s/*/*/*")
                        .access((authentication, context) -> {
                            var caller = authentication.get();
                            boolean browser = caller instanceof OAuth2AuthenticationToken token
                                    && token.getPrincipal() instanceof OidcUser
                                    && tenantContext.hasCurrentTenant();
                            boolean service = caller.getAuthorities().stream().anyMatch(authority ->
                                    authority.getAuthority().equals("SCOPE_hub.spool.change")
                                            || authority.getAuthority().equals("ROLE_AMS_COMPATIBILITY"));
                            return new AuthorizationDecision(browser || service);
                        })
                        .anyRequest().authenticated()
                )
                .oauth2Login(oauth -> oauth
                        .authorizedClientRepository(authorizedClientRepository)
                        .authorizationEndpoint(endpoint -> endpoint.authorizationRequestResolver(authorizationRequestResolver))
                        .successHandler(oidcLoginSuccessHandler)
                )
                .oauth2ResourceServer(resourceServer -> resourceServer.jwt(jwt -> { }))
                .logout(logout -> logout.logoutSuccessHandler(logoutHandler))
                .sessionManagement(session -> session.sessionFixation(fixation -> fixation.changeSessionId()))
                .addFilterAfter(hubSessionExpiryFilter, SecurityContextHolderFilter.class)
                .addFilterAfter(amsIngress, SecurityContextHolderFilter.class)
                .addFilterAfter(hubServiceTenantContextFilter, BearerTokenAuthenticationFilter.class)
                .addFilterAfter(activeTenantContextFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    @Bean
    @ConditionalOnProperty(name = "edol.deployment.mode", havingValue = "secure-multi-tenant")
    HttpSessionOAuth2AuthorizedClientRepository authorizedClientRepository() {
        return new HttpSessionOAuth2AuthorizedClientRepository();
    }

    @Bean
    @ConditionalOnProperty(name = "edol.deployment.mode", havingValue = "secure-multi-tenant")
    OAuth2AuthorizationRequestResolver authorizationRequestResolver(ClientRegistrationRepository registrations) {
        DefaultOAuth2AuthorizationRequestResolver resolver =
                new DefaultOAuth2AuthorizationRequestResolver(registrations, "/oauth2/authorization");
        resolver.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
        return resolver;
    }
}



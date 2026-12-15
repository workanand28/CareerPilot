package com.careerpilot.security;

import com.careerpilot.common.trace.TraceIdFilter;
import jakarta.servlet.DispatcherType;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.web.OAuth2ProtectedResourceMetadataFilter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.DefaultSecurityFilterChain;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/** Only the health address is open. Every other address needs a token from Clerk. */
@Configuration
@EnableConfigurationProperties(WebsiteSettings.class)
class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(
            HttpSecurity http, SecurityErrorHandler errors, SignedInUserConverter users, WebsiteSettings website)
            throws Exception {
        DefaultSecurityFilterChain chain = http
                .authorizeHttpRequests(requests -> requests
                        // Only the server itself can start an ERROR dispatch. Opening /error needs a token.
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/actuator/health").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(server -> server
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(users))
                        .withObjectPostProcessor(answerWith(errors))
                        .authenticationEntryPoint(errors)
                        .accessDeniedHandler(errors))
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint(errors)
                        .accessDeniedHandler(errors))
                .cors(cors -> cors.configurationSource(onlyFrom(website)))
                // The token travels in a header, not in a cookie, so there is no session to protect from CSRF.
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .build();
        // Spring Security opens /.well-known/oauth-protected-resource by itself and has no setting to stop it.
        chain.getFilters().removeIf(OAuth2ProtectedResourceMetadataFilter.class::isInstance);
        return chain;
    }

    /** Which websites may call the API from a browser. The website's own server is not a browser and needs no rule. */
    private static CorsConfigurationSource onlyFrom(WebsiteSettings website) {
        CorsConfiguration rules = new CorsConfiguration();
        rules.setAllowedOrigins(website.origins());
        rules.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE"));
        rules.setAllowedHeaders(List.of(HttpHeaders.AUTHORIZATION, HttpHeaders.CONTENT_TYPE));
        rules.setExposedHeaders(List.of(TraceIdFilter.HEADER));
        rules.setMaxAge(Duration.ofHours(1));
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", rules);
        return source;
    }

    /** By default, Spring turns "Clerk does not answer" into error 500 and never asks our handler. */
    private static ObjectPostProcessor<BearerTokenAuthenticationFilter> answerWith(SecurityErrorHandler errors) {
        return new ObjectPostProcessor<>() {
            @Override
            public <F extends BearerTokenAuthenticationFilter> F postProcess(F filter) {
                filter.setAuthenticationFailureHandler(errors::commence);
                return filter;
            }
        };
    }
}

package com.lineless.queue_service.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            JwtDecoder jwtDecoder,
            JwtAuthenticationConverter jwtAuthenticationConverter
    ) {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session
                        .sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers(HttpMethod.GET,
                                "/actuator/health",
                                "/actuator/health/liveness",
                                "/actuator/health/readiness").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/businesses").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.DELETE, "/api/v1/businesses/*").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST,
                                "/api/v1/businesses/*/business-admin-assignments").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.GET,
                                "/api/v1/businesses/*/business-admin-assignments").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.DELETE,
                                "/api/v1/businesses/*/business-admin-assignments/*").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST,
                                "/api/v1/businesses/*/queue-admin-business-assignments")
                        .authenticated()
                        .requestMatchers(HttpMethod.GET,
                                "/api/v1/businesses/*/queue-admin-business-assignments")
                        .authenticated()
                        .requestMatchers(HttpMethod.DELETE,
                                "/api/v1/businesses/*/queue-admin-business-assignments/*")
                        .authenticated()
                        .requestMatchers(HttpMethod.POST,
                                "/api/v1/businesses/*/queues/*/queue-admin-assignments")
                        .authenticated()
                        .requestMatchers(HttpMethod.GET,
                                "/api/v1/businesses/*/queue-admin-assignments")
                        .authenticated()
                        .requestMatchers(HttpMethod.DELETE,
                                "/api/v1/businesses/*/queues/*/queue-admin-assignments/*")
                        .authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/businesses/mine")
                        .authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/businesses/*/queues")
                        .permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/queues/*/sessions")
                        .permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/sessions/*/entries/mine")
                        .hasRole("USER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/sessions/*/summary")
                        .permitAll()
                        .requestMatchers(
                                HttpMethod.GET,
                                "/api/v1/businesses/public",
                                "/api/v1/businesses/*"
                        ).permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt
                                .decoder(jwtDecoder)
                                .jwtAuthenticationConverter(jwtAuthenticationConverter)));
        return http.build();
    }
}

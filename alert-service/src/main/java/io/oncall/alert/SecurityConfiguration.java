package io.oncall.alert;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.common.ApiResponse;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;

@Configuration
public class SecurityConfiguration {
  @Bean
  UserDetailsService users(OnCallProperties p) {
    var encoder = new BCryptPasswordEncoder();
    return new InMemoryUserDetailsManager(
        User.withUsername("admin")
            .password("{bcrypt}" + encoder.encode(p.adminPassword()))
            .roles("ADMIN")
            .build(),
        User.withUsername("operator")
            .password("{bcrypt}" + encoder.encode(p.operatorPassword()))
            .roles("ONCALL")
            .build());
  }

  @Bean
  SecurityFilterChain chain(HttpSecurity http, ObjectMapper mapper, OnCallProperties p)
      throws Exception {
    return http.csrf(csrf -> csrf.disable())
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(
            a ->
                a.requestMatchers(HttpMethod.GET, "/actuator/health")
                    .permitAll()
                    .requestMatchers(HttpMethod.POST, "/api/v1/alerts/webhook/*")
                    .permitAll()
                    .anyRequest()
                    .authenticated())
        .httpBasic(
            b ->
                b.authenticationEntryPoint(
                    (req, res, e) -> {
                      res.setStatus(401);
                      res.setContentType("application/json;charset=UTF-8");
                      mapper.writeValue(
                          res.getOutputStream(),
                          ApiResponse.of(
                              "UNAUTHORIZED", "请提供有效的访问凭据", null, RequestContext.id(req)));
                    }))
        .exceptionHandling(
            e ->
                e.accessDeniedHandler(
                    (req, res, ex) -> {
                      res.setStatus(403);
                      res.setContentType("application/json;charset=UTF-8");
                      mapper.writeValue(
                          res.getOutputStream(),
                          ApiResponse.of("FORBIDDEN", "无权访问该资源", null, RequestContext.id(req)));
                    }))
        .addFilterBefore(
            new RequestContext(mapper, p.requestsPerMinute()), BasicAuthenticationFilter.class)
        .build();
  }
}

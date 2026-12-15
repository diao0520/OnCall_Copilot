/*
 * Copyright 2026 mumu`n *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.oncall.alert.security;
import io.oncall.alert.platform.OnCallProperties;
import io.oncall.alert.platform.RequestContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.common.ApiResponse;
import jakarta.servlet.DispatcherType;
import org.springframework.boot.actuate.autoconfigure.security.servlet.EndpointRequest;
import org.springframework.boot.autoconfigure.web.servlet.MultipartProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.AndRequestMatcher;
import org.springframework.security.web.util.matcher.DispatcherTypeRequestMatcher;

@Configuration
@EnableConfigurationProperties(MultipartProperties.class)
public class SecurityConfiguration {
  @Bean
  org.springframework.security.authentication.AuthenticationEventPublisher
      authenticationEventPublisher(
          org.springframework.context.ApplicationEventPublisher publisher) {
    return new org.springframework.security.authentication.DefaultAuthenticationEventPublisher(
        publisher);
  }

  @Bean
  SecurityFilterChain chain(
      HttpSecurity http,
      ObjectMapper mapper,
      OnCallProperties p,
      MultipartProperties multipart,
      io.oncall.alert.security.AuthSessions sessions)
      throws Exception {
    return http.csrf(csrf -> csrf.disable())
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(
            a ->
                a.requestMatchers(
                        new AndRequestMatcher(
                            new DispatcherTypeRequestMatcher(DispatcherType.ASYNC),
                            PathPatternRequestMatcher.withDefaults()
                                .matcher(HttpMethod.GET, "/api/v1/diagnoses/*/events")))
                    .permitAll()
                    .requestMatchers(HttpMethod.GET, "/actuator/health")
                    .permitAll()
                    .requestMatchers(EndpointRequest.to("prometheus"))
                    .hasRole("ADMIN")
                    .requestMatchers(HttpMethod.POST, "/api/v1/auth/login")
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
            new RequestContext(
                mapper, p.requestsPerMinute(), multipart.getMaxRequestSize().toBytes()),
            BasicAuthenticationFilter.class)
        .addFilterAfter(
            new io.oncall.alert.security.AuthTokenFilter(sessions, mapper),
            BasicAuthenticationFilter.class)
        .build();
  }
}



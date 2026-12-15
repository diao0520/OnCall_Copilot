/*
 * Copyright 2026 mumu
 *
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

import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.event.AbstractAuthenticationFailureEvent;
import org.springframework.stereotype.Component;

@Component
public class AuthFailureListener {
  private final AuthSessions sessions;

  public AuthFailureListener(AuthSessions sessions) {
    this.sessions = sessions;
  }

  @EventListener
  public void failed(AbstractAuthenticationFailureEvent event) {
    String username = event.getAuthentication().getName();
    if (username != null && username.matches("[A-Za-z0-9._-]{1,100}"))
      sessions.basicFailure(username);
  }

  @EventListener
  public void succeeded(
      org.springframework.security.authentication.event.AuthenticationSuccessEvent event) {
    String username = event.getAuthentication().getName();
    if (username != null && username.matches("[A-Za-z0-9._-]{1,100}"))
      sessions.basicSuccess(username);
  }
}

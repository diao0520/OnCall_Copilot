/*
 * Copyright 2026 mumu
 *
 * Licensed under the MIT + NO CLAUDE License (MITNC-1.0).
 * SPDX-License-Identifier: LicenseRef-MITNC-1.0
 *
 * You may obtain a copy of the License at
 *
 *     https://github.com/the-shop/mitnc/blob/main/LICENSE
 *
 * Section 2 (NO CLAUDE EXCLUSION AND RESERVATION OF RIGHTS) applies:
 * no license, permission, or right of any kind is granted to any Excluded Party.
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

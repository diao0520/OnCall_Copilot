package io.oncall.alert.management;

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

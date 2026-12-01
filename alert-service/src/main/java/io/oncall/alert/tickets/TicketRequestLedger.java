package io.oncall.alert.tickets;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class TicketRequestLedger {
  public record Entry(String hash, String resourceId) {}

  private final TicketPersistence persistence;

  public TicketRequestLedger(TicketPersistence persistence) {
    this.persistence = persistence;
  }

  public Entry find(String key) {
    return persistence.findRequest(key);
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void record(String key, String hash, String resourceId) {
    persistence.recordRequest(key, hash, resourceId);
  }
}

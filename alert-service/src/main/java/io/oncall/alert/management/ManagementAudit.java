package io.oncall.alert.management;

import java.time.Instant;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class ManagementAudit {
  private final SecurityPersistence db;

  public ManagementAudit(SecurityPersistence db) {
    this.db = db;
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void record(
      String type, String resource, long version, String actor, String snapshot, Instant at) {
    db.managementAudit(type, resource, version, actor, snapshot, at);
  }
}

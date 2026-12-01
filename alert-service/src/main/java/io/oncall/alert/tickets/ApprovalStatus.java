package io.oncall.alert.tickets;

public enum ApprovalStatus {
  PENDING,
  APPROVED,
  REJECTED,
  CANCELLED,
  EXPIRED;

  boolean matches(String stored) {
    return name().equals(stored);
  }

  enum Execution {
    NOT_STARTED,
    FAILED,
    SUCCEEDED;

    boolean matches(String stored) {
      return name().equals(stored);
    }
  }

  enum Decision {
    APPROVE(APPROVED),
    REJECT(REJECTED),
    CANCEL(CANCELLED);

    private final ApprovalStatus status;

    Decision(ApprovalStatus status) {
      this.status = status;
    }

    ApprovalStatus target() {
      return status;
    }

    static Decision parse(String value) {
      for (var decision : values()) {
        if (decision.name().equals(value)) return decision;
      }
      return null;
    }
  }
}

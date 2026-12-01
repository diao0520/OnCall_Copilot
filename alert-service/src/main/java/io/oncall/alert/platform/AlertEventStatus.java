package io.oncall.alert.platform;

public enum AlertEventStatus {
  FIRING,
  RESOLVED;

  public static final String VALID_INPUT = "FIRING|RESOLVED";
}

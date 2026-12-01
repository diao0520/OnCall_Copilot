package io.oncall.common;

public class BusinessException extends RuntimeException {
  private final int status;
  private final String code;
  private final Object details;

  public BusinessException(int status, String code, String message) {
    this(status, code, message, null);
  }

  public BusinessException(int status, String code, String message, Object details) {
    super(message);
    this.details = details;
    this.status = status;
    this.code = code;
  }

  public Object details() {
    return details;
  }

  public int status() {
    return status;
  }

  public String code() {
    return code;
  }
}

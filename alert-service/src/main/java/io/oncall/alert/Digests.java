package io.oncall.alert;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.HexFormat;

public final class Digests {
  private Digests() {}

  public static String sha256(String value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  public static String key(String... values) {
    return sha256(
        java.util.Arrays.stream(values)
            .map(v -> v.length() + ":" + v)
            .collect(java.util.stream.Collectors.joining()));
  }
}

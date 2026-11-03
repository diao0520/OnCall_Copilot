package io.oncall.alert.messaging;

public interface MessageTransport {
  void publish(MessageEnvelope envelope) throws Exception;
}

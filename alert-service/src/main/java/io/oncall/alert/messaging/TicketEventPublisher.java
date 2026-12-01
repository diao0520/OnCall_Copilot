package io.oncall.alert.messaging;

public interface TicketEventPublisher {
  void publishTicket(TicketEvent event) throws Exception;
}

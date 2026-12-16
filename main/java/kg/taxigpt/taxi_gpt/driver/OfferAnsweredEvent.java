package kg.taxigpt.taxi_gpt.driver;

// Событие для диспетчера: водитель ответил на предложение (или не ответил)
public record OfferAnsweredEvent(long offerId, long orderId, long driverId,
                                 boolean accepted, boolean timedOut) {
}
package kg.taxigpt.taxi_gpt.map;

/** Событие: машина доехала до точки. Публикуется один раз за движение. */
public record CarArrivedEvent(long driverId, long orderId, ArrivalKind kind) {
}

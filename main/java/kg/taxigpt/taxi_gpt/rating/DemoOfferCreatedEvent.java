package kg.taxigpt.taxi_gpt.rating;

/** Published after the ordinary dispatcher creates an offer to its current top eligible driver. */
public record DemoOfferCreatedEvent(long orderId, long offerId, long driverId,
                                    int rating, double distanceKm, double score, int rank) {
}

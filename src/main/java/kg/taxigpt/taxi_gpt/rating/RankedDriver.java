package kg.taxigpt.taxi_gpt.rating;

// Водитель в списке подбора: id, рейтинг, расстояние по дорогам (км) и итоговые баллы
public record RankedDriver(long driverId, int rating, double distanceKm, double score) {
}
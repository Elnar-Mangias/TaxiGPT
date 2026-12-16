package kg.taxigpt.taxi_gpt.map;

import kg.taxigpt.taxi_gpt.core.Point;

import java.util.List;

/** Маршрут: длина в метрах и точки вдоль дорог. */
public record Route(double lengthM, List<Point> points) {
}
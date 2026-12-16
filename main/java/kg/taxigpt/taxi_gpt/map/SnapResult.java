package kg.taxigpt.taxi_gpt.map;

import kg.taxigpt.taxi_gpt.core.Point;

/** Результат привязки точки к дороге. */
public record SnapResult(Point point, double shiftMeters, long edgeId, double alongEdgeMeters) {
}
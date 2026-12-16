package kg.taxigpt.taxi_gpt.map;

/**
 * Итоги загрузки дорожной сети.
 * edgesSkipped = участки нулевой длины и петли (считаются один раз на отрезок, не на направление).
 */
public record RoadNetworkStats(int waysRead,
                               int nodesSaved,
                               int edgesSaved,
                               int nodesRemovedAsIslands,
                               int edgesSkipped) {
}
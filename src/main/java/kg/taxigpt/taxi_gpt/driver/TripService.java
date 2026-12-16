package kg.taxigpt.taxi_gpt.driver;

import kg.taxigpt.taxi_gpt.client.PriceService;
import kg.taxigpt.taxi_gpt.core.EventService;
import kg.taxigpt.taxi_gpt.core.EventType;
import kg.taxigpt.taxi_gpt.core.Order;
import kg.taxigpt.taxi_gpt.core.OrderService;
import kg.taxigpt.taxi_gpt.core.OrderStatus;
import kg.taxigpt.taxi_gpt.core.Point;
import kg.taxigpt.taxi_gpt.map.RoadRouteService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Действия водителя во время работы и поездки (задача E5). */
@Service
public class TripService {

    private final JdbcTemplate jdbc;
    private final OrderService orderService;
    private final EventService eventService;
    private final RoadRouteService roadRouteService;
    private final PriceService priceService;
    private final EarningsService earningsService;

    public TripService(JdbcTemplate jdbc,
                       OrderService orderService,
                       EventService eventService,
                       RoadRouteService roadRouteService,
                       PriceService priceService,
                       EarningsService earningsService) {
        this.jdbc = jdbc;
        this.orderService = orderService;
        this.eventService = eventService;
        this.roadRouteService = roadRouteService;
        this.priceService = priceService;
        this.earningsService = earningsService;
    }

    // Водитель выходит на линию (нужна известная позиция)
    @Transactional
    public void goOnline(long driverId) {
        Map<String, Object> row = driverRow(driverId);
        if (row.get("lat") == null || row.get("lon") == null) {
            throw new IllegalStateException("Сначала укажите положение");
        }
        jdbc.update("UPDATE drivers SET is_online = true WHERE user_id = ?", driverId);
        eventService.log(EventType.DRIVER_ONLINE, null, driverId, null, "Водитель вышел на линию");
    }

    // Водитель уходит с линии (нельзя, пока занят)
    @Transactional
    public void goOffline(long driverId) {
        Map<String, Object> row = driverRow(driverId);
        if (isBusy(row)) {
            throw new IllegalStateException("Нельзя уйти с линии во время заказа");
        }
        jdbc.update("UPDATE drivers SET is_online = false WHERE user_id = ?", driverId);
        eventService.log(EventType.DRIVER_OFFLINE, null, driverId, null, "Водитель ушёл с линии");
    }

    // Задать положение: точка привязывается к дороге
    @Transactional
    public Point setPosition(long driverId, double lat, double lon) {
        Map<String, Object> row = driverRow(driverId);
        if (isBusy(row)) {
            throw new IllegalStateException("Водитель занят: положением управляет автопилот");
        }
        Point snapped = roadRouteService.snapToRoad(lat, lon).point();
        jdbc.update("UPDATE drivers SET lat = ?, lon = ? WHERE user_id = ?",
                snapped.lat(), snapped.lon(), driverId);
        return snapped;
    }

    // Активный заказ водителя (в пути к клиенту, едем, ждём на остановке)
    public Optional<Long> activeOrderId(long driverId) {
        List<Long> ids = jdbc.queryForList(
                "SELECT id FROM orders WHERE driver_id = ? "
                        + "AND status IN ('DRIVER_EN_ROUTE', 'IN_PROGRESS', 'WAITING_AT_STOP') "
                        + "ORDER BY id DESC LIMIT 1",
                Long.class, driverId);
        return ids.isEmpty() ? Optional.empty() : Optional.of(ids.get(0));
    }

    // Клиент сел в машину
    @Transactional
    public void pickUpClient(long orderId) {
        Order order = loadOrder(orderId);
        if (order.status() != OrderStatus.DRIVER_EN_ROUTE) {
            throw new IllegalStateException("Забрать клиента можно только по пути к нему");
        }
        orderService.changeStatus(orderId, OrderStatus.IN_PROGRESS);
    }

    // Ожидание на остановке (только если есть ещё не использованная остановка)
    @Transactional
    public void startWaiting(long orderId) {
        Order order = loadOrder(orderId);
        if (order.status() != OrderStatus.IN_PROGRESS) {
            throw new IllegalStateException("Ожидание возможно только во время поездки");
        }
        Integer stops = jdbc.queryForObject(
                "SELECT COUNT(*) FROM order_stops WHERE order_id = ?", Integer.class, orderId);
        long waited = orderService.getStatusHistory(orderId).stream()
                .filter(e -> e.status() == OrderStatus.WAITING_AT_STOP)
                .count();
        if (stops == null || waited >= stops) {
            throw new IllegalStateException("Нет остановок для ожидания");
        }
        orderService.changeStatus(orderId, OrderStatus.WAITING_AT_STOP);
    }

    // Продолжить поездку после ожидания
    @Transactional
    public void resumeTrip(long orderId) {
        Order order = loadOrder(orderId);
        if (order.status() != OrderStatus.WAITING_AT_STOP) {
            throw new IllegalStateException("Продолжить можно только после ожидания на остановке");
        }
        orderService.changeStatus(orderId, OrderStatus.IN_PROGRESS);
    }

    // Завершить поездку: статус, цена, заработок, освободить водителя
    @Transactional
    public BigDecimal finishTrip(long orderId) {
        Order order = loadOrder(orderId);
        if (order.status() != OrderStatus.IN_PROGRESS) {
            throw new IllegalStateException("Завершить можно только поездку в процессе");
        }
        orderService.changeStatus(orderId, OrderStatus.COMPLETED);
        BigDecimal price = priceService.calculateAndSavePrice(orderId);
        earningsService.registerEarning(orderId);
        if (order.driverId() != null) {
            jdbc.update("UPDATE drivers SET is_busy = false WHERE user_id = ?", order.driverId());
        }
        return price;
    }

    // ---- вспомогательные методы ----

    private Order loadOrder(long orderId) {
        return orderService.getOrder(orderId)
                .orElseThrow(() -> new IllegalArgumentException("Нет заказа: " + orderId));
    }

    private Map<String, Object> driverRow(long driverId) {
        orderService.assertDriverRuntimeEnabled(driverId);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT is_busy, lat, lon FROM drivers WHERE user_id = ?", driverId);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("Нет водителя: " + driverId);
        }
        return rows.get(0);
    }

    private boolean isBusy(Map<String, Object> row) {
        Object busy = row.get("is_busy");
        return busy != null && (Boolean) busy;
    }
}

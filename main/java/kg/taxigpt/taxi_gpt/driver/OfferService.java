package kg.taxigpt.taxi_gpt.driver;

import kg.taxigpt.taxi_gpt.client.PriceService;
import kg.taxigpt.taxi_gpt.core.EventService;
import kg.taxigpt.taxi_gpt.core.EventType;
import kg.taxigpt.taxi_gpt.core.Order;
import kg.taxigpt.taxi_gpt.core.OrderService;
import kg.taxigpt.taxi_gpt.core.OrderStatus;
import kg.taxigpt.taxi_gpt.core.Point;
import kg.taxigpt.taxi_gpt.core.SettingsService;
import kg.taxigpt.taxi_gpt.map.RoadRouteService;
import kg.taxigpt.taxi_gpt.rating.DriverRatingService;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

@Service
public class OfferService {

    private final JdbcTemplate jdbc;
    private final OrderService orderService;
    private final NotificationService notificationService;
    private final EventService eventService;
    private final SettingsService settingsService;
    private final PriceService priceService;
    private final RoadRouteService roadRouteService;
    private final DriverRatingService ratingService;
    private final ApplicationEventPublisher publisher;

    public OfferService(JdbcTemplate jdbc, OrderService orderService,
                        NotificationService notificationService, EventService eventService,
                        SettingsService settingsService, PriceService priceService,
                        RoadRouteService roadRouteService, DriverRatingService ratingService,
                        ApplicationEventPublisher publisher) {
        this.jdbc = jdbc;
        this.orderService = orderService;
        this.notificationService = notificationService;
        this.eventService = eventService;
        this.settingsService = settingsService;
        this.priceService = priceService;
        this.roadRouteService = roadRouteService;
        this.ratingService = ratingService;
        this.publisher = publisher;
    }

    // Предложить заказ водителю
    @Transactional
    public long offerToDriver(long orderId, long driverId) {
        orderService.assertOrderDriverOrigin(orderId, driverId);
        Order order = getOrderOrThrow(orderId);
        if (order.status() != OrderStatus.SEARCHING) {
            throw new IllegalStateException("Заказ №" + orderId + " сейчас не в поиске водителя");
        }
        List<Map<String, Object>> drivers = jdbc.queryForList(
                "SELECT is_online, is_busy FROM drivers WHERE user_id = ?", driverId);
        if (drivers.isEmpty()) {
            throw new IllegalArgumentException("Водитель не найден: " + driverId);
        }
        if (!Boolean.TRUE.equals(drivers.get(0).get("is_online"))) {
            throw new IllegalStateException("Водитель не на линии");
        }
        if (Boolean.TRUE.equals(drivers.get(0).get("is_busy"))) {
            throw new IllegalStateException("Водитель занят");
        }
        Integer already = jdbc.queryForObject(
                "SELECT COUNT(*) FROM offers WHERE order_id = ? AND driver_id = ?",
                Integer.class, orderId, driverId);
        if (already != null && already > 0) {
            throw new IllegalStateException("Этот заказ уже предлагали этому водителю");
        }

        Long offerId = jdbc.queryForObject(
                "INSERT INTO offers (order_id, driver_id, offered_at) "
                        + "VALUES (?, ?, clock_timestamp()) RETURNING id",
                Long.class, orderId, driverId);

        orderService.changeStatus(orderId, OrderStatus.OFFERED);

        PriceService.PriceBreakdown pb = priceService.breakdown(orderId, LocalDateTime.now());
        int seconds = answerSeconds();
        String text = String.format(new Locale("ru"), "Новый заказ №%d: %.1f км, %s сом. Ответьте за %d секунд",
                orderId, pb.distanceKm(), pb.total().setScale(0, RoundingMode.HALF_UP).toPlainString(), seconds);
        notificationService.notify(driverId, "NEW_OFFER", text);
        return offerId;
    }

    // Ответ водителя: принять или отклонить
    @Transactional
    public boolean answerOffer(long offerId, boolean accepted) {
        Map<String, Object> o = loadOffer(offerId);
        if (!"PENDING".equals(o.get("result"))) {
            throw new IllegalStateException("Предложение уже обработано");
        }
        long orderId = ((Number) o.get("order_id")).longValue();
        long driverId = ((Number) o.get("driver_id")).longValue();
        double elapsed = ((Number) o.get("elapsed")).doubleValue();
        orderService.assertOrderRuntimeEnabled(orderId);

        // Время вышло: считаем таймаутом
        if (elapsed > answerSeconds()) {
            expireOffer(offerId);
            return false;
        }

        if (accepted) {
            jdbc.update("UPDATE offers SET result = 'ACCEPTED', answered_at = clock_timestamp() WHERE id = ?", offerId);
            orderService.setDriver(orderId, driverId);
            orderService.changeStatus(orderId, OrderStatus.DRIVER_EN_ROUTE);
            jdbc.update("UPDATE drivers SET is_busy = true WHERE user_id = ?", driverId);
        } else {
            jdbc.update("UPDATE offers SET result = 'REJECTED', answered_at = clock_timestamp() WHERE id = ?", offerId);
            ratingService.applyReject(driverId);
            orderService.changeStatus(orderId, OrderStatus.SEARCHING);
        }
        publisher.publishEvent(new OfferAnsweredEvent(offerId, orderId, driverId, accepted, false));
        return true;
    }

    // Водитель промолчал: предложение истекло
    @Transactional
    public boolean expireOffer(long offerId) {
        Map<String, Object> o = loadOffer(offerId);
        if (!"PENDING".equals(o.get("result"))) {
            return false;
        }
        long orderId = ((Number) o.get("order_id")).longValue();
        long driverId = ((Number) o.get("driver_id")).longValue();
        orderService.assertOrderRuntimeEnabled(orderId);

        int changed = jdbc.update(
                "UPDATE offers SET result = 'TIMEOUT', answered_at = clock_timestamp() "
                        + "WHERE id = ? AND result = 'PENDING'", offerId);
        if (changed == 0) {
            return false;
        }
        if (timeoutCountsAsReject()) {
            ratingService.applyReject(driverId);
        }
        Order order = getOrderOrThrow(orderId);
        if (order.status() == OrderStatus.OFFERED) {
            orderService.changeStatusQuietly(orderId, OrderStatus.SEARCHING);
        }
        eventService.log(EventType.OFFER_TIMEOUT, orderId, driverId, order.clientId(),
                "Заказ №" + orderId + ": водитель не ответил");
        publisher.publishEvent(new OfferAnsweredEvent(offerId, orderId, driverId, false, true));
        return true;
    }

    // Заказ отменён: тихо закрыть все ожидающие предложения
    @Transactional
    public void closePendingOffers(long orderId) {
        orderService.assertOrderRuntimeEnabled(orderId);
        jdbc.update("UPDATE offers SET result = 'TIMEOUT', answered_at = clock_timestamp() "
                + "WHERE order_id = ? AND result = 'PENDING'", orderId);
    }

    // Текущее предложение водителя (если ещё есть время)
    public Optional<OfferView> currentOffer(long driverId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, order_id, CAST(EXTRACT(EPOCH FROM (clock_timestamp() - offered_at)) AS double precision) AS elapsed "
                        + "FROM offers WHERE driver_id = ? AND result = 'PENDING' ORDER BY id DESC LIMIT 1",
                driverId);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        long offerId = ((Number) rows.get(0).get("id")).longValue();
        long orderId = ((Number) rows.get(0).get("order_id")).longValue();
        double elapsed = ((Number) rows.get(0).get("elapsed")).doubleValue();
        int secondsLeft = Math.max(0, answerSeconds() - (int) elapsed);
        if (secondsLeft <= 0) {
            return Optional.empty();
        }

        Order order = getOrderOrThrow(orderId);
        if (orderService.isDemoOrder(orderId) && !orderService.isRuntimeEnabled()) {
            return Optional.empty();
        }
        PriceService.PriceBreakdown pb = priceService.breakdown(orderId, LocalDateTime.now());
        double pickupKm = pickupKm(driverId, order.from());
        return Optional.of(new OfferView(offerId, orderId, order.type(), order.from(), order.to(),
                pickupKm, pb.distanceKm(), pb.total(), secondsLeft));
    }

    // Водитель отменяет принятый заказ
    @Transactional
    public void cancelByDriver(long orderId) {
        orderService.assertOrderRuntimeEnabled(orderId);
        Order order = getOrderOrThrow(orderId);
        OrderStatus s = order.status();
        if (s != OrderStatus.DRIVER_EN_ROUTE && s != OrderStatus.IN_PROGRESS
                && s != OrderStatus.WAITING_AT_STOP) {
            throw new IllegalStateException("Заказ №" + orderId + " нельзя отменить из статуса " + s);
        }
        if (order.driverId() == null) {
            throw new IllegalStateException("У заказа №" + orderId + " нет водителя");
        }
        long driverId = order.driverId();
        orderService.changeStatus(orderId, OrderStatus.CANCELLED_BY_DRIVER);
        ratingService.applyCancel(driverId);
        jdbc.update("UPDATE drivers SET is_busy = false WHERE user_id = ?", driverId);
    }

    // ---------- вспомогательные методы ----------

    private Order getOrderOrThrow(long orderId) {
        return orderService.getOrder(orderId)
                .orElseThrow(() -> new IllegalArgumentException("Заказ не найден: " + orderId));
    }

    private Map<String, Object> loadOffer(long offerId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT order_id, driver_id, result, "
                        + "CAST(EXTRACT(EPOCH FROM (clock_timestamp() - offered_at)) AS double precision) AS elapsed "
                        + "FROM offers WHERE id = ?", offerId);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("Предложение не найдено: " + offerId);
        }
        return rows.get(0);
    }

    private int answerSeconds() {
        return (int) settingsService.getNumber("driver_answer_seconds");
    }

    // Если ключа нет или он не равен 1, штрафа нет
    private boolean timeoutCountsAsReject() {
        try {
            return settingsService.getNumber("timeout_counts_as_reject") == 1;
        } catch (RuntimeException e) {
            return false;
        }
    }

    // Расстояние по дорогам от водителя до точки отправления, км
    private double pickupKm(long driverId, Point from) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT lat, lon FROM drivers WHERE user_id = ?", driverId);
        if (rows.isEmpty() || rows.get(0).get("lat") == null || rows.get(0).get("lon") == null) {
            return 0;
        }
        Point pos = new Point(((Number) rows.get(0).get("lat")).doubleValue(),
                ((Number) rows.get(0).get("lon")).doubleValue());
        double meters = roadRouteService.roadDistanceMeters(pos, from);
        return Double.isNaN(meters) ? 0 : meters / 1000.0;
    }
}

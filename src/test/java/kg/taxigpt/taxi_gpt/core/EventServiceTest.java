package kg.taxigpt.taxi_gpt.core;

import kg.taxigpt.taxi_gpt.core.EventService.ActivityBucket;
import kg.taxigpt.taxi_gpt.core.EventService.EventRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@Transactional
class EventServiceTest {

    @Autowired
    EventService events;
    @Autowired
    OrderService orders;
    @Autowired
    JdbcTemplate jdbc;

    // Время далеко в будущем, чтобы не пересекаться с другими данными в базе
    private static final LocalDateTime BASE = LocalDateTime.of(2100, 1, 1, 12, 0, 0);

    // ---------- помощники ----------

    private long newClient() {
        return jdbc.queryForObject(
                "INSERT INTO users (login, password_hash, role, name) "
                        + "VALUES (?, 'x', 'CLIENT', 'Тест клиент') RETURNING id",
                Long.class, "a5_c_" + System.nanoTime());
    }

    private long newDriver() {
        long id = jdbc.queryForObject(
                "INSERT INTO users (login, password_hash, role, name) "
                        + "VALUES (?, 'x', 'DRIVER', 'Тест водитель') RETURNING id",
                Long.class, "a5_d_" + System.nanoTime());
        jdbc.update("INSERT INTO drivers (user_id, rating) VALUES (?, 100)", id);
        return id;
    }

    private long newOrder(long clientId) {
        return orders.createOrder(clientId, OrderType.PASSENGER,
                new Point(42.87, 74.59), new Point(42.88, 74.60), List.of());
    }

    // События одного заказа (из окна BASE .. BASE+1 час), от старых к новым
    private List<EventRecord> eventsOf(long orderId) {
        return events.between(BASE, BASE.plusHours(1)).stream()
                .filter(e -> e.orderId() != null && e.orderId() == orderId)
                .toList();
    }

    private static List<EventType> types(List<EventRecord> list) {
        return list.stream().map(EventRecord::type).toList();
    }

    // ---------- log ----------

    @Test
    void logWritesAllFields() {
        long clientId = newClient();
        long driverId = newDriver();
        long orderId = newOrder(clientId);

        events.log(EventType.OFFER_ACCEPTED, orderId, driverId, clientId, "Тестовое событие", BASE);

        List<EventRecord> list = events.between(BASE, BASE);
        assertEquals(1, list.size());
        EventRecord e = list.get(0);
        assertTrue(e.id() > 0);
        assertEquals(BASE, e.createdAt());
        assertEquals(EventType.OFFER_ACCEPTED, e.type());
        assertEquals(orderId, e.orderId());
        assertEquals(driverId, e.driverId());
        assertEquals(clientId, e.clientId());
        assertEquals("Тестовое событие", e.text());
    }

    @Test
    void logWithoutIdsUsesCurrentTime() {
        LocalDateTime before = LocalDateTime.now().minusSeconds(2);
        events.log(EventType.DEMO_STARTED, null, null, null, "Демо a5 без идентификаторов");
        LocalDateTime after = LocalDateTime.now().plusSeconds(2);

        List<EventRecord> mine = events.between(before, after).stream()
                .filter(e -> e.text().equals("Демо a5 без идентификаторов"))
                .toList();
        assertEquals(1, mine.size());
        EventRecord e = mine.get(0);
        assertEquals(EventType.DEMO_STARTED, e.type());
        assertNull(e.orderId());
        assertNull(e.driverId());
        assertNull(e.clientId());
        assertNotNull(e.createdAt());
    }
    @Test
    void longTextIsCutTo300() {
        events.log(EventType.DEMO_PAUSED, null, null, null, "я".repeat(400), BASE);
        assertEquals(300, events.between(BASE, BASE).get(0).text().length());
    }

    // ---------- latest ----------

    @Test
    void latestNewestFirstAndRespectsLimit() {
        for (int i = 0; i < 5; i++) {
            events.log(EventType.ORDER_CREATED, null, null, null, "e" + i, BASE.plusSeconds(i));
        }
        List<EventRecord> top = events.latest(3);
        assertEquals(List.of("e4", "e3", "e2"), top.stream().map(EventRecord::text).toList());
        assertEquals(1, events.latest(1).size());
    }

    // ---------- between ----------

    @Test
    void betweenIsInclusiveAndOrderedOldToNew() {
        // Пишем не по порядку
        events.log(EventType.ORDER_CREATED, null, null, null, "t20", BASE.plusSeconds(20));
        events.log(EventType.ORDER_CREATED, null, null, null, "t00", BASE);
        events.log(EventType.ORDER_CREATED, null, null, null, "t30", BASE.plusSeconds(30));
        events.log(EventType.ORDER_CREATED, null, null, null, "t10", BASE.plusSeconds(10));

        assertEquals(List.of("t00", "t10", "t20", "t30"),
                events.between(BASE, BASE.plusSeconds(30)).stream().map(EventRecord::text).toList());
        // Обе границы включительно
        assertEquals(List.of("t10", "t20"),
                events.between(BASE.plusSeconds(10), BASE.plusSeconds(20)).stream()
                        .map(EventRecord::text).toList());
        // Пустой промежуток
        assertTrue(events.between(BASE.plusSeconds(11), BASE.plusSeconds(19)).isEmpty());
    }

    // ---------- countByType ----------

    @Test
    void countByTypeCountsOnlyInsideWindow() {
        events.log(EventType.ORDER_CREATED, null, null, null, "a", BASE);
        events.log(EventType.ORDER_CREATED, null, null, null, "b", BASE.plusSeconds(10));
        events.log(EventType.ORDER_CREATED, null, null, null, "c", BASE.plusSeconds(60));
        events.log(EventType.TRIP_COMPLETED, null, null, null, "d", BASE.plusSeconds(30));
        // Вне окна
        events.log(EventType.ORDER_CREATED, null, null, null, "e", BASE.plusHours(1));

        Map<EventType, Long> counts = events.countByType(BASE, BASE.plusSeconds(60));
        assertEquals(3L, counts.get(EventType.ORDER_CREATED));
        assertEquals(1L, counts.get(EventType.TRIP_COMPLETED));
        assertEquals(0L, counts.get(EventType.DEMO_STOPPED));
        assertEquals(EventType.values().length, counts.size());
    }

    // ---------- activity ----------

    @Test
    void activityHasContinuousBucketsWithZeros() {
        events.log(EventType.ORDER_CREATED, null, null, null, "0", BASE);
        events.log(EventType.ORDER_CREATED, null, null, null, "29", BASE.plusSeconds(29));
        events.log(EventType.TRIP_STARTED, null, null, null, "30", BASE.plusSeconds(30));
        events.log(EventType.ORDER_CREATED, null, null, null, "95", BASE.plusSeconds(95));
        events.log(EventType.TRIP_STARTED, null, null, null, "100", BASE.plusSeconds(100));
        // За границей to: не считается
        events.log(EventType.ORDER_CREATED, null, null, null, "101", BASE.plusSeconds(101));

        List<ActivityBucket> b = events.activity(BASE, BASE.plusSeconds(100), 30);

        // 100 секунд по 30 = 4 отрезка, последний короткий (90..100)
        assertEquals(4, b.size());
        assertEquals(BASE, b.get(0).start());
        assertEquals(BASE.plusSeconds(30), b.get(1).start());
        assertEquals(BASE.plusSeconds(60), b.get(2).start());
        assertEquals(BASE.plusSeconds(90), b.get(3).start());

        assertEquals(2L, b.get(0).counts().get(EventType.ORDER_CREATED));
        assertEquals(0L, b.get(0).counts().get(EventType.TRIP_STARTED));

        assertEquals(0L, b.get(1).counts().get(EventType.ORDER_CREATED));
        assertEquals(1L, b.get(1).counts().get(EventType.TRIP_STARTED));
        // Пустой отрезок: все типы с нулями
        assertEquals(EventType.values().length, b.get(2).counts().size());
        assertTrue(b.get(2).counts().values().stream().allMatch(v -> v == 0L));

        // Событие ровно на to попало в последний отрезок
        assertEquals(1L, b.get(3).counts().get(EventType.ORDER_CREATED));
        assertEquals(1L, b.get(3).counts().get(EventType.TRIP_STARTED));
    }

    @Test
    void activityLastBucketNeverStartsAtOrAfterToAndDividesExactly() {
        events.log(EventType.ORDER_CREATED, null, null, null, "30", BASE.plusSeconds(30));
        events.log(EventType.ORDER_CREATED, null, null, null, "60", BASE.plusSeconds(60));

        // 60 секунд по 30: ровно 2 отрезка (без лишнего третьего)
        List<ActivityBucket> b = events.activity(BASE, BASE.plusSeconds(60), 30);
        assertEquals(2, b.size());
        assertEquals(BASE.plusSeconds(30), b.get(1).start());
        assertEquals(0L, b.get(0).counts().get(EventType.ORDER_CREATED));
        assertEquals(2L, b.get(1).counts().get(EventType.ORDER_CREATED));

        // Отрезок длиннее всего промежутка: один отрезок
        List<ActivityBucket> one = events.activity(BASE, BASE.plusSeconds(60), 3600);
        assertEquals(1, one.size());
        assertEquals(2L, one.get(0).counts().get(EventType.ORDER_CREATED));
    }

    @Test
    void activityWithEqualBordersGivesOneBucket() {
        events.log(EventType.DEMO_STARTED, null, null, null, "x", BASE);
        List<ActivityBucket> b = events.activity(BASE, BASE, 10);
        assertEquals(1, b.size());
        assertEquals(BASE, b.get(0).start());
        assertEquals(1L, b.get(0).counts().get(EventType.DEMO_STARTED));
    }

    // ---------- ошибки аргументов ----------

    @Test
    void badArgumentsThrowIllegalArgument() {
        LocalDateTime from = BASE.plusSeconds(10);
        LocalDateTime to = BASE;
        assertThrows(IllegalArgumentException.class, () -> events.activity(BASE, BASE.plusSeconds(10), 0));
        assertThrows(IllegalArgumentException.class, () -> events.activity(BASE, BASE.plusSeconds(10), -5));
        assertThrows(IllegalArgumentException.class, () -> events.activity(from, to, 10));
        assertThrows(IllegalArgumentException.class, () -> events.between(from, to));
        assertThrows(IllegalArgumentException.class, () -> events.countByType(from, to));
        assertThrows(IllegalArgumentException.class, () -> events.latest(0));
        assertThrows(IllegalArgumentException.class, () -> events.latest(-1));
    }

    // ---------- автозапись при смене статуса заказа ----------

    @Test
    void statusChainWritesExpectedEvents() {
        long clientId = newClient();
        long driverId = newDriver();
        long orderId = newOrder(clientId);
        orders.setDriver(orderId, driverId);

        // SEARCHING (создание) -> дальше по цепочке
        OrderStatus[] chain = {
                OrderStatus.OFFERED, OrderStatus.SEARCHING, OrderStatus.OFFERED,
                OrderStatus.DRIVER_EN_ROUTE, OrderStatus.IN_PROGRESS,
                OrderStatus.WAITING_AT_STOP, OrderStatus.IN_PROGRESS, OrderStatus.COMPLETED};
        for (int i = 0; i < chain.length; i++) {
            orders.changeStatus(orderId, chain[i], BASE.plusSeconds(10L * (i + 1)));
        }

        List<EventRecord> list = eventsOf(orderId);
        // Возврат в IN_PROGRESS после ожидания события не даёт
        assertEquals(List.of(
                EventType.ORDER_OFFERED, EventType.OFFER_REJECTED, EventType.ORDER_OFFERED,
                EventType.OFFER_ACCEPTED, EventType.TRIP_STARTED,
                EventType.WAITING_STARTED, EventType.TRIP_COMPLETED), types(list));

        for (EventRecord e : list) {
            assertEquals(orderId, e.orderId());
            assertEquals(clientId, e.clientId());
            assertEquals(driverId, e.driverId());
            assertTrue(e.text().startsWith("Заказ №" + orderId + ":"));
        }
        // Время события = время смены статуса
        assertEquals(BASE.plusSeconds(10), list.get(0).createdAt());
        assertEquals(BASE.plusSeconds(40), list.get(3).createdAt());
        assertEquals("Заказ №" + orderId + ": водитель едет к клиенту", list.get(3).text());
    }

    @Test
    void cancelsAndNoDriverWriteEvents() {
        long clientId = newClient();
        long driverId = newDriver();

        // Отмена клиентом
        long o1 = newOrder(clientId);
        orders.changeStatus(o1, OrderStatus.CANCELLED_BY_CLIENT, BASE.plusSeconds(1));
        List<EventRecord> e1 = eventsOf(o1);
        assertEquals(List.of(EventType.ORDER_CANCELLED_BY_CLIENT), types(e1));
        assertEquals(clientId, e1.get(0).clientId());
        assertNull(e1.get(0).driverId());

        // Отмена водителем
        long o2 = newOrder(clientId);
        orders.setDriver(o2, driverId);
        orders.changeStatus(o2, OrderStatus.OFFERED, BASE.plusSeconds(2));
        orders.changeStatus(o2, OrderStatus.DRIVER_EN_ROUTE, BASE.plusSeconds(3));
        orders.changeStatus(o2, OrderStatus.CANCELLED_BY_DRIVER, BASE.plusSeconds(4));
        List<EventRecord> e2 = eventsOf(o2);
        assertEquals(List.of(EventType.ORDER_OFFERED, EventType.OFFER_ACCEPTED,
                EventType.ORDER_CANCELLED_BY_DRIVER), types(e2));
        assertEquals(driverId, e2.get(2).driverId());

        // Водитель не найден
        long o3 = newOrder(clientId);
        orders.changeStatus(o3, OrderStatus.NO_DRIVER_FOUND, BASE.plusSeconds(5));
        List<EventRecord> e3 = eventsOf(o3);
        assertEquals(List.of(EventType.ORDER_NO_DRIVER), types(e3));
        assertEquals(clientId, e3.get(0).clientId());
    }

    @Test
    void changeStatusWithoutTimeLogsWithCurrentTime() {
        long clientId = newClient();
        long orderId = newOrder(clientId);

        LocalDateTime before = LocalDateTime.now().minusSeconds(2);
        orders.changeStatus(orderId, OrderStatus.OFFERED);
        LocalDateTime after = LocalDateTime.now().plusSeconds(2);

        List<EventRecord> mine = events.between(before, after).stream()
                .filter(e -> e.orderId() != null && e.orderId() == orderId)
                .toList();
        assertEquals(List.of(EventType.ORDER_OFFERED), types(mine));
    }

    @Test
    void forbiddenTransitionWritesNothing() {
        long clientId = newClient();
        long orderId = newOrder(clientId);

        // Из SEARCHING сразу в COMPLETED нельзя
        assertThrows(IllegalStateException.class,
                () -> orders.changeStatus(orderId, OrderStatus.COMPLETED, BASE));
        assertTrue(eventsOf(orderId).isEmpty());
    }

    @Test
    void deletingOrderKeepsEventWithNullOrderId() {
        long clientId = newClient();
        long orderId = newOrder(clientId);
        orders.changeStatus(orderId, OrderStatus.OFFERED, BASE.plusSeconds(5));

        jdbc.update("DELETE FROM orders WHERE id = ?", orderId);

        List<EventRecord> mine = events.between(BASE.plusSeconds(5), BASE.plusSeconds(5)).stream()
                .filter(e -> e.text().contains("Заказ №" + orderId + ":"))
                .toList();
        assertEquals(1, mine.size());
        assertNull(mine.get(0).orderId());
        assertEquals(clientId, mine.get(0).clientId());
    }
}
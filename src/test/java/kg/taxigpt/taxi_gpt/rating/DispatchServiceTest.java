package kg.taxigpt.taxi_gpt.rating;

import kg.taxigpt.taxi_gpt.core.*;
import kg.taxigpt.taxi_gpt.driver.OfferAnsweredEvent;
import kg.taxigpt.taxi_gpt.driver.OfferService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class DispatchServiceTest {

    @Autowired DispatchService dispatchService;
    @Autowired DriverRankingService rankingService;
    @Autowired OfferService offerService;
    @Autowired OrderService orderService;
    @Autowired UserService userService;
    @Autowired JdbcTemplate jdbc;
    @Autowired DemoRuntimeGate demoRuntimeGate;

    // Чужие водители в базе не должны мешать: на время теста (потом откат) все офлайн
    @BeforeEach
    void allDriversOffline() {
        demoRuntimeGate.disable();
        jdbc.update("update drivers set is_online = false");
    }

    // --- помощники ---

    private long newClient() {
        return userService.register("c" + System.nanoTime(), "pass1234", Role.CLIENT, "Клиент");
    }

    // Водитель на линии рядом с точкой отправления
    private long newDriver(int rating) {
        long id = userService.register("d" + System.nanoTime(), "pass1234", Role.DRIVER, "Водитель");
        jdbc.update("update drivers set is_online = true, is_busy = false, rating = ?, "
                + "lat = 42.8740, lon = 74.6125 where user_id = ?", rating, id);
        return id;
    }

    private long newOrder() {
        return orderService.createOrder(newClient(), OrderType.PASSENGER,
                new Point(42.8745, 74.6125), new Point(42.8770, 74.6125), null);
    }

    // Три водителя с разным рейтингом
    private Set<Long> threeDrivers() {
        return Set.of(newDriver(60), newDriver(50), newDriver(40));
    }

    // Порядок водителей по баллам (как его видит диспетчер); в списке должны быть ровно наши трое
    private List<Long> rankedIds(long orderId, Set<Long> mine) {
        List<Long> ids = rankingService.rankDrivers(orderId).stream().map(RankedDriver::driverId).toList();
        assertEquals(mine, Set.copyOf(ids), "В ранжировании должны быть ровно три тестовых водителя");
        return ids;
    }

    private OrderStatus status(long orderId) {
        return orderService.getOrder(orderId).get().status();
    }

    private long offerId(long orderId, long driverId) {
        return jdbc.queryForObject("select id from offers where order_id = ? and driver_id = ?",
                Long.class, orderId, driverId);
    }

    private String offerResult(long offerId) {
        return jdbc.queryForObject("select result from offers where id = ?", String.class, offerId);
    }

    private int countOffers(long orderId) {
        return jdbc.queryForObject("select count(*) from offers where order_id = ?", Integer.class, orderId);
    }

    private int countOffersTo(long orderId, long driverId) {
        return jdbc.queryForObject("select count(*) from offers where order_id = ? and driver_id = ?",
                Integer.class, orderId, driverId);
    }

    private int countPending(long orderId) {
        return jdbc.queryForObject("select count(*) from offers where order_id = ? and result = 'PENDING'",
                Integer.class, orderId);
    }

    private int rating(long driverId) {
        return jdbc.queryForObject("select rating from drivers where user_id = ?", Integer.class, driverId);
    }

    private OfferAnsweredEvent event(long offerId, long orderId, long driverId, boolean accepted, boolean timedOut) {
        return new OfferAnsweredEvent(offerId, orderId, driverId, accepted, timedOut);
    }

    // --- тесты ---

    @Test
    void startDispatchOffersBestDriver() {
        Set<Long> mine = threeDrivers();
        long o = newOrder();
        List<Long> ids = rankedIds(o, mine);

        dispatchService.startDispatch(o);
        assertEquals(OrderStatus.OFFERED, status(o));
        assertEquals("PENDING", offerResult(offerId(o, ids.get(0))));
        assertEquals(1, countOffers(o));
    }

    @Test
    void demoDispatchWaitsForModeAndNeverOffersToARealDriver() {
        long demoClient = newClient();
        long demoDriver = newDriver(70);
        jdbc.update("UPDATE users SET is_demo=true WHERE id IN (?,?)", demoClient, demoDriver);

        demoRuntimeGate.enable();
        long demoOrder = orderService.createOrder(demoClient, OrderType.PASSENGER,
                new Point(42.8745, 74.6125), new Point(42.8770, 74.6125), null);
        demoRuntimeGate.disable();

        dispatchService.startDispatch(demoOrder);
        assertEquals(OrderStatus.SEARCHING, status(demoOrder));
        assertEquals(0, countOffers(demoOrder));

        demoRuntimeGate.enable();
        try {
            dispatchService.startDispatch(demoOrder);
            assertEquals(OrderStatus.OFFERED, status(demoOrder));
            assertEquals(1, countOffersTo(demoOrder, demoDriver));
            assertEquals(1, countOffers(demoOrder));
        } finally {
            demoRuntimeGate.disable();
        }
    }

    @Test
    void rejectMovesToSecondDriver() {
        Set<Long> mine = threeDrivers();
        long o = newOrder();
        List<Long> ids = rankedIds(o, mine);
        dispatchService.startDispatch(o);
        long first = offerId(o, ids.get(0));

        assertTrue(offerService.answerOffer(first, false));
        dispatchService.handleAnswer(event(first, o, ids.get(0), false, false));

        assertEquals("REJECTED", offerResult(first));
        assertEquals(OrderStatus.OFFERED, status(o));
        assertEquals("PENDING", offerResult(offerId(o, ids.get(1))));
        assertEquals(2, countOffers(o));
    }

    @Test
    void timeoutMovesToNextDriver() {
        Set<Long> mine = threeDrivers();
        long o = newOrder();
        List<Long> ids = rankedIds(o, mine);
        dispatchService.startDispatch(o);
        long first = offerId(o, ids.get(0));
        jdbc.update("update offers set offered_at = offered_at - interval '60 seconds' where id = ?", first);

        dispatchService.checkTimeout(first);
        assertEquals("TIMEOUT", offerResult(first));
        assertEquals(OrderStatus.SEARCHING, status(o));

        dispatchService.handleAnswer(event(first, o, ids.get(0), false, true));

        assertEquals(OrderStatus.OFFERED, status(o));
        assertEquals("PENDING", offerResult(offerId(o, ids.get(1))));
        assertEquals(2, countOffers(o));
    }

    @Test
    void allRejectedGivesNoDriverFound() {
        Set<Long> mine = threeDrivers();
        long o = newOrder();
        List<Long> ids = rankedIds(o, mine);
        dispatchService.startDispatch(o);

        for (int i = 0; i < 3; i++) {
            long offerId = offerId(o, ids.get(i));
            assertTrue(offerService.answerOffer(offerId, false));
            dispatchService.handleAnswer(event(offerId, o, ids.get(i), false, false));
        }

        assertEquals(OrderStatus.NO_DRIVER_FOUND, status(o));
        assertEquals(3, countOffers(o));
        assertEquals(0, countPending(o));
    }

    @Test
    void acceptStopsDispatch() {
        Set<Long> mine = threeDrivers();
        long o = newOrder();
        List<Long> ids = rankedIds(o, mine);
        dispatchService.startDispatch(o);
        long first = offerId(o, ids.get(0));

        assertTrue(offerService.answerOffer(first, true));
        dispatchService.handleAnswer(event(first, o, ids.get(0), true, false));

        assertEquals(OrderStatus.DRIVER_EN_ROUTE, status(o));
        assertEquals("ACCEPTED", offerResult(first));
        assertEquals(1, countOffers(o));
    }

    @Test
    void noDriversGivesNoDriverFoundImmediately() {
        long o = newOrder(); // водителей на линии нет

        dispatchService.startDispatch(o);

        assertEquals(OrderStatus.NO_DRIVER_FOUND, status(o));
        assertEquals(0, countOffers(o));
    }

    @Test
    void stopDispatchClosesPendingWithoutPenalty() {
        Set<Long> mine = threeDrivers();
        long o = newOrder();
        List<Long> ids = rankedIds(o, mine);
        int ratingBefore = rating(ids.get(0));
        dispatchService.startDispatch(o);
        long first = offerId(o, ids.get(0));

        dispatchService.stopDispatch(o);

        assertEquals("TIMEOUT", offerResult(first));
        assertEquals(ratingBefore, rating(ids.get(0))); // штрафа нет
        dispatchService.checkTimeout(first);            // поздний таймер ничего не делает
        assertEquals(1, countOffers(o));                // новых предложений нет
        assertEquals(0, countPending(o));
    }

    @Test
    void startDispatchNotSearchingThrows() {
        threeDrivers();
        long o = newOrder();
        dispatchService.startDispatch(o); // теперь заказ OFFERED

        assertThrows(IllegalStateException.class, () -> dispatchService.startDispatch(o));
    }
    @Test
    void startDispatchMissingOrderThrows() {
        assertThrows(IllegalStateException.class, () -> dispatchService.startDispatch(999_999_999L));
    }

    @Test
    void driverBusyAfterRankingIsSkipped() {
        Set<Long> mine = threeDrivers();
        long o = newOrder();
        List<Long> ids = rankedIds(o, mine);
        List<RankedDriver> staleRanking = rankingService.rankDrivers(o);
        // лучший водитель стал занят уже ПОСЛЕ ранжирования
        jdbc.update("update drivers set is_busy = true where user_id = ?", ids.get(0));

        dispatchService.offerFromList(o, staleRanking);

        assertEquals(0, countOffersTo(o, ids.get(0)));
        assertEquals("PENDING", offerResult(offerId(o, ids.get(1))));
        assertEquals(OrderStatus.OFFERED, status(o));
        assertEquals(1, countOffers(o));
    }

    @Test
    void checkTimeoutMissingOfferDoesNotThrow() {
        assertDoesNotThrow(() -> dispatchService.checkTimeout(999_999_999L));
    }

    @Test
    void answeredEventForMissingOrderDoesNotThrow() {
        assertDoesNotThrow(() ->
                dispatchService.handleAnswer(event(1, 999_999_999L, 1, false, false)));
    }
}

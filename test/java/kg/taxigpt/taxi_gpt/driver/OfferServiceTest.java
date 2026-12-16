package kg.taxigpt.taxi_gpt.driver;

import kg.taxigpt.taxi_gpt.core.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
@RecordApplicationEvents
class OfferServiceTest {

    @Autowired OfferService offerService;
    @Autowired UserService userService;
    @Autowired OrderService orderService;
    @Autowired JdbcTemplate jdbc;
    @Autowired ApplicationEvents appEvents;

    // --- помощники ---

    private long newClient() {
        return userService.register("c" + System.nanoTime(), "pass1234", Role.CLIENT, "Клиент");
    }

    // Водитель с рейтингом 50 и позицией рядом с точкой отправления
    private long newDriver(boolean online, boolean busy) {
        long id = userService.register("d" + System.nanoTime(), "pass1234", Role.DRIVER, "Водитель");
        jdbc.update("update drivers set is_online = ?, is_busy = ?, rating = 50, lat = 42.8740, lon = 74.6125 "
                + "where user_id = ?", online, busy, id);
        return id;
    }

    private long freeDriver() {
        return newDriver(true, false);
    }

    private long newOrder(long clientId) {
        return orderService.createOrder(clientId, OrderType.PASSENGER,
                new Point(42.8745, 74.6125), new Point(42.8770, 74.6125), null);
    }

    private String offerResult(long offerId) {
        return jdbc.queryForObject("select result from offers where id = ?", String.class, offerId);
    }

    private int rating(long driverId) {
        return jdbc.queryForObject("select rating from drivers where user_id = ?", Integer.class, driverId);
    }

    private boolean busy(long driverId) {
        return jdbc.queryForObject("select is_busy from drivers where user_id = ?", Boolean.class, driverId);
    }

    private OrderStatus status(long orderId) {
        return orderService.getOrder(orderId).get().status();
    }

    // ПОДПРАВЬ под свою схему, если названия таблиц/колонок другие
    private int countNotifications(long userId, String type) {
        return jdbc.queryForObject("select count(*) from notifications where user_id = ? and type = ?",
                Integer.class, userId, type);
    }

    // ПОДПРАВЬ под свою схему, если названия таблицы/колонок журнала другие
    private int countEvents(long orderId, String type) {
        return jdbc.queryForObject("select count(*) from events where order_id = ? and type = ?",
                Integer.class, orderId, type);
    }

    private List<OfferAnsweredEvent> answeredEvents() {
        return appEvents.stream(OfferAnsweredEvent.class).toList();
    }

    // --- offerToDriver ---

    @Test
    void offerCreatesPendingAndNotifies() {
        long d = freeDriver();
        long o = newOrder(newClient());

        long offerId = offerService.offerToDriver(o, d);

        assertEquals("PENDING", offerResult(offerId));
        assertEquals(OrderStatus.OFFERED, status(o));
        assertEquals(1, countNotifications(d, "NEW_OFFER"));
    }

    @Test
    void cannotOfferNotSearchingOrder() {
        long d1 = freeDriver();
        long d2 = freeDriver();
        long o = newOrder(newClient());
        offerService.offerToDriver(o, d1); // заказ стал OFFERED

        assertThrows(IllegalStateException.class, () -> offerService.offerToDriver(o, d2));
    }

    @Test
    void cannotOfferToBusyDriver() {
        long d = newDriver(true, true);
        long o = newOrder(newClient());

        assertThrows(IllegalStateException.class, () -> offerService.offerToDriver(o, d));
    }
    @Test
    void cannotOfferToOfflineDriver() {
        long d = newDriver(false, false);
        long o = newOrder(newClient());

        assertThrows(IllegalStateException.class, () -> offerService.offerToDriver(o, d));
    }

    @Test
    void cannotOfferTwiceToSameDriver() {
        long d = freeDriver();
        long o = newOrder(newClient());
        long offerId = offerService.offerToDriver(o, d);
        offerService.answerOffer(offerId, false); // заказ снова SEARCHING

        assertThrows(IllegalStateException.class, () -> offerService.offerToDriver(o, d));
    }

    // --- answerOffer ---

    @Test
    void acceptSetsDriverAndBusy() {
        long d = freeDriver();
        long o = newOrder(newClient());
        long offerId = offerService.offerToDriver(o, d);

        assertTrue(offerService.answerOffer(offerId, true));

        assertEquals("ACCEPTED", offerResult(offerId));
        assertEquals(d, orderService.getOrder(o).get().driverId());
        assertEquals(OrderStatus.DRIVER_EN_ROUTE, status(o));
        assertTrue(busy(d));
    }

    @Test
    void rejectLowersRatingAndReturnsToSearching() {
        long d = freeDriver();
        long o = newOrder(newClient());
        long offerId = offerService.offerToDriver(o, d);

        assertTrue(offerService.answerOffer(offerId, false));

        assertEquals("REJECTED", offerResult(offerId));
        assertEquals(49, rating(d));
        assertEquals(OrderStatus.SEARCHING, status(o));
    }

    @Test
    void secondAnswerThrows() {
        long d = freeDriver();
        long o = newOrder(newClient());
        long offerId = offerService.offerToDriver(o, d);
        offerService.answerOffer(offerId, true);

        assertThrows(IllegalStateException.class, () -> offerService.answerOffer(offerId, true));
    }

    @Test
    void missingOfferThrows() {
        assertThrows(IllegalArgumentException.class, () -> offerService.answerOffer(999_999_999L, true));
    }

    @Test
    void lateAnswerIsTimeout() {
        long d = freeDriver();
        long o = newOrder(newClient());
        long offerId = offerService.offerToDriver(o, d);
        jdbc.update("update offers set offered_at = offered_at - interval '60 seconds' where id = ?", offerId);

        assertFalse(offerService.answerOffer(offerId, true));

        assertEquals("TIMEOUT", offerResult(offerId));
        assertEquals(OrderStatus.SEARCHING, status(o));
        assertFalse(busy(d));
    }

    // --- expireOffer ---

    @Test
    void expirePenalizesWhenSettingIsOne() {
        long d = freeDriver();
        long o = newOrder(newClient());
        long offerId = offerService.offerToDriver(o, d);

        assertTrue(offerService.expireOffer(offerId));

        assertEquals("TIMEOUT", offerResult(offerId));
        assertEquals(49, rating(d));
        assertEquals(OrderStatus.SEARCHING, status(o));
        assertEquals(1, countEvents(o, "OFFER_TIMEOUT"));
        assertEquals(0, countEvents(o, "OFFER_REJECTED")); // таймаут не должен считаться отказом в журнале
    }

    @Test
    void expireNoPenaltyWhenSettingIsZero() {
        jdbc.update("update settings set value = 0 where key = 'timeout_counts_as_reject'");
        long d = freeDriver();
        long o = newOrder(newClient());
        long offerId = offerService.offerToDriver(o, d);

        assertTrue(offerService.expireOffer(offerId));

        assertEquals(50, rating(d));
    }

    @Test
    void expireTwiceReturnsFalse() {
        long d = freeDriver();
        long o = newOrder(newClient());
        long offerId = offerService.offerToDriver(o, d);
        offerService.expireOffer(offerId);

        assertFalse(offerService.expireOffer(offerId));
        assertEquals(49, rating(d)); // штраф только один раз
    }

    // --- closePendingOffers ---

    @Test
    void closePendingOffersNoPenaltyNoEvent() {
        long d = freeDriver();
        long o = newOrder(newClient());
        long offerId = offerService.offerToDriver(o, d);

        offerService.closePendingOffers(o);
        assertEquals("TIMEOUT", offerResult(offerId));
        assertEquals(50, rating(d));
        assertEquals(0, answeredEvents().size());
    }

    // --- currentOffer ---

    @Test
    void currentOfferReturnsData() {
        long d = freeDriver();
        long o = newOrder(newClient());
        long offerId = offerService.offerToDriver(o, d);

        Optional<OfferView> view = offerService.currentOffer(d);

        assertTrue(view.isPresent());
        OfferView v = view.get();
        assertEquals(offerId, v.offerId());
        assertEquals(o, v.orderId());
        assertTrue(v.pickupKm() >= 0);
        assertTrue(v.tripKm() > 0);
        assertNotNull(v.price());
        assertTrue(v.secondsLeft() >= 1 && v.secondsLeft() <= 10);
    }

    @Test
    void currentOfferEmptyAfterAnswer() {
        long d = freeDriver();
        long o = newOrder(newClient());
        long offerId = offerService.offerToDriver(o, d);
        offerService.answerOffer(offerId, false);

        assertTrue(offerService.currentOffer(d).isEmpty());
    }

    // --- cancelByDriver ---

    @Test
    void cancelByDriverFromEnRoute() {
        long d = freeDriver();
        long o = newOrder(newClient());
        offerService.answerOffer(offerService.offerToDriver(o, d), true);

        offerService.cancelByDriver(o);

        assertEquals(OrderStatus.CANCELLED_BY_DRIVER, status(o));
        assertEquals(45, rating(d));
        assertFalse(busy(d));
    }

    @Test
    void cancelByDriverFromSearchingThrows() {
        long o = newOrder(newClient());

        assertThrows(IllegalStateException.class, () -> offerService.cancelByDriver(o));
    }

    // --- событие OfferAnsweredEvent ---

    @Test
    void eventPublishedOnAccept() {
        long d = freeDriver();
        long o = newOrder(newClient());
        long offerId = offerService.offerToDriver(o, d);

        offerService.answerOffer(offerId, true);

        List<OfferAnsweredEvent> list = answeredEvents();
        assertEquals(1, list.size());
        OfferAnsweredEvent e = list.get(0);
        assertEquals(offerId, e.offerId());
        assertEquals(o, e.orderId());
        assertEquals(d, e.driverId());
        assertTrue(e.accepted());
        assertFalse(e.timedOut());
    }

    @Test
    void eventPublishedOnTimeout() {
        long d = freeDriver();
        long o = newOrder(newClient());
        long offerId = offerService.offerToDriver(o, d);

        offerService.expireOffer(offerId);

        List<OfferAnsweredEvent> list = answeredEvents();
        assertEquals(1, list.size());
        assertFalse(list.get(0).accepted());
        assertTrue(list.get(0).timedOut());
    }
}
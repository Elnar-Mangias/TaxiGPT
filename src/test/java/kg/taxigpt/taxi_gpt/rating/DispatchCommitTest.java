package kg.taxigpt.taxi_gpt.rating;

import kg.taxigpt.taxi_gpt.core.*;
import kg.taxigpt.taxi_gpt.driver.OfferService;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

// Тут НЕТ @Transactional: всё коммитится по-настоящему, поэтому в конце вручную чистим свои строки
@SpringBootTest
class DispatchCommitTest {

    private static final Logger log = LoggerFactory.getLogger(DispatchCommitTest.class);

    @Autowired DispatchService dispatchService;
    @Autowired DriverRankingService rankingService;
    @Autowired OfferService offerService;
    @Autowired OrderService orderService;
    @Autowired UserService userService;
    @Autowired JdbcTemplate jdbc;

    @Test
    void afterRejectNextDriverGetsOfferAfterRealCommit() {
        String suffix = Long.toString(System.nanoTime());
        List<Long> users = new ArrayList<>();
        Long orderId = null;
        try {
            long clientId = userService.register("ct_c" + suffix, "pass1234", Role.CLIENT, "Клиент");
            users.add(clientId);
            long driver1 = newDriver("ct_d1_" + suffix, 60);
            users.add(driver1);
            long driver2 = newDriver("ct_d2_" + suffix, 50);
            users.add(driver2);
            orderId = orderService.createOrder(clientId, OrderType.PASSENGER,
                    new Point(42.8745, 74.6125), new Point(42.8770, 74.6125), null);

            List<Long> ranked = rankingService.rankDrivers(orderId).stream()
                    .map(RankedDriver::driverId).toList();
            // В реальной базе могут быть чужие водители на линии: их не трогаем, тест пропускаем
            Assumptions.assumeTrue(Set.of(driver1, driver2).equals(Set.copyOf(ranked)),
                    "В реальной базе есть чужие водители на линии, тест пропущен");

            dispatchService.startDispatch(orderId);
            assertEquals(OrderStatus.OFFERED, status(orderId));
            long firstDriver = ranked.get(0);
            long secondDriver = ranked.get(1);
            long firstOffer = offerId(orderId, firstDriver);
            assertEquals("PENDING", offerResult(firstOffer));

            // Отказ: транзакция answerOffer коммитится сама, слушатель срабатывает после коммита
            assertTrue(offerService.answerOffer(firstOffer, false));

            // Проверяем НОВЫМИ запросами (теста-транзакции нет, видно только закоммиченное)
            assertEquals("REJECTED", offerResult(firstOffer));
            assertEquals(2, countOffers(orderId));
            assertEquals("PENDING", offerResult(offerId(orderId, secondDriver)));
            assertEquals(OrderStatus.OFFERED, status(orderId));
        } finally {
            if (orderId != null) {
                try {
                    dispatchService.stopDispatch(orderId); // снимает таймер и закрывает PENDING
                } catch (Exception e) {
                    log.warn("Очистка: stopDispatch не удался: {}", e.toString());
                }
            }
            cleanup(orderId, users);
        }
    }

    // --- помощники ---

    private long newDriver(String login, int rating) {
        long id = userService.register(login, "pass1234", Role.DRIVER, "Водитель");
        jdbc.update("update drivers set is_online = true, is_busy = false, rating = ?, "
                + "lat = 42.8740, lon = 74.6125 where user_id = ?", rating, id);
        return id;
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

    // Удаляем ТОЛЬКО свои строки в порядке «сначала зависимые»
    private void cleanup(Long orderId, List<Long> users) {
        if (orderId != null) {
            quietDelete("delete from events where order_id = ?", orderId);
        }
        for (Long u : users) {
            quietDelete("delete from notifications where user_id = ?", u);
        }
        if (orderId != null) {
            quietDelete("delete from offers where order_id = ?", orderId);
            quietDelete("delete from order_status_history where order_id = ?", orderId);
            quietDelete("delete from order_stops where order_id = ?", orderId);
            quietDelete("delete from orders where id = ?", orderId);
        }
        for (Long u : users) {
            quietDelete("delete from drivers where user_id = ?", u);
        }
        for (Long u : users) {
            quietDelete("delete from users where id = ?", u);
        }
    }

    // Ошибка очистки не должна прятать настоящий результат теста: пишем предупреждение и идём дальше
    private void quietDelete(String sql, Object arg) {
        try {
            jdbc.update(sql, arg);
        } catch (Exception e) {
            log.warn("Очистка не удалась ({} / {}): {}", sql, arg, e.getMessage());
        }
    }
}
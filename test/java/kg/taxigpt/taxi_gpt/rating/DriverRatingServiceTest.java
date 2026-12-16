package kg.taxigpt.taxi_gpt.rating;

import kg.taxigpt.taxi_gpt.core.Role;
import kg.taxigpt.taxi_gpt.core.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class DriverRatingServiceTest {

    @Autowired
    private DriverRatingService ratings;
    @Autowired
    private UserService userService;
    @Autowired
    private JdbcTemplate jdbc;

    // Новый водитель со стартовым рейтингом 50
    private long newDriver() {
        String login = "drv_" + UUID.randomUUID().toString().substring(0, 8);
        return userService.register(login, "Pass12345", Role.DRIVER, "Тест Водитель");
    }

    private int ratingInDb(long id) {
        return jdbc.queryForObject("SELECT rating FROM drivers WHERE user_id = ?", Integer.class, id);
    }

    private void setRating(long id, int value) {
        jdbc.update("UPDATE drivers SET rating = ? WHERE user_id = ?", value, id);
    }

    @Test
    void fiveStarsAdds2() {
        assertEquals(52, ratings.applyStars(newDriver(), 5));
    }

    @Test
    void oneStarSubtracts4() {
        assertEquals(46, ratings.applyStars(newDriver(), 1));
    }

    @Test
    void threeStarsChangesNothing() {
        assertEquals(50, ratings.applyStars(newDriver(), 3));
    }

    @Test
    void rejectSubtracts1() {
        assertEquals(49, ratings.applyReject(newDriver()));
    }

    @Test
    void cancelSubtracts5() {
        assertEquals(45, ratings.applyCancel(newDriver()));
    }

    @Test
    void ceilingIs120() {
        long id = newDriver();
        setRating(id, 119);
        assertEquals(120, ratings.applyStars(id, 5));
        assertEquals(120, ratingInDb(id));
    }

    @Test
    void floorIs0() {
        long id = newDriver();
        setRating(id, 3);
        assertEquals(0, ratings.applyCancel(id));
        assertEquals(0, ratingInDb(id));
    }

    @Test
    void badStarsThrow() {
        long id = newDriver();
        assertThrows(IllegalArgumentException.class, () -> ratings.applyStars(id, 0));
        assertThrows(IllegalArgumentException.class, () -> ratings.applyStars(id, 6));
        assertEquals(50, ratingInDb(id)); // рейтинг не изменился
    }

    @Test
    void missingDriverThrows() {
        long fakeId = 999_999_999L;
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> ratings.applyStars(fakeId, 5));
        assertEquals("Нет водителя: " + fakeId, e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> ratings.applyReject(fakeId));
        assertThrows(IllegalArgumentException.class, () -> ratings.applyCancel(fakeId));
    }

    @Test
    void ratingReallyChangedInDatabase() {
        long id = newDriver();
        assertEquals(50, ratingInDb(id));
        ratings.applyStars(id, 5);
        assertEquals(52, ratingInDb(id));
        ratings.applyReject(id);
        assertEquals(51, ratingInDb(id));
    }
}
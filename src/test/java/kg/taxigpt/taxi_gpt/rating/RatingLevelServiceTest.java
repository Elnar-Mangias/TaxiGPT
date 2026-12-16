package kg.taxigpt.taxi_gpt.rating;

import kg.taxigpt.taxi_gpt.core.OrderType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class RatingLevelServiceTest {

    @Autowired
    private RatingLevelService levels;

    // Границы уровней
    @ParameterizedTest
    @CsvSource({"0,1", "19,1", "20,2", "39,2", "40,3", "59,3", "60,4", "79,4",
            "80,5", "99,5", "100,6", "120,6"})
    void levelBoundaries(int rating, int expectedLevel) {
        assertEquals(expectedLevel, levels.getLevel(rating));
    }

    @Test
    void levelOutOfRangeThrows() {
        assertThrows(IllegalArgumentException.class, () -> levels.getLevel(-1));
        assertThrows(IllegalArgumentException.class, () -> levels.getLevel(121));
    }

    // Радиусы по уровням: 1, 1, 1.5, 2, 2.5, 3
    @ParameterizedTest
    @CsvSource({"10,1.0", "25,1.0", "45,1.5", "65,2.0", "85,2.5", "110,3.0"})
    void radiusByLevel(int rating, double expectedKm) {
        assertEquals(expectedKm, levels.getRadiusKm(rating), 0.0001);
    }

    @Test
    void radiusOutOfRangeThrows() {
        assertThrows(IllegalArgumentException.class, () -> levels.getRadiusKm(121));
    }

    @Test
    void lowRatingOnlyParcels() {
        assertFalse(levels.canTakeOrderType(19, OrderType.PASSENGER));
        assertTrue(levels.canTakeOrderType(19, OrderType.PARCEL));
    }

    @Test
    void normalRatingTakesEverything() {
        assertTrue(levels.canTakeOrderType(20, OrderType.PASSENGER));
        assertTrue(levels.canTakeOrderType(20, OrderType.PARCEL));
    }
}
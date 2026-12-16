package kg.taxigpt.taxi_gpt.client;

import kg.taxigpt.taxi_gpt.core.Order;
import kg.taxigpt.taxi_gpt.core.OrderService;
import kg.taxigpt.taxi_gpt.core.OrderStatus;
import kg.taxigpt.taxi_gpt.core.OrderType;
import kg.taxigpt.taxi_gpt.core.Point;
import kg.taxigpt.taxi_gpt.core.Role;
import kg.taxigpt.taxi_gpt.core.UserService;
import kg.taxigpt.taxi_gpt.map.RoadRouteService;
import kg.taxigpt.taxi_gpt.map.SnapResult;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class PriceServiceTest {

    @Autowired
    private PriceService priceService;

    @Autowired
    private OrderService orderService;

    @Autowired
    private UserService userService;

    @Autowired
    private RoadRouteService roadRouteService;

    private Point a;
    private Point b;
    private Point s1;
    private Point s2;

    private long clientId;

    @BeforeEach
    void setUp() {

        // Точки рядом с центром Бишкека.
        a = snap(42.8745, 74.6125);
        b = snap(42.8780, 74.6150);
        s1 = snap(42.8755, 74.6140);
        s2 = snap(42.8770, 74.6130);

        clientId = userService.register(
                "d1-test-" + UUID.randomUUID(),
                "test-password",
                Role.CLIENT,
                "D1 Test"
        );
    }

    @Test
    void priceWithoutStopsUsesRoadDistance() {

        long orderId = createOrder(
                OrderType.PASSENGER, a, b
        );

        double meters =
                roadRouteService.roadDistanceMeters(a, b);

        assertFalse(Double.isNaN(meters));

        BigDecimal expected =
                BigDecimal.valueOf(meters / 1000.0)
                        .multiply(BigDecimal.valueOf(25))
                        .setScale(0, RoundingMode.HALF_UP)
                        .setScale(2);

        assertEquals(
                0,
                expected.compareTo(
                        priceService.calculatePrice(orderId)
                )
        );
    }

    @Test
    void twoStopsAreIncludedInRoadDistance() {

        long orderId = orderService.createOrder(
                clientId,
                OrderType.PASSENGER,
                a,
                b,
                java.util.List.of(s1, s2)
        );

        double meters =
                roadRouteService.roadDistanceMeters(a, s1)
                        + roadRouteService.roadDistanceMeters(s1, s2)
                        + roadRouteService.roadDistanceMeters(s2, b);

        assertTrue(meters > 0);

        PriceService.PriceBreakdown breakdown =
                priceService.breakdown(
                        orderId,
                        LocalDateTime.now()
                );

        assertEquals(
                meters / 1000.0,
                breakdown.distanceKm(),
                0.000001
        );
    }

    @ParameterizedTest
    @CsvSource({
            "90, 0, 0",
            "120, 0, 0",
            "121, 1, 5",
            "130, 1, 5",
            "300, 3, 15"
    })
    void waitingTimeIsRoundedUpAfterFreePeriod(
            int seconds,
            int expectedMinutes,
            int expectedWaitSom
    ) {

        long orderId = createOrder(
                OrderType.PASSENGER, a, b
        );

        LocalDateTime waitStart = startTrip(orderId);

        orderService.changeStatus(
                orderId,
                OrderStatus.WAITING_AT_STOP,
                waitStart.plusSeconds(10)
        );

        orderService.changeStatus(
                orderId,
                OrderStatus.IN_PROGRESS,
                waitStart.plusSeconds(10L + seconds)
        );
        PriceService.PriceBreakdown breakdown =
                priceService.breakdown(
                        orderId,
                        waitStart.plusSeconds(20L + seconds)
                );

        assertEquals(
                expectedMinutes,
                breakdown.paidWaitMinutes()
        );

        assertEquals(
                BigDecimal.valueOf(expectedWaitSom).setScale(2),
                breakdown.waitPart()
        );
    }

    @Test
    void twoWaitsAreAddedTogether() {

        long orderId = createOrder(
                OrderType.PASSENGER, a, b
        );

        LocalDateTime start = startTrip(orderId);

        orderService.changeStatus(
                orderId,
                OrderStatus.WAITING_AT_STOP,
                start
        );

        orderService.changeStatus(
                orderId,
                OrderStatus.IN_PROGRESS,
                start.plusSeconds(130)
        );

        orderService.changeStatus(
                orderId,
                OrderStatus.WAITING_AT_STOP,
                start.plusSeconds(140)
        );

        orderService.changeStatus(
                orderId,
                OrderStatus.IN_PROGRESS,
                start.plusSeconds(440)
        );

        PriceService.PriceBreakdown breakdown =
                priceService.breakdown(
                        orderId,
                        start.plusSeconds(450)
                );

        assertEquals(4, breakdown.paidWaitMinutes());

        assertEquals(
                new BigDecimal("20.00"),
                breakdown.waitPart()
        );
    }

    @Test
    void ongoingWaitIsCountedUntilProvidedNow() {

        long orderId = createOrder(
                OrderType.PASSENGER, a, b
        );

        LocalDateTime start = startTrip(orderId);

        LocalDateTime waitStart = start.plusSeconds(10);

        orderService.changeStatus(
                orderId,
                OrderStatus.WAITING_AT_STOP,
                waitStart
        );

        PriceService.PriceBreakdown breakdown =
                priceService.breakdown(
                        orderId,
                        waitStart.plusSeconds(250)
                );

        assertEquals(3, breakdown.paidWaitMinutes());

        assertEquals(
                new BigDecimal("15.00"),
                breakdown.waitPart()
        );
    }

    @Test
    void parcelAndPassengerHaveSamePrice() {

        long passengerId = createOrder(
                OrderType.PASSENGER, a, b
        );

        long parcelId = createOrder(
                OrderType.PARCEL, a, b
        );

        assertEquals(
                0,
                priceService.calculatePrice(passengerId)
                        .compareTo(
                                priceService.calculatePrice(parcelId)
                        )
        );
    }

    @Test
    void calculateAndSavePriceWritesPriceToOrder() {

        long orderId = createOrder(
                OrderType.PASSENGER, a, b
        );

        BigDecimal calculated =
                priceService.calculateAndSavePrice(orderId);

        Order savedOrder =
                orderService.getOrder(orderId).orElseThrow();

        assertNotNull(savedOrder.price());

        assertEquals(
                0,
                calculated.compareTo(savedOrder.price())
        );
    }

    @Test
    void breakdownTotalIsRoundedSumOfParts() {

        long orderId = createOrder(
                OrderType.PASSENGER, a, b
        );

        LocalDateTime start = startTrip(orderId);

        orderService.changeStatus(
                orderId,
                OrderStatus.WAITING_AT_STOP,
                start
        );

        orderService.changeStatus(
                orderId,
                OrderStatus.IN_PROGRESS,
                start.plusSeconds(121)
        );

        PriceService.PriceBreakdown breakdown =
                priceService.breakdown(
                        orderId,
                        start.plusSeconds(130)
                );
        BigDecimal expected =
                breakdown.distancePart()
                        .add(breakdown.waitPart())
                        .setScale(0, RoundingMode.HALF_UP)
                        .setScale(2);

        assertEquals(
                0,
                expected.compareTo(breakdown.total())
        );
    }

    @Test
    void missingOrderThrowsExpectedException() {

        IllegalArgumentException error =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> priceService.calculatePrice(Long.MAX_VALUE)
                );

        assertEquals(
                "Нет заказа: " + Long.MAX_VALUE,
                error.getMessage()
        );
    }

    // Привязка координат к существующей дорожной сети.
    private Point snap(double lat, double lon) {

        SnapResult result =
                roadRouteService.snapToRoad(lat, lon);

        assertNotNull(result);
        assertNotNull(result.point());

        return result.point();
    }

    private long createOrder(
            OrderType type,
            Point from,
            Point to
    ) {

        return orderService.createOrder(
                clientId,
                type,
                from,
                to,
                java.util.List.of()
        );
    }

    // Начало поездки: OFFERED → DRIVER_EN_ROUTE → IN_PROGRESS.
    private LocalDateTime startTrip(long orderId) {

        LocalDateTime start =
                LocalDateTime.now().plusMinutes(2);

        orderService.changeStatus(
                orderId,
                OrderStatus.OFFERED,
                start
        );

        orderService.changeStatus(
                orderId,
                OrderStatus.DRIVER_EN_ROUTE,
                start.plusSeconds(1)
        );

        orderService.changeStatus(
                orderId,
                OrderStatus.IN_PROGRESS,
                start.plusSeconds(2)
        );

        return start.plusSeconds(3);
    }
}
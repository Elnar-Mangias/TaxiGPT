package kg.taxigpt.taxi_gpt.core;

import kg.taxigpt.taxi_gpt.driver.OfferService;
import kg.taxigpt.taxi_gpt.driver.TripService;
import kg.taxigpt.taxi_gpt.map.ArrivalKind;
import kg.taxigpt.taxi_gpt.map.CarArrivedEvent;
import kg.taxigpt.taxi_gpt.rating.DemoOfferCreatedEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DemoDriverBehaviorServiceTest {

    private DemoRuntimeGate runtimeGate;
    private OrderService orders;
    private OfferService offers;
    private TripService trips;
    private JdbcTemplate jdbc;
    private ThreadPoolTaskScheduler scheduler;
    private final List<Runnable> scheduled = new ArrayList<>();
    private DemoDriverBehaviorService behavior;

    @BeforeEach
    void setUp() {
        runtimeGate = new DemoRuntimeGate();
        runtimeGate.enable();
        orders = mock(OrderService.class);
        offers = mock(OfferService.class);
        trips = mock(TripService.class);
        jdbc = mock(JdbcTemplate.class);
        scheduler = mock(ThreadPoolTaskScheduler.class);
        when(scheduler.schedule(any(Runnable.class), any(Instant.class))).thenAnswer(invocation -> {
            scheduled.add(invocation.getArgument(0));
            return mock(ScheduledFuture.class);
        });
        behavior = new DemoDriverBehaviorService(runtimeGate, orders, offers, trips, jdbc, scheduler, 50);
    }

    @Test
    void virtualDriverAcceptsThroughExistingOfferService() {
        when(orders.isDemoOrder(70L)).thenReturn(true);
        behavior.onOfferCreated(new DemoOfferCreatedEvent(70, 701, 7001, 84, 1.25, 76.5, 1));

        scheduled.get(0).run();

        verify(offers).answerOffer(701, true);
    }

    @Test
    void arrivalsUseExistingTripServiceTransitions() {
        when(orders.isDemoOrder(71L)).thenReturn(true);
        behavior.onCarArrived(new CarArrivedEvent(7101, 71, ArrivalKind.PICKUP));
        scheduled.get(0).run();
        verify(trips).pickUpClient(71);

        behavior.onCarArrived(new CarArrivedEvent(7101, 71, ArrivalKind.DESTINATION));
        scheduled.get(1).run();
        verify(trips).finishTrip(71);
    }

    @Test
    void offGatePreventsScheduledDriverActions() {
        when(orders.isDemoOrder(72L)).thenReturn(true);
        behavior.onOfferCreated(new DemoOfferCreatedEvent(72, 702, 7201, 80, 0.5, 79.5, 1));
        try (DemoRuntimeGate.Fence ignored = runtimeGate.fenceOff()) {
            behavior.stopAll();
        }

        scheduled.get(0).run();

        verify(offers, org.mockito.Mockito.never()).answerOffer(702, true);
    }
}

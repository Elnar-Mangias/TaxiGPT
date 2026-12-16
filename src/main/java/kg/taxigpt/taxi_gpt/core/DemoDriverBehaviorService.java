package kg.taxigpt.taxi_gpt.core;

import kg.taxigpt.taxi_gpt.driver.OfferService;
import kg.taxigpt.taxi_gpt.driver.TripService;
import kg.taxigpt.taxi_gpt.map.ArrivalKind;
import kg.taxigpt.taxi_gpt.map.CarArrivedEvent;
import kg.taxigpt.taxi_gpt.rating.DemoOfferCreatedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;

/** Runs virtual driver actions through the existing offer and trip services. */
@Service
public class DemoDriverBehaviorService {

    private static final Logger log = LoggerFactory.getLogger(DemoDriverBehaviorService.class);

    private final DemoRuntimeGate runtimeGate;
    private final OrderService orders;
    private final OfferService offers;
    private final TripService trips;
    private final JdbcTemplate jdbc;
    private final ThreadPoolTaskScheduler scheduler;
    private final long responseDelayMs;
    private final Map<String, ScheduledFuture<?>> tasks = new ConcurrentHashMap<>();

    public DemoDriverBehaviorService(DemoRuntimeGate runtimeGate, OrderService orders,
                                     OfferService offers, TripService trips, JdbcTemplate jdbc,
                                     @Qualifier("dispatchScheduler") ThreadPoolTaskScheduler scheduler,
                                     @Value("${taxigpt.demo.driver-response-delay-ms:1000}") long responseDelayMs) {
        this.runtimeGate = runtimeGate;
        this.orders = orders;
        this.offers = offers;
        this.trips = trips;
        this.jdbc = jdbc;
        this.scheduler = scheduler;
        this.responseDelayMs = Math.max(50, responseDelayMs);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onOfferCreated(DemoOfferCreatedEvent event) {
        schedule("offer:" + event.offerId(), event.orderId(), responseDelayMs,
                () -> offers.answerOffer(event.offerId(), true));
    }

    /** Keep the autopilot's synchronous event publication free of gate waits to avoid shutdown deadlocks. */
    @EventListener
    public void onCarArrived(CarArrivedEvent event) {
        if (!runtimeGate.isEnabled() || !orders.isDemoOrder(event.orderId())) return;
        schedule("arrival:" + event.orderId() + ":" + event.kind(), event.orderId(), 50,
                () -> processArrival(event));
    }

    /** Called while DemoRuntimeGate is fenced OFF. */
    public synchronized void stopAll() {
        tasks.values().forEach(future -> future.cancel(false));
        tasks.clear();
    }

    private synchronized void schedule(String key, long orderId, long delayMs, Runnable action) {
        if (!runtimeGate.isEnabled()) return;
        ScheduledFuture<?> scheduled = scheduler.schedule(() -> {
            tasks.remove(key);
            try {
                runtimeGate.runIfEnabled(() -> {
                    if (orders.isDemoOrder(orderId)) action.run();
                });
            } catch (RuntimeException e) {
                log.error("DEMO driver action failed for {}: {}", key, e.toString());
            }
        }, Instant.now().plusMillis(Math.max(50, delayMs)));
        if (scheduled != null) {
            ScheduledFuture<?> previous = tasks.put(key, scheduled);
            if (previous != null) previous.cancel(false);
        }
    }

    private void processArrival(CarArrivedEvent event) {
        switch (event.kind()) {
            case PICKUP -> trips.pickUpClient(event.orderId());
            case STOP -> waitAtStop(event.orderId());
            case DESTINATION -> trips.finishTrip(event.orderId());
        }
    }

    private void waitAtStop(long orderId) {
        Integer previousStops = jdbc.queryForObject(
                "SELECT COUNT(*) FROM order_status_history WHERE order_id=? AND status='WAITING_AT_STOP'",
                Integer.class, orderId);
        int sequence = (previousStops == null ? 0 : previousStops) + 1;
        trips.startWaiting(orderId);

        Integer waitSeconds = jdbc.query("SELECT wait_seconds FROM order_stops WHERE order_id=? AND seq=?",
                (rs, row) -> rs.getInt(1), orderId, sequence).stream().findFirst().orElse(0);
        schedule("resume:" + orderId, orderId, Math.max(0, waitSeconds) * 1000L,
                () -> trips.resumeTrip(orderId));
    }
}

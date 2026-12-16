package kg.taxigpt.taxi_gpt.core;

import kg.taxigpt.taxi_gpt.rating.DemoOfferCreatedEvent;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** Holds the current DEMO order selection rationale for live client and admin views. */
@Service
public class DemoSelectionService {

    public record Selection(long driverId, int rating, double distanceKm, double score, int rank) {
        public String reason() {
            return String.format(Locale.ROOT,
                    "Позиция диспетчеризации №%d; рейтинг %d, расстояние подачи %.2f км, итоговый балл %.2f.",
                    rank, rating, distanceKm, score);
        }
    }

    private final ConcurrentMap<Long, Selection> selections = new ConcurrentHashMap<>();

    private final OrderService orders;
    private final DemoRuntimeGate runtimeGate;

    public DemoSelectionService(OrderService orders, DemoRuntimeGate runtimeGate) {
        this.orders = orders;
        this.runtimeGate = runtimeGate;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onOfferCreated(DemoOfferCreatedEvent event) {
        runtimeGate.runIfEnabled(() -> {
            if (!orders.isDemoOrder(event.orderId())) return;
            selections.put(event.orderId(), new Selection(event.driverId(), event.rating(),
                    event.distanceKm(), event.score(), event.rank()));
        });
    }

    public Optional<Selection> selection(long orderId, long currentDriverId) {
        Selection selection = selections.get(orderId);
        return selection != null && selection.driverId() == currentDriverId
                ? Optional.of(selection) : Optional.empty();
    }

    public void clear() {
        selections.clear();
    }
}

package kg.taxigpt.taxi_gpt.rating;

import kg.taxigpt.taxi_gpt.core.Order;
import kg.taxigpt.taxi_gpt.core.OrderService;
import kg.taxigpt.taxi_gpt.core.OrderStatus;
import kg.taxigpt.taxi_gpt.core.SettingsService;
import kg.taxigpt.taxi_gpt.core.DemoRuntimeGate;
import kg.taxigpt.taxi_gpt.driver.OfferAnsweredEvent;
import kg.taxigpt.taxi_gpt.driver.OfferService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;

// Диспетчер заказов: предлагает заказ водителям по очереди (по баллам)
@Service
public class DispatchService {

    private static final Logger log = LoggerFactory.getLogger(DispatchService.class);

    private final DriverRankingService rankingService;
    private final OfferService offerService;
    private final OrderService orderService;
    private final SettingsService settingsService;
    private final ThreadPoolTaskScheduler dispatchScheduler;
    private final DemoRuntimeGate demoRuntimeGate;
    private final ApplicationEventPublisher eventPublisher;

    // Шаблон «каждый шаг в своей НОВОЙ транзакции» (только для боевого пути после коммита)
    private final TransactionTemplate ownTxTemplate;

    // Запланированные проверки таймаута: orderId -> задача
    private final Map<Long, ScheduledFuture<?>> tasks = new ConcurrentHashMap<>();

    public DispatchService(DriverRankingService rankingService, OfferService offerService,
                           OrderService orderService, SettingsService settingsService,
                           ThreadPoolTaskScheduler dispatchScheduler,
                           PlatformTransactionManager transactionManager,
                           DemoRuntimeGate demoRuntimeGate,
                           ApplicationEventPublisher eventPublisher) {
        this.rankingService = rankingService;
        this.offerService = offerService;
        this.orderService = orderService;
        this.settingsService = settingsService;
        this.dispatchScheduler = dispatchScheduler;
        this.demoRuntimeGate = demoRuntimeGate;
        this.eventPublisher = eventPublisher;
        this.ownTxTemplate = new TransactionTemplate(transactionManager);
        this.ownTxTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // Запустить подбор водителя: заказ должен быть в SEARCHING
    public void startDispatch(long orderId) {
        runForOrder(orderId, () -> startDispatchInScope(orderId));
    }

    private void startDispatchInScope(long orderId) {
        Optional<Order> order = orderService.getOrder(orderId);
        if (order.isEmpty()) {
            throw new IllegalStateException("Заказ №" + orderId + " не найден");
        }
        if (order.get().status() != OrderStatus.SEARCHING) {
            throw new IllegalStateException("Заказ №" + orderId + " не в поиске водителя: "
                    + order.get().status());
        }
        offerToNext(orderId, false);
    }

    // Шаг «предложить следующему» (package-private, чтобы тесты могли вызвать)
    // ownTx = true: каждый шаг идёт в своей новой транзакции (боевой путь после коммита)
    void offerToNext(long orderId, boolean ownTx) {
        runForOrder(orderId, () -> offerToNextInScope(orderId, ownTx));
    }

    private void offerToNextInScope(long orderId, boolean ownTx) {
        cancelTask(orderId); // старая задача по заказу больше не нужна
        Optional<Order> order = orderService.getOrder(orderId);
        if (order.isEmpty() || order.get().status() != OrderStatus.SEARCHING) {
            log.warn("Диспетчер: заказ №{} не найден или уже не в поиске, ничего не делаю", orderId);
            return;
        }
        offerFromList(orderId, rankingService.rankDrivers(orderId), ownTx);
    }

    // Для тестов: предложить из готового списка в текущей транзакции
    void offerFromList(long orderId, List<RankedDriver> ranked) {
        offerFromList(orderId, ranked, false);
    }
    // Предложить заказ первому подходящему водителю из списка
    void offerFromList(long orderId, List<RankedDriver> ranked, boolean ownTx) {
        runForOrder(orderId, () -> offerFromListInScope(orderId, ranked, ownTx));
    }

    private void offerFromListInScope(long orderId, List<RankedDriver> ranked, boolean ownTx) {
        for (int index = 0; index < ranked.size(); index++) {
            RankedDriver driver = ranked.get(index);
            try {
                long offerId = offerToDriver(orderId, driver.driverId(), ownTx);
                scheduleTimeout(orderId, offerId);
                if (orderService.isDemoOrder(orderId)) {
                    eventPublisher.publishEvent(new DemoOfferCreatedEvent(orderId, offerId, driver.driverId(),
                            driver.rating(), driver.distanceKm(), driver.score(), index + 1));
                }
                log.info("Диспетчер: заказ №{} предложен водителю {} (предложение №{})",
                        orderId, driver.driverId(), offerId);
                return;
            } catch (IllegalStateException e) {
                // водитель стал занят или ушёл с линии: пробуем следующего
                log.info("Диспетчер: водитель {} пропущен: {}", driver.driverId(), e.getMessage());
            }
        }
        // Предложить некому
        Optional<Order> order = orderService.getOrder(orderId);
        if (order.isPresent() && order.get().status() == OrderStatus.SEARCHING) {
            if (ownTx) {
                ownTxTemplate.executeWithoutResult(status ->
                        orderService.changeStatus(orderId, OrderStatus.NO_DRIVER_FOUND));
            } else {
                orderService.changeStatus(orderId, OrderStatus.NO_DRIVER_FOUND);
            }
            log.info("Диспетчер: для заказа №{} водитель не найден", orderId);
        } else {
            log.warn("Диспетчер: заказ №{} уже не в поиске, статус не меняю", orderId);
        }
    }

    // Одно предложение: либо в текущей транзакции, либо в своей новой.
    // Своя новая нужна в бою: отказ одного водителя (IllegalStateException) откатывает только этот шаг
    private long offerToDriver(long orderId, long driverId, boolean ownTx) {
        if (ownTx) {
            Long offerId = ownTxTemplate.execute(status -> offerService.offerToDriver(orderId, driverId));
            return offerId;
        }
        return offerService.offerToDriver(orderId, driverId);
    }

    // Сработал таймер: если водитель молчит, предложение истекает
    public void checkTimeout(long offerId) {
        if (orderService.isDemoOffer(offerId)) {
            demoRuntimeGate.runIfEnabled(() -> checkTimeoutInScope(offerId));
            return;
        }
        checkTimeoutInScope(offerId);
    }

    private void checkTimeoutInScope(long offerId) {
        try {
            boolean expired = offerService.expireOffer(offerId);
            if (expired) {
                log.info("Диспетчер: предложение №{} истекло по таймауту", offerId);
            } else {
                log.debug("Диспетчер: предложение №{} уже обработано", offerId);
            }
        } catch (Exception e) {
            // нет заказа или предложения (например, после отката теста): просто в лог
            log.warn("Диспетчер: проверка таймаута предложения №{} пропущена: {}", offerId, e.toString());
        }
    }

    // Слушатель: тонкая обёртка. REQUIRES_NEW: работаем уже после коммита ответа, в чистой транзакции.
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onOfferAnswered(OfferAnsweredEvent event) {
        handleAnswer(event, true);
    }

    // Для тестов: логика ответа водителя в текущей (тестовой) транзакции
    void handleAnswer(OfferAnsweredEvent event) {
        handleAnswer(event, false);
    }

    // Вся логика ответа водителя (без @Transactional; исключения ловит и пишет в лог)
    void handleAnswer(OfferAnsweredEvent event, boolean ownTx) {
        try {
            if (event.accepted()) {
                cancelTask(event.orderId());
                log.info("Диспетчер: заказ №{} принят водителем {}, подбор завершён",
                        event.orderId(), event.driverId());
            } else {
                offerToNext(event.orderId(), ownTx);
            }
        } catch (Exception e) {
            log.error("Диспетчер: ошибка при обработке ответа по заказу №" + event.orderId(), e);
        }
    }

    // Остановить подбор (например, клиент отменил заказ)
    public void stopDispatch(long orderId) {
        runForOrder(orderId, () -> {
            cancelTask(orderId);
            offerService.closePendingOffers(orderId);
            log.info("Диспетчер: подбор по заказу №{} остановлен", orderId);
        });
    }

    // ---------- вспомогательные методы ----------

    /** Cancels every scheduled timeout belonging to explicitly marked DEMO orders. */
    public void cancelDemoTasks() {
        for (Long orderId : orderService.demoOrderIds()) {
            cancelTask(orderId);
        }
    }

    private void runForOrder(long orderId, Runnable operation) {
        if (orderService.isDemoOrder(orderId)) {
            if (!demoRuntimeGate.runIfEnabled(operation)) {
                cancelTask(orderId);
            }
        } else {
            operation.run();
        }
    }

    private void scheduleTimeout(long orderId, long offerId) {
        long seconds = (long) settingsService.getNumber("driver_answer_seconds");
        ScheduledFuture<?> future = dispatchScheduler.schedule(
                () -> checkTimeout(offerId), Instant.now().plusSeconds(seconds));
        ScheduledFuture<?> old = tasks.put(orderId, future);
        if (old != null) {
            old.cancel(false);
        }
    }

    private void cancelTask(long orderId) {
        ScheduledFuture<?> old = tasks.remove(orderId);
        if (old != null) {
            old.cancel(false);
        }
    }
}

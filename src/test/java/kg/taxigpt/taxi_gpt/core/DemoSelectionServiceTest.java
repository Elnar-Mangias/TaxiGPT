package kg.taxigpt.taxi_gpt.core;

import kg.taxigpt.taxi_gpt.rating.DemoOfferCreatedEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DemoSelectionServiceTest {

    @Test
    void storesCurrentDemoDispatchRankAndExplainsSelection() {
        OrderService orders = mock(OrderService.class);
        DemoRuntimeGate gate = new DemoRuntimeGate();
        gate.enable();
        when(orders.isDemoOrder(91)).thenReturn(true);
        DemoSelectionService service = new DemoSelectionService(orders, gate);

        service.onOfferCreated(new DemoOfferCreatedEvent(91, 910, 911, 86, 1.75, 78.2, 2));

        DemoSelectionService.Selection selected = service.selection(91, 911).orElseThrow();
        assertEquals(2, selected.rank());
        assertTrue(selected.reason().contains("рейтинг 86"));
        assertTrue(selected.reason().contains("1.75 км"));
        assertTrue(selected.reason().contains("78.20"));
        assertTrue(service.selection(91, 912).isEmpty());
    }

    @Test
    void doesNotKeepASelectionWhenDemoIsOffOrOrderIsReal() {
        OrderService orders = mock(OrderService.class);
        DemoRuntimeGate gate = new DemoRuntimeGate();
        when(orders.isDemoOrder(92)).thenReturn(true);
        when(orders.isDemoOrder(93)).thenReturn(false);
        DemoSelectionService service = new DemoSelectionService(orders, gate);

        service.onOfferCreated(new DemoOfferCreatedEvent(92, 920, 921, 80, 1.0, 79.0, 1));
        gate.enable();
        service.onOfferCreated(new DemoOfferCreatedEvent(93, 930, 931, 80, 1.0, 79.0, 1));

        assertTrue(service.selection(92, 921).isEmpty());
        assertTrue(service.selection(93, 931).isEmpty());
    }
}

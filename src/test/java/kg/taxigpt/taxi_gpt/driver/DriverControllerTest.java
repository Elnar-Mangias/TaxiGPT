package kg.taxigpt.taxi_gpt.driver;

import kg.taxigpt.taxi_gpt.client.PriceService;
import kg.taxigpt.taxi_gpt.core.OrderService;
import kg.taxigpt.taxi_gpt.core.Point;
import kg.taxigpt.taxi_gpt.rating.RatingLevelService;
import kg.taxigpt.taxi_gpt.web.AuthController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Optional;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// Базовые тесты API без запуска PostgreSQL.
class DriverControllerTest {
    private JdbcTemplate jdbc;
    private OfferService offers;
    private TripService trips;
    private EarningsService earnings;
    private OrderService orders;
    private PriceService prices;
    private RatingLevelService levels;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        offers = mock(OfferService.class);
        trips = mock(TripService.class);
        earnings = mock(EarningsService.class);
        orders = mock(OrderService.class);
        prices = mock(PriceService.class);
        levels = mock(RatingLevelService.class);
        DriverController controller = new DriverController(jdbc, offers, trips, earnings, orders, prices, levels);
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    private MockHttpSession driverSession() {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(AuthController.SESSION_USER_ID, 17L);
        return session;
    }

    @Test
    void unauthenticatedRequestReturns401() throws Exception {
        mvc.perform(get("/api/driver/offer"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("Нужно войти"));
    }

    @Test
    void noOfferReturnsFalse() throws Exception {
        when(offers.currentOffer(17L)).thenReturn(Optional.empty());
        mvc.perform(get("/api/driver/offer").session(driverSession()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.offer").value(false));
    }

    @Test
    void positionReturnsSnappedCoordinates() throws Exception {
        when(trips.setPosition(17L, 42.8, 74.5)).thenReturn(new Point(42.81, 74.51));
        mvc.perform(post("/api/driver/position").session(driverSession())
                        .contentType("application/json").content("{\"lat\":42.8,\"lon\":74.5}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lat").value(42.81))
                .andExpect(jsonPath("$.lon").value(74.51));
        verify(trips).setPosition(17L, 42.8, 74.5);
    }

    @Test
    void onlineRuleErrorReturns400() throws Exception {
        doThrow(new IllegalStateException("Сначала укажите местоположение"))
                .when(trips).goOnline(17L);
        mvc.perform(post("/api/driver/online").session(driverSession()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Сначала укажите местоположение"));
    }
}

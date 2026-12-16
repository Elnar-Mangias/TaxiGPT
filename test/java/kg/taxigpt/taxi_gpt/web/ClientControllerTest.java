package kg.taxigpt.taxi_gpt.web;

import com.jayway.jsonpath.JsonPath;
import kg.taxigpt.taxi_gpt.core.Role;
import kg.taxigpt.taxi_gpt.core.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ClientControllerTest {

    @Autowired MockMvc mvc;
    @Autowired UserService userService;
    @Autowired JdbcTemplate jdbc;

    // JSON заказа: две точки в Бишкеке, без остановок
    private static final String ORDER_JSON = """
            {"type":"PASSENGER",
             "from":{"lat":42.87,"lon":74.59},
             "to":{"lat":42.90,"lon":74.62},
             "stops":[]}""";

    private static int counter = 0;

    /** Создаёт клиента и возвращает его id. */
    private long createClient(String login) {
        userService.register(login, "pass1234", Role.CLIENT, "Тест Клиент");
        return jdbc.queryForObject("SELECT id FROM users WHERE login = ?", Long.class, login);
    }

    /** Вход через POST /api/auth/login, возвращает сессию. */
    private MockHttpSession login(String login) throws Exception {
        MvcResult r = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"pass1234\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) r.getRequest().getSession();
    }

    /** Создаёт водителя, делает его онлайн с позицией, возвращает id. */
    private long createOnlineDriver(String login) {
        userService.register(login, "pass1234", Role.DRIVER, "Тест Водитель");
        long id = jdbc.queryForObject("SELECT id FROM users WHERE login = ?", Long.class, login);
        jdbc.update("UPDATE drivers SET is_online = true, lat = 42.871, lon = 74.591 WHERE user_id = ?", id);
        return id;
    }

    // ---------- Общие шаги ----------

    private String uniqueLogin() {
        counter++;
        return "+99655" + String.format("%07d", 7000000 + counter + (int) (System.nanoTime() % 1000));
    }

    private MockHttpSession newClientSession() throws Exception {
        String login = uniqueLogin();
        createClient(login);
        return login(login);
    }

    private long createOrder(MockHttpSession s) throws Exception {
        MvcResult r = mvc.perform(post("/api/client/orders").session(s)
                        .contentType(MediaType.APPLICATION_JSON).content(ORDER_JSON))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.orderId", notNullValue()))
                .andReturn();
        Number n = JsonPath.read(r.getResponse().getContentAsString(), "$.orderId");
        return n.longValue();
    }

    // ---------- Тесты ----------

    @Test
    void withoutLogin401() throws Exception {
        mvc.perform(get("/api/client/orders/active")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/client/orders")).andExpect(status().isUnauthorized());
    }
    @Test
    void routeWithoutLogin401() throws Exception {
        mvc.perform(post("/api/client/route")
                        .contentType(MediaType.APPLICATION_JSON).content(ORDER_JSON))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void routeReturnsPointsAlongRoads() throws Exception {
        MockHttpSession s = newClientSession();
        mvc.perform(post("/api/client/route").session(s)
                        .contentType(MediaType.APPLICATION_JSON).content(ORDER_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.points[0]", notNullValue()))
                .andExpect(jsonPath("$.lengthM", notNullValue()));
    }

    @Test
    void estimateReturnsDistanceAndPrice() throws Exception {
        MockHttpSession s = newClientSession();
        mvc.perform(post("/api/client/estimate").session(s)
                        .contentType(MediaType.APPLICATION_JSON).content(ORDER_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.distanceKm", notNullValue()))
                .andExpect(jsonPath("$.price", notNullValue()));
    }

    @Test
    void createOrderWithDriverShowsActiveOffered() throws Exception {
        createOnlineDriver(uniqueLogin());
        MockHttpSession s = newClientSession();
        long id = createOrder(s);
        mvc.perform(get("/api/client/orders/active").session(s))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value(id))
                .andExpect(jsonPath("$.status").value("OFFERED"));
    }

    @Test
    void createOrderWithoutDriversGivesNoActive() throws Exception {
        MockHttpSession s = newClientSession();
        long id = createOrder(s);
        // водителей нет: статус NO_DRIVER_FOUND, активного заказа нет
        mvc.perform(get("/api/client/orders/active").session(s))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false));
        // но в истории он есть
        mvc.perform(get("/api/client/orders").session(s))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].orderId").value(id))
                .andExpect(jsonPath("$[0].status").value("NO_DRIVER_FOUND"));
    }

    @Test
    void secondOrderWhileActiveGives400() throws Exception {
        createOnlineDriver(uniqueLogin());
        MockHttpSession s = newClientSession();
        createOrder(s);
        mvc.perform(post("/api/client/orders").session(s)
                        .contentType(MediaType.APPLICATION_JSON).content(ORDER_JSON))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", notNullValue()));
    }

    @Test
    void foreignOrderCancelAndReviewGive403() throws Exception {
        createOnlineDriver(uniqueLogin());
        MockHttpSession owner = newClientSession();
        long id = createOrder(owner);
        MockHttpSession stranger = newClientSession();

        mvc.perform(post("/api/client/orders/" + id + "/cancel").session(stranger))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("Нет доступа"));
        mvc.perform(post("/api/client/orders/" + id + "/review").session(stranger)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"stars\":5}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void notExistingOrderGives404() throws Exception {
        MockHttpSession s = newClientSession();
        mvc.perform(post("/api/client/orders/999999999/cancel").session(s))
                .andExpect(status().isNotFound());
    }

    @Test
    void cancelOk() throws Exception {
        createOnlineDriver(uniqueLogin());
        MockHttpSession s = newClientSession();
        long id = createOrder(s);
        mvc.perform(post("/api/client/orders/" + id + "/cancel").session(s))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        mvc.perform(get("/api/client/orders/active").session(s))
                .andExpect(jsonPath("$.active").value(false));
    }

    @Test
    void reviewAfterCompletionChangesRating() throws Exception {
        long driverId = createOnlineDriver(uniqueLogin());
        MockHttpSession s = newClientSession();
        long id = createOrder(s);
        // завершаем заказ SQL-запросом: статус COMPLETED и водитель
        jdbc.update("UPDATE orders SET status = 'COMPLETED', driver_id = ? WHERE id = ?", driverId, id);

        mvc.perform(post("/api/client/orders/" + id + "/review").session(s)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"stars\":5}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));

        mvc.perform(get("/api/client/orders").session(s))
                .andExpect(jsonPath("$[0].stars").value(5));
    }

    @Test
    void historyIsListForNewClient() throws Exception {
        MockHttpSession s = newClientSession();
        mvc.perform(get("/api/client/orders").session(s))
                .andExpect(status().isOk())
                .andExpect(content().json("[]"));
    }

    @Test
    void rulesErrorGives400WithErrorField() throws Exception {
        MockHttpSession s = newClientSession();
        String bad = ORDER_JSON.replace("PASSENGER", "BOAT");
        mvc.perform(post("/api/client/orders").session(s)
                        .contentType(MediaType.APPLICATION_JSON).content(bad))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", notNullValue()));
    }

    @Test
    void clientHtmlIsServed() throws Exception {
        mvc.perform(get("/client.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("OpenStreetMap contributors")));
    }
}
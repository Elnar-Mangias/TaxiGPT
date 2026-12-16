package kg.taxigpt.taxi_gpt.web;

import java.nio.charset.StandardCharsets;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import kg.taxigpt.taxi_gpt.core.Role;
import kg.taxigpt.taxi_gpt.core.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.hamcrest.Matchers.containsString;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class MapControllerTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private UserService userService;

    @Autowired
    private ObjectMapper mapper;

    @Test
    void roadsReturnsFeatureCollectionWithPhysicalRoads() throws Exception {
        // тот же SQL-фильтр, что и в контроллере
        Integer expected = jdbc.queryForObject(
                "SELECT COUNT(*) FROM road_edges "
                        + "WHERE is_oneway = true OR (is_oneway = false AND from_node < to_node)",
                Integer.class);
        assertNotNull(expected);
        assertTrue(expected > 0, "в базе нет дорог");

        String body = mvc.perform(get("/api/map/roads"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        JsonNode root = mapper.readTree(body);
        assertEquals("FeatureCollection", root.get("type").asText());

        JsonNode features = root.get("features");
        assertEquals(expected.intValue(), features.size());

        // у каждой дороги минимум 2 координаты
        for (JsonNode f : features) {
            assertTrue(f.get("geometry").get("coordinates").size() >= 2);
        }

        // первая координата первой дороги: [долгота, широта]
        JsonNode first = features.get(0).get("geometry").get("coordinates").get(0);
        double lon = first.get(0).asDouble();
        double lat = first.get(1).asDouble();
        assertTrue(lon > 74.5 && lon < 74.7, "долгота вне Бишкека: " + lon);
        assertTrue(lat > 42.8 && lat < 42.9, "широта вне Бишкека: " + lat);
    }

    @Test
    void carsShowsOnlyOnlineDrivers() throws Exception {
        String login = "map_test_" + System.nanoTime();
        long id = userService.register(login, "Test12345!", Role.DRIVER, "Тест Водитель");

        // пока не онлайн: в ответе нет
        assertNull(findCar(id));

        jdbc.update("UPDATE drivers SET is_online = true, lat = 42.875, lon = 74.612 WHERE user_id = ?", id);

        JsonNode car = findCar(id);
        assertNotNull(car, "онлайн-водитель не найден в ответе");
        assertEquals("Тест Водитель", car.get("name").asText());
        assertEquals(42.875, car.get("lat").asDouble(), 1e-9);
        assertEquals(74.612, car.get("lon").asDouble(), 1e-9);
        assertFalse(car.get("busy").asBoolean());
        assertEquals(50, car.get("rating").asInt());
    }

    @Test
    void mapPageContainsOsmAttribution() throws Exception {
        mvc.perform(get("/map.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("OpenStreetMap contributors")));
    }

    @Test
    void clientPageLoadsDriverCarsUsingItsExistingTaxiIcon() throws Exception {
        mvc.perform(get("/client.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("fetch('/api/map/cars'")))
                .andExpect(content().string(containsString("<div class=\"car\">🚕</div>")));
    }

// Ищет машину по id в ответе /api/map/cars (null, если нет)
// Ищет машину по id в ответе /api/map/cars (null, если нет)
private JsonNode findCar(long id) throws Exception {
    String body = mvc.perform(get("/api/map/cars"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    for (JsonNode n : mapper.readTree(body)) {
        if (n.get("id").asLong() == id) {
            return n;
        }
    }
    return null;
}
}

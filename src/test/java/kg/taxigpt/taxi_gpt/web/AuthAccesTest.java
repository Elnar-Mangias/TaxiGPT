package kg.taxigpt.taxi_gpt.web;

import kg.taxigpt.taxi_gpt.core.Role;
import kg.taxigpt.taxi_gpt.core.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AuthAccessTest {

    private static final String PASS = "test1234";

    @Autowired
    MockMvc mvc;
    @Autowired
    UserService userService;
    @Autowired
    AccessService accessService;

    // Регистрация через API, возвращает сессию вошедшего
    private MockHttpSession registerAs(String login, String role) throws Exception {
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post("/api/auth/register").session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASS
                                + "\",\"name\":\"Тест\",\"role\":\"" + role + "\"}"))
                .andExpect(status().isCreated());
        return session;
    }

    // Вход админа, возвращает сессию
    private MockHttpSession loginAdmin() throws Exception {
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post("/api/auth/login").session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"admin\",\"password\":\"admin1234\"}"))
                .andExpect(status().isOk());
        return session;
    }

    @Test
    void registerClientThenMeShowsHim() throws Exception {
        MockHttpSession session = registerAs("clientone", "CLIENT");
        mvc.perform(get("/api/auth/me").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.login").value("clientone"))
                .andExpect(jsonPath("$.role").value("CLIENT"));
    }

    @Test
    void registerWithAdminRoleGives400() throws Exception {
        mvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"hacker1\",\"password\":\"" + PASS
                                + "\",\"name\":\"Х\",\"role\":\"ADMIN\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void adminLoginGives200AndAdminRole() throws Exception {
        mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"admin\",\"password\":\"admin1234\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("ADMIN"));
    }

    @Test
    void wrongPasswordGives401() throws Exception {
        mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"admin\",\"password\":\"wrongpass\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void meWithoutLoginGives401() throws Exception {
        mvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized());
    }
    @Test
    void clientPingWithoutLoginGives401() throws Exception {
        mvc.perform(get("/api/client/ping"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("Нужно войти"));
    }

    @Test
    void clientRights() throws Exception {
        MockHttpSession s = registerAs("clienttwo", "CLIENT");
        mvc.perform(get("/api/client/ping").session(s))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.role").value("CLIENT"));
        mvc.perform(get("/api/driver/ping").session(s))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("Нет доступа"));
        mvc.perform(get("/api/admin/ping").session(s)).andExpect(status().isForbidden());
        mvc.perform(get("/api/demo/ping").session(s)).andExpect(status().isOk());
    }

    @Test
    void driverRights() throws Exception {
        MockHttpSession s = registerAs("driverone", "DRIVER");
        mvc.perform(get("/api/driver/ping").session(s))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("DRIVER"));
        mvc.perform(get("/api/client/ping").session(s)).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/ping").session(s)).andExpect(status().isForbidden());
    }

    @Test
    void adminHasAllFourPings() throws Exception {
        MockHttpSession s = loginAdmin();
        mvc.perform(get("/api/client/ping").session(s)).andExpect(status().isOk());
        mvc.perform(get("/api/driver/ping").session(s)).andExpect(status().isOk());
        mvc.perform(get("/api/admin/ping").session(s))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("ADMIN"));
        mvc.perform(get("/api/demo/ping").session(s)).andExpect(status().isOk());
    }

    @Test
    void unknownApiPathGives403ForLoggedIn() throws Exception {
        MockHttpSession client = registerAs("clientthree", "CLIENT");
        mvc.perform(get("/api/foo/bar").session(client)).andExpect(status().isForbidden());
        MockHttpSession admin = loginAdmin();
        mvc.perform(get("/api/foo/bar").session(admin)).andExpect(status().isForbidden());
    }

    @Test
    void mapStaysPublic() throws Exception {
        mvc.perform(get("/api/map/roads")).andExpect(status().isOk());
        mvc.perform(get("/api/map/cars")).andExpect(status().isOk());
    }

    @Test
    void logoutThenMeGives401() throws Exception {
        MockHttpSession s = registerAs("clientfour", "CLIENT");
        mvc.perform(post("/api/auth/logout").session(s)).andExpect(status().isOk());
        mvc.perform(get("/api/auth/me").session(s)).andExpect(status().isUnauthorized());
    }

    @Test
    void checkAccessDirectForAllRoles() {
        long clientId = userService.register("clientfive", PASS, Role.CLIENT, "К");
        long driverId = userService.register("driverfive", PASS, Role.DRIVER, "В");
        long adminId = userService.login("admin", "admin1234").orElseThrow().id();

        // клиент
        assertTrue(accessService.checkAccess(clientId, "/api/client/ping"));
        assertFalse(accessService.checkAccess(clientId, "/api/driver/ping"));
        assertFalse(accessService.checkAccess(clientId, "/api/admin/overview"));
        assertTrue(accessService.checkAccess(clientId, "/api/demo/ping"));
        assertFalse(accessService.checkAccess(clientId, "/api/foo/bar"));

        // водитель
        assertTrue(accessService.checkAccess(driverId, "/api/driver/ping"));
        assertFalse(accessService.checkAccess(driverId, "/api/client/ping"));
        assertFalse(accessService.checkAccess(driverId, "/api/admin/overview"));
        assertTrue(accessService.checkAccess(driverId, "/api/demo/ping"));
        // админ
        assertTrue(accessService.checkAccess(adminId, "/api/client/ping"));
        assertTrue(accessService.checkAccess(adminId, "/api/driver/ping"));
        assertTrue(accessService.checkAccess(adminId, "/api/admin/overview"));
        assertTrue(accessService.checkAccess(adminId, "/api/demo/ping"));
        assertFalse(accessService.checkAccess(adminId, "/api/foo/bar"));

        // несуществующий пользователь
        assertFalse(accessService.checkAccess(-1L, "/api/demo/ping"));
    }
}
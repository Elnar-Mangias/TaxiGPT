package kg.taxigpt.taxi_gpt.web;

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
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AdminControllerTest {

    @Autowired MockMvc mvc;
    @Autowired UserService userService;
    @Autowired JdbcTemplate jdbc;
    @Autowired AccessService accessService;

    private MockHttpSession sessionFor(long id) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(AuthController.SESSION_USER_ID, id);
        return session;
    }

    private long createUser(String suffix, Role role) {
        return userService.register("admin_test_" + suffix, "test-password", role, "Test " + suffix);
    }

    private long adminId() {
        return userService.login("admin", "admin1234").orElseThrow().id();
    }

    @Test
    void unauthenticatedAndNonAdminCannotUseAdminApi() throws Exception {
        mvc.perform(get("/api/admin/overview")).andExpect(status().isUnauthorized());
        MockHttpSession client = sessionFor(createUser("client", Role.CLIENT));
        mvc.perform(get("/api/admin/users").session(client))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/demo/status")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/demo/status").session(client)).andExpect(status().isForbidden());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/admin/demo/on").session(client))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/drivers").session(client)).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/orders").session(client)).andExpect(status().isForbidden());
        mvc.perform(patch("/api/admin/users/{id}/role", adminId()).session(client)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"CLIENT\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminCanReadDemoStatus() throws Exception {
        mvc.perform(get("/api/admin/demo/status").session(sessionFor(adminId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").exists())
                .andExpect(jsonPath("$.runtimeEnabled").exists())
                .andExpect(jsonPath("$.recoveryRequired").exists());
    }

    @Test
    void adminPageIsServedAsStaticResource() throws Exception {
        mvc.perform(get("/admin.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("overviewCards")));
    }

    @Test
    void adminCanReadListsAndStatisticsWithoutPasswordFields() throws Exception {
        long admin = adminId();
        mvc.perform(get("/api/admin/overview").session(sessionFor(admin)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.users").exists());
        String users = mvc.perform(get("/api/admin/users").session(sessionFor(admin)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isArray())
                .andReturn().getResponse().getContentAsString();
        org.junit.jupiter.api.Assertions.assertFalse(users.contains("password_hash"));
        mvc.perform(get("/api/admin/drivers").session(sessionFor(admin)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isArray());
        mvc.perform(get("/api/admin/orders").session(sessionFor(admin)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isArray());
    }

    @Test
    void adminListsReturnDemoVehicleAndDriverOwnershipForDriversAndOrders() throws Exception {
        long admin = adminId();
        String suffix = Long.toString(System.nanoTime());
        long driver = userService.createDemoUserIfMissing(
                "demo-driver-01", "test-password", Role.DRIVER, "Demo driver", true);
        long client = userService.createDemoUserIfMissing(
                "admin_demo_client_" + suffix, "test-password", Role.CLIENT, "Demo client", false);
        jdbc.update("INSERT INTO orders (client_id,driver_id,type,status,from_lat,from_lon,to_lat,to_lon,is_demo) "
                        + "VALUES (?,?,'PASSENGER','IN_PROGRESS',42.0,74.0,42.1,74.1,true)",
                client, driver);

        mvc.perform(get("/api/admin/drivers").session(sessionFor(admin))
                        .param("search", "demo-driver-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].isDemo").value(true))
                .andExpect(jsonPath("$.items[0].vehicle").value("Toyota Prius"));

        mvc.perform(get("/api/admin/orders").session(sessionFor(admin))
                        .param("search", "admin_demo_client_" + suffix))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].driverIsDemo").value(true))
                .andExpect(jsonPath("$.items[0].driverVehicle").value("Toyota Prius"));
    }

    @Test
    void listEndpointsApplyFiltersAndBoundPageSize() throws Exception {
        long admin = adminId();
        createUser("filter_client", Role.CLIENT);
        mvc.perform(get("/api/admin/users").session(sessionFor(admin))
                        .param("role", "CLIENT").param("search", "filter_client").param("size", "10"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].role").value("CLIENT"));
        mvc.perform(get("/api/admin/users").session(sessionFor(admin)).param("size", "101"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void adminCanPromoteClientAndDriverIsInitializedOffline() throws Exception {
        long admin = adminId();
        long client = createUser("promote", Role.CLIENT);
        mvc.perform(patch("/api/admin/users/{id}/role", client).session(sessionFor(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"DRIVER\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.role").value("DRIVER"));
        assertEquals("DRIVER", jdbc.queryForObject("SELECT role FROM users WHERE id=?", String.class, client));
        assertEquals(Boolean.FALSE, jdbc.queryForObject("SELECT is_online FROM drivers WHERE user_id=?", Boolean.class, client));
    }

    @Test
    void userCannotChangeOwnAdminRole() throws Exception {
        long admin = adminId();
        mvc.perform(patch("/api/admin/users/{id}/role", admin).session(sessionFor(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"CLIENT\"}"))
                .andExpect(status().isConflict());
    }

    @Test
    void lastAdminCannotBeDemoted() {
        jdbc.update("UPDATE users SET role='CLIENT' WHERE role='ADMIN'");
        long onlyAdmin = userService.createAdminIfMissing("admin_test_only_admin", "test-password", "Only admin");
        assertThrows(IllegalStateException.class, () -> userService.changeRole(onlyAdmin, Role.CLIENT));
        assertEquals("ADMIN", jdbc.queryForObject("SELECT role FROM users WHERE id=?", String.class, onlyAdmin));
    }

    @Test
    void roleChangeIsBlockedWhileDriverHasActiveTrip() {
        long driver = createUser("active_driver", Role.DRIVER);
        long client = createUser("active_client", Role.CLIENT);
        jdbc.update("INSERT INTO orders (client_id,driver_id,type,status,from_lat,from_lon,to_lat,to_lon) "
                        + "VALUES (?,?,'PASSENGER','IN_PROGRESS',42.0,74.0,42.1,74.1)", client, driver);
        assertThrows(IllegalStateException.class, () -> userService.changeRole(driver, Role.CLIENT));
        assertEquals("DRIVER", jdbc.queryForObject("SELECT role FROM users WHERE id=?", String.class, driver));
    }

    @Test
    void adminRoleChangeIsBlockedWhileAdminHasActiveOrder() {
        long admin = adminId();
        long client = createUser("admin_order_client", Role.CLIENT);
        jdbc.update("INSERT INTO orders (client_id,type,status,from_lat,from_lon,to_lat,to_lon) "
                        + "VALUES (?,'PASSENGER','SEARCHING',42.0,74.0,42.1,74.1)", admin);
        assertThrows(IllegalStateException.class, () -> userService.changeRole(admin, Role.CLIENT));
    }
}

package com.apg.promociones.apg_api.controller;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * APG-83: real PostgreSQL concurrency and regression integration tests for {@code POST /api/promociones}.
 */
@SpringBootTest(properties = "app.promotion-lifecycle.scheduling-enabled=false")
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Testcontainers
class PromotionPublicationConcurrencyIntegrationTest {

    private static final int CONCURRENT_BURST = 8;
    private static final String DUPLICATE_MESSAGE =
            "Ya existe una promoción activa con ese nombre para este restaurante.";

    @Container
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17.11-alpine")
            .withInitScript("sql/apg42-schema.sql");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DataSource dataSource;

    private record Actor(int userId, String email, String token) {
    }

    private record Outcome(int status, String body) {
    }

    @Test
    void twoSimultaneousIdenticalPublicationsProduceExactlyOneRowAndOne409() throws Exception {
        Actor owner = registerAndLogin("two-race-owner");
        int restaurantId = createRestaurant(owner.token(), "Race Grill");

        for (int round = 1; round <= 5; round++) {
            String promoName = "Two Thread Race Round " + round + " " + UUID.randomUUID();
            String payload = promotionPayload(restaurantId, promoName);

            List<Outcome> outcomes = fireParallelPosts(
                    List.of(owner.token(), owner.token()),
                    List.of(payload, payload));

            assertEquals(1, countStatus(outcomes, 201),
                    "Round " + round + " expected 1x 201: " + describe(outcomes));
            assertEquals(1, countStatus(outcomes, 409),
                    "Round " + round + " expected 1x 409: " + describe(outcomes));

            Outcome conflict = outcomes.stream().filter(o -> o.status() == 409).findFirst().orElseThrow();
            assertEquals(DUPLICATE_MESSAGE, JsonPath.read(conflict.body(), "$.message"));
            assertEquals(1, activeCountByName(restaurantId, promoName),
                    "Round " + round + " persisted duplicate rows for " + promoName);
        }
        assertEquals(5, totalDiscountsForRestaurant(restaurantId));
    }

    @Test
    void burstOfConcurrentDuplicatePublicationsByOwnerAndStaffSerializesToOneRow() throws Exception {
        Actor owner = registerAndLogin("burst-owner");
        Actor staff = registerAndLogin("burst-staff");
        int restaurantId = createRestaurant(owner.token(), "Burst Bistro");
        linkStaff(owner.token(), restaurantId, staff.email());

        String canonicalName = "Burst Taco Deal " + UUID.randomUUID();
        List<String> tokens = new ArrayList<>();
        List<String> payloads = new ArrayList<>();
        List<String> nameVariants = List.of(
                canonicalName,
                canonicalName.toLowerCase(),
                canonicalName.toUpperCase(),
                "  " + canonicalName + "  ",
                " " + canonicalName.toLowerCase() + " ",
                canonicalName,
                "  " + canonicalName.toUpperCase(),
                canonicalName + "  "
        );
        for (int i = 0; i < CONCURRENT_BURST; i++) {
            tokens.add(i % 2 == 0 ? owner.token() : staff.token());
            payloads.add(promotionPayload(restaurantId, nameVariants.get(i)));
        }

        List<Outcome> outcomes = fireParallelPosts(tokens, payloads);

        assertEquals(1, countStatus(outcomes, 201), describe(outcomes));
        assertEquals(CONCURRENT_BURST - 1, countStatus(outcomes, 409), describe(outcomes));
        outcomes.stream().filter(o -> o.status() == 409).forEach(o ->
                assertEquals(DUPLICATE_MESSAGE, JsonPath.read(o.body(), "$.message")));
        Outcome created = outcomes.stream().filter(o -> o.status() == 201).findFirst().orElseThrow();
        String createdName = JsonPath.read(created.body(), "$.name");
        assertEquals(canonicalName.toUpperCase(), createdName.toUpperCase());
        assertEquals(createdName.trim(), createdName, "Persisted promotion name must be trimmed");
        assertEquals(1, activeCountByName(restaurantId, canonicalName));
        assertEquals(1, totalDiscountsForRestaurant(restaurantId));
    }

    @Test
    void validSingleDistinctFinishedAndDifferentRestaurantPublicationsSucceedWhileSequentialDuplicateReturns409()
            throws Exception {
        Actor ownerA = registerAndLogin("reg-owner-a");
        Actor ownerB = registerAndLogin("reg-owner-b");
        int restaurantAId = createRestaurant(ownerA.token(), "Resto Alpha");
        int restaurantBId = createRestaurant(ownerB.token(), "Resto Beta");

        String sharedName = "Happy Hour " + UUID.randomUUID();

        // 1. Valid creation succeeds (201)
        int createdPromoId = createPromotion(ownerA.token(), restaurantAId, sharedName);
        assertEquals(1, activeCountByName(restaurantAId, sharedName));

        // 2. Sequential duplicate under existing rule (trimmed + case-insensitive) fails with 409
        mvc.perform(post("/api/promociones")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(promotionPayload(restaurantAId, "  " + sharedName.toUpperCase() + "  ")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.message").value(DUPLICATE_MESSAGE));
        assertEquals(1, activeCountByName(restaurantAId, sharedName));

        // 3. Distinct promotion name on the same restaurant succeeds (201)
        String distinctName = "Weekend Brunch " + UUID.randomUUID();
        createPromotion(ownerA.token(), restaurantAId, distinctName);
        assertEquals(1, activeCountByName(restaurantAId, distinctName));

        // 4. Same promotion name on a different restaurant succeeds (201)
        createPromotion(ownerB.token(), restaurantBId, sharedName);
        assertEquals(1, activeCountByName(restaurantBId, sharedName));

        // 5. Same name on the same restaurant succeeds once the prior promotion is Finished
        jdbc.update("UPDATE discounts SET discount_status = CAST('Finished' AS discount_status_enum) WHERE discount_id = ?",
                createdPromoId);
        int recreatedPromoId = createPromotion(ownerA.token(), restaurantAId, sharedName);
        assertEquals(1, activeCountByName(restaurantAId, sharedName));
        assertTrue(recreatedPromoId > createdPromoId);
    }

    @Test
    void lockingOneRestaurantDoesNotBlockPublicationOnDifferentRestaurant() throws Exception {
        Actor ownerA = registerAndLogin("lock-owner-a");
        Actor ownerB = registerAndLogin("lock-owner-b");
        int restaurantAId = createRestaurant(ownerA.token(), "Locked Resto A");
        int restaurantBId = createRestaurant(ownerB.token(), "Independent Resto B");

        String promoBName = "Unblocked Resto B Promo " + UUID.randomUUID();

        try (Connection lockHolder = dataSource.getConnection()) {
            lockHolder.setAutoCommit(false);
            try (PreparedStatement stmt = lockHolder.prepareStatement(
                    "SELECT restaurant_id FROM restaurants WHERE restaurant_id = ? FOR UPDATE")) {
                stmt.setInt(1, restaurantAId);
                assertTrue(stmt.executeQuery().next(), "Restaurant A row must exist to hold lock");

                // While Restaurant A row is exclusively locked, Restaurant B publication must proceed without blocking
                try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
                    Future<Outcome> future = executor.submit(() -> {
                        MockHttpServletResponse response = mvc.perform(post("/api/promociones")
                                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerB.token())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(promotionPayload(restaurantBId, promoBName)))
                                .andReturn().getResponse();
                        return new Outcome(response.getStatus(),
                                response.getContentAsString(StandardCharsets.UTF_8));
                    });

                    Outcome outcome = future.get(5, TimeUnit.SECONDS);
                    assertEquals(201, outcome.status(), outcome.body());
                    assertEquals(1, activeCountByName(restaurantBId, promoBName));
                }
            } finally {
                lockHolder.rollback();
            }
        }
    }

    @Test
    void authorizationChecksRemainIntactOnPublication() throws Exception {
        Actor ownerA = registerAndLogin("auth-owner-a");
        Actor ownerB = registerAndLogin("auth-owner-b");
        Actor staffA = registerAndLogin("auth-staff-a");
        Actor outsider = registerAndLogin("auth-outsider");

        int restaurantAId = createRestaurant(ownerA.token(), "Auth Resto A");
        linkStaff(ownerA.token(), restaurantAId, staffA.email());

        String blockedByOwnerB = "Blocked OwnerB " + UUID.randomUUID();
        String blockedByOutsider = "Blocked Outsider " + UUID.randomUUID();
        String staffPromo = "Allowed Staff Promo " + UUID.randomUUID();

        mvc.perform(post("/api/promociones")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(promotionPayload(restaurantAId, "Unauthenticated")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        for (String[] pair : List.of(
                new String[]{ownerB.token(), blockedByOwnerB},
                new String[]{outsider.token(), blockedByOutsider})) {
            mvc.perform(post("/api/promociones")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + pair[0])
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(promotionPayload(restaurantAId, pair[1])))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.status").value(403));
        }

        createPromotion(staffA.token(), restaurantAId, staffPromo);
        assertEquals(1, activeCountByName(restaurantAId, staffPromo));
        assertEquals(0, activeCountByName(restaurantAId, blockedByOwnerB));
        assertEquals(0, activeCountByName(restaurantAId, blockedByOutsider));
    }

    // ---------------------------------------------------------------- helpers

    private Actor registerAndLogin(String prefix) throws Exception {
        String email = prefix + "-" + UUID.randomUUID() + "@example.test";
        String password = "SecureP@ss123!";

        MvcResult reg = mvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "firstName": "QA",
                                  "lastName": "Tester",
                                  "birthday": "1997-04-12",
                                  "email": "%s",
                                  "password": "%s"
                                }
                                """.formatted(email, password)))
                .andExpect(status().isCreated())
                .andReturn();
        int userId = JsonPath.read(reg.getResponse().getContentAsString(), "$.id");

        MvcResult login = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String token = JsonPath.read(login.getResponse().getContentAsString(), "$.token");
        return new Actor(userId, email, token);
    }

    private int createRestaurant(String ownerToken, String name) throws Exception {
        MvcResult res = mvc.perform(post("/api/restaurantes")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"%s","fullAddress":"Calle QA #10-20"}
                                """.formatted(name)))
                .andExpect(status().isCreated())
                .andReturn();
        return JsonPath.read(res.getResponse().getContentAsString(), "$.restaurantId");
    }

    private void linkStaff(String ownerToken, int restaurantId, String staffEmail) throws Exception {
        mvc.perform(post("/api/restaurants/" + restaurantId + "/staff")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + staffEmail + "\"}"))
                .andExpect(status().isCreated());
    }

    private int createPromotion(String token, int restaurantId, String name) throws Exception {
        MvcResult res = mvc.perform(post("/api/promociones")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(promotionPayload(restaurantId, name)))
                .andExpect(status().isCreated())
                .andReturn();
        return JsonPath.read(res.getResponse().getContentAsString(), "$.discountId");
    }

    private static String promotionPayload(int restaurantId, String name) {
        return """
                {
                  "restaurantId": %d,
                  "name": "%s",
                  "applicableProducts": "Platos seleccionados",
                  "type": "PERCENTAGE",
                  "amount": 20.00,
                  "startTimestamp": "%s",
                  "endTimestamp": "%s",
                  "maxUses": 50
                }
                """.formatted(
                restaurantId,
                name,
                LocalDateTime.now().minusHours(1),
                LocalDateTime.now().plusDays(7));
    }

    private List<Outcome> fireParallelPosts(List<String> tokens, List<String> payloads) throws Exception {
        CountDownLatch ready = new CountDownLatch(payloads.size());
        CountDownLatch go = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newFixedThreadPool(payloads.size())) {
            List<Future<Outcome>> futures = new ArrayList<>();
            for (int i = 0; i < payloads.size(); i++) {
                final String token = tokens.get(i);
                final String payload = payloads.get(i);
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    go.await();
                    MockHttpServletResponse response = mvc.perform(post("/api/promociones")
                                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(payload))
                            .andReturn().getResponse();
                    return new Outcome(response.getStatus(),
                            response.getContentAsString(StandardCharsets.UTF_8));
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS), "all request threads should be ready");
            go.countDown();
            List<Outcome> outcomes = new ArrayList<>();
            for (Future<Outcome> future : futures) {
                outcomes.add(future.get(60, TimeUnit.SECONDS));
            }
            return outcomes;
        }
    }

    private int activeCountByName(int restaurantId, String name) {
        return jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM discounts
                WHERE discount_restaurant_id = ?
                  AND UPPER(discount_name) = UPPER(?)
                  AND discount_status = CAST('Active' AS discount_status_enum)
                """, Integer.class, restaurantId, name.trim());
    }

    private int totalDiscountsForRestaurant(int restaurantId) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM discounts WHERE discount_restaurant_id = ?",
                Integer.class,
                restaurantId);
    }

    private static long countStatus(List<Outcome> outcomes, int status) {
        return outcomes.stream().filter(o -> o.status() == status).count();
    }

    private static String describe(List<Outcome> outcomes) {
        return outcomes.stream().map(o -> o.status() + " " + o.body()).toList().toString();
    }
}

package com.apg.promociones.apg_api.controller;

import com.apg.promociones.apg_api.service.PromotionLifecycleService;
import com.apg.promociones.apg_api.service.PromotionMetricsService;
import com.jayway.jsonpath.JsonPath;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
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

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * APG-70 QA Suite (RF-05, RNF-02, MET-01 to MET-03):
 * Validates end-to-end promotion metrics accuracy, historical USED retention,
 * invariance under rejected operations, strict owner-only authorization,
 * and complete PII anonymization against a real PostgreSQL 17 container.
 */
@SpringBootTest(properties = {
        "app.simulated-auth.enabled=true",
        "app.simulated-auth.token=qa-apg70-fallback",
        "app.promotion-lifecycle.scheduling-enabled=false"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Testcontainers
class PromotionMetricsQaIntegrationTest {

    private static final Set<String> ALLOWED_METRIC_FIELDS = Set.of(
            "promotionId", "promotionName", "restaurantId",
            "viewCount", "totalClaimed", "totalRedeemed"
    );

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
    private PromotionMetricsService promotionMetricsService;

    @Autowired
    private PromotionLifecycleService promotionLifecycleService;

    @Value("${jwt.secret}")
    private String jwtSecret;

    private record Actor(int userId, String firstName, String lastName, String email, String token) {
    }

    private record ClaimedCoupon(int couponId, String couponHash) {
    }

    private record Outcome(int status, String body) {
    }

    @Test
    void accuracyOfViewsClaimsRedemptionsAndUsedHistoricalRetention() throws Exception {
        Actor ownerA = registerAndLogin("acc-ownera", "Laura", "Restrepo");
        Actor customer1 = registerAndLogin("acc-cust1", "Mateo", "Cardenas");
        Actor customer2 = registerAndLogin("acc-cust2", "Valeria", "Giraldo");

        int restaurantAId = createRestaurant(ownerA.token(), "Bistro Exactitud");
        String promoName = "Combo Exacto 25%";
        int promoId = createPromotion(ownerA.token(), restaurantAId, promoName, 5, 2);
        int suspendedPromoId = insertPromoWithWindow(restaurantAId, "Promo Suspendida", "Suspended", "-1 day", "+5 days", 10);

        // 1. Baseline: 0 views, 0 claimed, 0 redeemed
        assertMetricsAndSqlMatch(ownerA.token(), promoId, promoName, restaurantAId, 0, 0L, 0L);

        // 2. Reading active catalog and querying metrics repeatedly must NOT increment viewCount
        mvc.perform(get("/api/promociones/activas")).andExpect(status().isOk());
        for (int i = 0; i < 3; i++) {
            assertMetricsAndSqlMatch(ownerA.token(), promoId, promoName, restaurantAId, 0, 0L, 0L);
        }

        // 3. Record views sequentially + 8 concurrent increments
        promotionMetricsService.recordView(promoId);
        promotionMetricsService.recordView(promoId);
        runConcurrentViews(promoId, 8);
        assertMetricsAndSqlMatch(ownerA.token(), promoId, promoName, restaurantAId, 10, 0L, 0L);

        // 4. Customer1 and Customer2 claim coupons -> totalClaimed = 2, totalRedeemed = 0
        ClaimedCoupon coupon1 = claimCoupon(customer1.token(), promoId);
        assertMetricsAndSqlMatch(ownerA.token(), promoId, promoName, restaurantAId, 10, 1L, 0L);

        ClaimedCoupon coupon2 = claimCoupon(customer2.token(), promoId);
        assertMetricsAndSqlMatch(ownerA.token(), promoId, promoName, restaurantAId, 10, 2L, 0L);

        // 5. Redeem coupon1 -> USED coupon MUST still count as historical claimed (2) AND redeemed (1)
        redeemSuccess(ownerA.token(), coupon1.couponHash());
        assertMetricsAndSqlMatch(ownerA.token(), promoId, promoName, restaurantAId, 10, 2L, 1L);

        // 6. Customer1 re-claims (allowed after previous USED coupon) -> totalClaimed = 3, totalRedeemed = 1
        ClaimedCoupon coupon3 = claimCoupon(customer1.token(), promoId);
        assertMetricsAndSqlMatch(ownerA.token(), promoId, promoName, restaurantAId, 10, 3L, 1L);

        // 7. Redeem coupon3 -> totalClaimed = 3, totalRedeemed = 2 (coupon2 remains UNUSED)
        redeemSuccess(ownerA.token(), coupon3.couponHash());
        assertMetricsAndSqlMatch(ownerA.token(), promoId, promoName, restaurantAId, 10, 3L, 2L);

        // 8. Transition promotion to Finished via expiration and verify historical metrics remain 200 OK & exact
        jdbc.update("UPDATE discounts SET discount_end_timestamp = CURRENT_TIMESTAMP - INTERVAL '1 minute' "
                + "WHERE discount_id = ?", promoId);
        promotionLifecycleService.closeExpiredAndExhaustedPromotions();
        assertEquals("Finished", promotionStatus(promoId));
        assertMetricsAndSqlMatch(ownerA.token(), promoId, promoName, restaurantAId, 10, 3L, 2L);

        // 9. Suspended promotion also returns 200 OK with exact counts
        promotionMetricsService.recordView(suspendedPromoId);
        assertMetricsAndSqlMatch(ownerA.token(), suspendedPromoId, null, restaurantAId, 1, 0L, 0L);
        assertEquals("UNUSED", couponStatus(coupon2.couponId()));
    }

    @Test
    void rejectedOperationsNeverIncrementClaimsRedemptionsOrViews() throws Exception {
        Actor ownerA = registerAndLogin("rej-ownera", "Andres", "Mejia");
        Actor ownerB = registerAndLogin("rej-ownerb", "Sofia", "Pineda");
        Actor staffA = registerAndLogin("rej-staffa", "Camila", "Osorio");
        Actor customer1 = registerAndLogin("rej-cust1", "Julian", "Velez");
        Actor customer2 = registerAndLogin("rej-cust2", "Paula", "Rincon");
        Actor outsider = registerAndLogin("rej-outsider", "Diego", "Salazar");

        int restaurantAId = createRestaurant(ownerA.token(), "Restaurante Invarianza");
        createRestaurant(ownerB.token(), "Restaurante B");
        linkStaff(ownerA.token(), restaurantAId, staffA.email());

        int promoId = createPromotion(ownerA.token(), restaurantAId, "Promo Cupo 2", 2, 1);
        int suspendedPromoId = insertPromoWithWindow(restaurantAId, "Promo Suspendida Rej", "Suspended", "-1 day", "+3 days", 5);
        int futurePromoId = insertPromoWithWindow(restaurantAId, "Promo Futura Rej", "Active", "+2 days", "+5 days", 5);
        int expiredPromoId = insertPromoWithWindow(restaurantAId, "Promo Expirada Rej", "Active", "-3 days", "-1 hour", 5);

        promotionMetricsService.recordView(promoId);
        promotionMetricsService.recordView(promoId);
        promotionMetricsService.recordView(promoId);

        ClaimedCoupon c1Unused = claimCoupon(customer1.token(), promoId);
        assertMetricsAndSqlMatch(ownerA.token(), promoId, "Promo Cupo 2", restaurantAId, 3, 1L, 0L);

        // --- Rejected claims must NOT increment totalClaimed or viewCount ---
        // Duplicate UNUSED (409)
        mvc.perform(post("/api/coupons")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer1.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"promotionId\":" + promoId + "}"))
                .andExpect(status().isConflict());
        // The JWT supplies the customer identity. A body userId is invalid (400).
        mvc.perform(post("/api/coupons")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer2.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":" + customer1.userId() + ",\"promotionId\":" + promoId + "}"))
                .andExpect(status().isBadRequest());
        // Missing / invalid token (401)
        mvc.perform(post("/api/coupons")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"promotionId\":" + promoId + "}"))
                .andExpect(status().isUnauthorized());
        // Suspended / Future / Expired (409)
        for (int badPromo : List.of(suspendedPromoId, futurePromoId, expiredPromoId)) {
            mvc.perform(post("/api/coupons")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer2.token())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"promotionId\":" + badPromo + "}"))
                    .andExpect(status().isConflict());
            assertMetricsAndSqlMatch(ownerA.token(), badPromo, null, restaurantAId, 0, 0L, 0L);
        }
        assertMetricsAndSqlMatch(ownerA.token(), promoId, "Promo Cupo 2", restaurantAId, 3, 1L, 0L);

        // --- Rejected redemptions BEFORE any valid redemption must leave totalRedeemed = 0 ---
        // Missing / invalid token (401)
        mvc.perform(post("/api/canjes")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"couponHash\":\"" + c1Unused.couponHash() + "\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/canjes")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer invalid.jwt.token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"couponHash\":\"" + c1Unused.couponHash() + "\"}"))
                .andExpect(status().isUnauthorized());
        // Customer self-redemption (403), OwnerB (403), Outsider (403)
        for (String unauthorizedActorToken : List.of(customer1.token(), ownerB.token(), outsider.token())) {
            mvc.perform(post("/api/canjes")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + unauthorizedActorToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"couponHash\":\"" + c1Unused.couponHash() + "\"}"))
                    .andExpect(status().isForbidden());
        }
        // Revoked staff (403)
        mvc.perform(delete("/api/restaurants/" + restaurantAId + "/staff/" + staffA.userId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerA.token()))
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/canjes")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + staffA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"couponHash\":\"" + c1Unused.couponHash() + "\"}"))
                .andExpect(status().isForbidden());
        // Unknown / uppercase hash (404) and blank hash (400)
        mvc.perform(post("/api/canjes")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"couponHash\":\"" + c1Unused.couponHash().toUpperCase(Locale.ROOT) + "\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/canjes")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"couponHash\":\"00000000-0000-4000-8000-000000000000\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/canjes")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"couponHash\":\"   \"}"))
                .andExpect(status().isBadRequest());

        assertEquals("UNUSED", couponStatus(c1Unused.couponId()));
        assertMetricsAndSqlMatch(ownerA.token(), promoId, "Promo Cupo 2", restaurantAId, 3, 1L, 0L);

        // --- Concurrent double-redemption race on c1Unused (6 parallel attempts -> 1x 201, 5x 409) ---
        List<Outcome> race = fireParallelPosts(
                "/api/canjes",
                ownerA.token(),
                java.util.Collections.nCopies(6, "{\"couponHash\":\"" + c1Unused.couponHash() + "\"}"));
        assertEquals(1L, race.stream().filter(o -> o.status() == 201).count());
        assertEquals(5L, race.stream().filter(o -> o.status() == 409).count());
        assertMetricsAndSqlMatch(ownerA.token(), promoId, "Promo Cupo 2", restaurantAId, 3, 1L, 1L);

        // --- Sequential already-USED rejection (409 RN-01) ---
        mvc.perform(post("/api/canjes")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"couponHash\":\"" + c1Unused.couponHash() + "\"}"))
                .andExpect(status().isConflict());
        assertMetricsAndSqlMatch(ownerA.token(), promoId, "Promo Cupo 2", restaurantAId, 3, 1L, 1L);

        // --- Per-user limit (maxUseAmountPerUser=1): customer1 claims 2nd coupon -> redemption rejected (409 RN-04) ---
        ClaimedCoupon c1Second = claimCoupon(customer1.token(), promoId);
        mvc.perform(post("/api/canjes")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"couponHash\":\"" + c1Second.couponHash() + "\"}"))
                .andExpect(status().isConflict());
        assertEquals("UNUSED", couponStatus(c1Second.couponId()));
        assertMetricsAndSqlMatch(ownerA.token(), promoId, "Promo Cupo 2", restaurantAId, 3, 2L, 1L);

        // --- Global maxUses=2 exhaustion + rejected 3rd redemption (409 RN-02/RN-05) ---
        ClaimedCoupon c2Unused = claimCoupon(customer2.token(), promoId);
        redeemSuccess(ownerA.token(), c2Unused.couponHash());
        assertMetricsAndSqlMatch(ownerA.token(), promoId, "Promo Cupo 2", restaurantAId, 3, 3L, 2L);

        // Rejected claim after global quota exhaustion (409) and rejected redemption on c1Second (409)
        mvc.perform(post("/api/coupons")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + outsider.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"promotionId\":" + promoId + "}"))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/canjes")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"couponHash\":\"" + c1Second.couponHash() + "\"}"))
                .andExpect(status().isConflict());

        assertMetricsAndSqlMatch(ownerA.token(), promoId, "Promo Cupo 2", restaurantAId, 3, 3L, 2L);
    }

    @Test
    void ownerOnlyAuthorizationMatrixCovers200_400_401_403_404AndAntiSpoofing() throws Exception {
        Actor ownerA = registerAndLogin("auth-ownera", "Natalia", "Duque");
        Actor staffA = registerAndLogin("auth-staffa", "Mateo", "staffA");
        Actor ownerB = registerAndLogin("auth-ownerb", "Esteban", "Quintero");
        Actor customer1 = registerAndLogin("auth-cust1", "Lucia", "Arango");
        Actor outsider = registerAndLogin("auth-outsider", "Tomas", "Nieto");

        int restaurantAId = createRestaurant(ownerA.token(), "Restaurante Propietario A");
        int restaurantBId = createRestaurant(ownerB.token(), "Restaurante Propietario B");
        linkStaff(ownerA.token(), restaurantAId, staffA.email());

        int promoAId = createPromotion(ownerA.token(), restaurantAId, "Promo A Privada", 10, 2);
        int promoBId = createPromotion(ownerB.token(), restaurantBId, "Promo B Privada", 10, 2);

        promotionMetricsService.recordView(promoAId);
        ClaimedCoupon claimed = claimCoupon(customer1.token(), promoAId);
        redeemSuccess(ownerA.token(), claimed.couponHash());

        // 200 OK for OwnerA on PromoA and OwnerB on PromoB (isolation per owner)
        mvc.perform(get("/api/promociones/" + promoAId + "/metrics")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerA.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.promotionId").value(promoAId))
                .andExpect(jsonPath("$.restaurantId").value(restaurantAId))
                .andExpect(jsonPath("$.viewCount").value(1))
                .andExpect(jsonPath("$.totalClaimed").value(1))
                .andExpect(jsonPath("$.totalRedeemed").value(1));

        mvc.perform(get("/api/promociones/" + promoBId + "/metrics")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerB.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.promotionId").value(promoBId))
                .andExpect(jsonPath("$.restaurantId").value(restaurantBId))
                .andExpect(jsonPath("$.viewCount").value(0))
                .andExpect(jsonPath("$.totalClaimed").value(0))
                .andExpect(jsonPath("$.totalRedeemed").value(0));

        // 401 Unauthorized: missing header, tampered JWT, expired JWT, fallback without X-User-Id, X-User-Id without Bearer
        mvc.perform(get("/api/promociones/" + promoAId + "/metrics"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        String tampered = ownerA.token().substring(0, ownerA.token().length() - 5) + "XXXXX";
        mvc.perform(get("/api/promociones/" + promoAId + "/metrics")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tampered))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        mvc.perform(get("/api/promociones/" + promoAId + "/metrics")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + expiredTokenFor(ownerA)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        mvc.perform(get("/api/promociones/" + promoAId + "/metrics")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer qa-apg70-fallback"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        mvc.perform(get("/api/promociones/" + promoAId + "/metrics")
                        .header("X-User-Id", String.valueOf(ownerA.userId())))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        // 403 Forbidden: Customer1, OwnerB, linked StaffA (RF-05 is owner-only), Outsider
        for (Actor forbiddenActor : List.of(customer1, ownerB, staffA, outsider)) {
            mvc.perform(get("/api/promociones/" + promoAId + "/metrics")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + forbiddenActor.token()))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.status").value(403))
                    .andExpect(jsonPath("$.message")
                            .value("You do not have permission to view metrics for this promotion."));
        }

        // 403 Anti-spoofing: OwnerB JWT + spoofed X-User-Id of OwnerA must still evaluate as OwnerB -> 403
        mvc.perform(get("/api/promociones/" + promoAId + "/metrics")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerB.token())
                        .header("X-User-Id", String.valueOf(ownerA.userId())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));

        // 404 Not Found: non-existent promotion with valid JWT
        mvc.perform(get("/api/promociones/999999/metrics")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerA.token()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.message").value("Promotion not found."));

        // 400 Bad Request: non-positive IDs (0, -5) and non-numeric ID (abc)
        mvc.perform(get("/api/promociones/0/metrics")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerA.token()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("The discountId must be a positive integer."));

        mvc.perform(get("/api/promociones/-5/metrics")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerA.token()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("The discountId must be a positive integer."));

        mvc.perform(get("/api/promociones/abc/metrics")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerA.token()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value(containsString("discountId")));

        // Verify none of the requests above incremented viewCount
        assertEquals(1, sqlViewCount(promoAId));
    }

    @Test
    void anonymizationAndZeroPiiAcrossAllMetricsResponses() throws Exception {
        Actor ownerA = registerAndLogin("pii-ownera", "OwnerPiiToken", "OwnerSecretSurname");
        Actor customer1 = registerAndLogin("pii-cust1", "PiiUniqueFirstAlpha", "PiiUniqueLastAlpha");
        Actor customer2 = registerAndLogin("pii-cust2", "PiiUniqueFirstBeta", "PiiUniqueLastBeta");

        int restaurantAId = createRestaurant(ownerA.token(), "Restaurante Anonimo");
        int promoId = createPromotion(ownerA.token(), restaurantAId, "Promo Anonima RNF02", 10, 2);

        ClaimedCoupon c1 = claimCoupon(customer1.token(), promoId);
        ClaimedCoupon c2 = claimCoupon(customer2.token(), promoId);
        redeemSuccess(ownerA.token(), c1.couponHash());

        MvcResult okResult = mvc.perform(get("/api/promociones/" + promoId + "/metrics")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerA.token()))
                .andExpect(status().isOk())
                .andReturn();
        String okBody = okResult.getResponse().getContentAsString(StandardCharsets.UTF_8);

        // Strict field whitelist check: ONLY the 6 aggregate fields are returned
        Map<String, Object> payload = JsonPath.read(okBody, "$");
        assertEquals(ALLOWED_METRIC_FIELDS, payload.keySet(),
                "Metrics payload must contain exclusively the 6 aggregate fields without PII: " + okBody);

        // Verify zero PII values or field names appear in the raw 200 JSON
        String lowerOk = okBody.toLowerCase(Locale.ROOT);
        List<String> forbiddenTokens = List.of(
                customer1.firstName().toLowerCase(Locale.ROOT),
                customer1.lastName().toLowerCase(Locale.ROOT),
                customer1.email().toLowerCase(Locale.ROOT),
                customer2.firstName().toLowerCase(Locale.ROOT),
                customer2.lastName().toLowerCase(Locale.ROOT),
                customer2.email().toLowerCase(Locale.ROOT),
                ownerA.firstName().toLowerCase(Locale.ROOT),
                ownerA.lastName().toLowerCase(Locale.ROOT),
                ownerA.email().toLowerCase(Locale.ROOT),
                c1.couponHash().toLowerCase(Locale.ROOT),
                c2.couponHash().toLowerCase(Locale.ROOT),
                "1997-04-12",
                "securep@ss123!",
                "\"email\"",
                "\"firstname\"",
                "\"lastname\"",
                "\"birthday\"",
                "\"password\"",
                "\"userid\"",
                "\"couponid\"",
                "\"couponhash\"",
                "\"users\"",
                "\"coupons\"",
                "\"owner"
        );
        for (String token : forbiddenTokens) {
            assertFalse(lowerOk.contains(token),
                    "200 metrics response leaked forbidden PII/detail token '" + token + "': " + okBody);
        }

        // Verify error responses (400, 401, 403, 404) also contain zero PII
        List<String> errorBodies = List.of(
                mvc.perform(get("/api/promociones/0/metrics")
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerA.token()))
                        .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8),
                mvc.perform(get("/api/promociones/" + promoId + "/metrics"))
                        .andExpect(status().isUnauthorized()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8),
                mvc.perform(get("/api/promociones/" + promoId + "/metrics")
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer1.token()))
                        .andExpect(status().isForbidden()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8),
                mvc.perform(get("/api/promociones/999999/metrics")
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerA.token()))
                        .andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8)
        );
        for (String errBody : errorBodies) {
            String lowerErr = errBody.toLowerCase(Locale.ROOT);
            assertFalse(lowerErr.contains(customer1.email().toLowerCase(Locale.ROOT)));
            assertFalse(lowerErr.contains(ownerA.email().toLowerCase(Locale.ROOT)));
            assertFalse(lowerErr.contains("piiuniquefirstalpha"));
            assertFalse(lowerErr.contains("ownerpiitoken"));
        }
    }

    // ---------------------------------------------------------------- helpers

    private void assertMetricsAndSqlMatch(
            String ownerToken,
            int promoId,
            String expectedName,
            int expectedRestaurantId,
            int expectedViews,
            long expectedClaimed,
            long expectedRedeemed) throws Exception {

        var resultActions = mvc.perform(get("/api/promociones/" + promoId + "/metrics")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(6))
                .andExpect(jsonPath("$.promotionId").value(promoId))
                .andExpect(jsonPath("$.restaurantId").value(expectedRestaurantId))
                .andExpect(jsonPath("$.viewCount").value(expectedViews))
                .andExpect(jsonPath("$.totalClaimed").value(expectedClaimed))
                .andExpect(jsonPath("$.totalRedeemed").value(expectedRedeemed));

        if (expectedName != null) {
            resultActions.andExpect(jsonPath("$.promotionName").value(expectedName));
        }

        assertEquals(expectedViews, sqlViewCount(promoId));
        assertEquals(expectedClaimed, sqlTotalClaimed(promoId));
        assertEquals(expectedRedeemed, sqlTotalRedeemed(promoId));
    }

    private int sqlViewCount(int promoId) {
        return jdbc.queryForObject(
                "SELECT discount_view_amount FROM discounts WHERE discount_id = ?",
                Integer.class, promoId);
    }

    private long sqlTotalClaimed(int promoId) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM coupon WHERE discount_id = ?",
                Long.class, promoId);
    }

    private long sqlTotalRedeemed(int promoId) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM coupon WHERE discount_id = ? AND coupon_status = CAST('USED' AS coupon_status_enum)",
                Long.class, promoId);
    }

    private String promotionStatus(int discountId) {
        return jdbc.queryForObject(
                "SELECT discount_status::text FROM discounts WHERE discount_id = ?",
                String.class, discountId);
    }

    private String couponStatus(int couponId) {
        return jdbc.queryForObject(
                "SELECT coupon_status::text FROM coupon WHERE coupon_id = ?",
                String.class, couponId);
    }

    private Actor registerAndLogin(String prefix, String firstName, String lastName) throws Exception {
        String email = prefix + "-" + UUID.randomUUID() + "@example.test";
        String password = "SecureP@ss123!";
        MvcResult reg = mvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "firstName": "%s",
                                  "lastName": "%s",
                                  "birthday": "1997-04-12",
                                  "email": "%s",
                                  "password": "%s"
                                }
                                """.formatted(firstName, lastName, email, password)))
                .andExpect(status().isCreated())
                .andReturn();
        int userId = JsonPath.read(reg.getResponse().getContentAsString(), "$.id");

        MvcResult login = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String token = JsonPath.read(login.getResponse().getContentAsString(), "$.token");
        return new Actor(userId, firstName, lastName, email, token);
    }

    private int createRestaurant(String ownerToken, String name) throws Exception {
        MvcResult res = mvc.perform(post("/api/restaurantes")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"%s","fullAddress":"Calle QA #70-10"}
                                """.formatted(name)))
                .andExpect(status().isCreated())
                .andReturn();
        return JsonPath.read(res.getResponse().getContentAsString(), "$.restaurantId");
    }

    private int createPromotion(String ownerToken, int restaurantId, String name, int maxUses, int maxPerUser)
            throws Exception {
        MvcResult res = mvc.perform(post("/api/promociones")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "restaurantId": %d,
                                  "name": "%s",
                                  "applicableProducts": "Menu QA",
                                  "type": "PERCENTAGE",
                                  "amount": 25.00,
                                  "maxUses": %d,
                                  "maxUseAmountPerUser": %d
                                }
                                """.formatted(restaurantId, name, maxUses, maxPerUser)))
                .andExpect(status().isCreated())
                .andReturn();
        return JsonPath.read(res.getResponse().getContentAsString(), "$.discountId");
    }

    private int insertPromoWithWindow(
            int restaurantId, String name, String status, String startOffset, String endOffset, int maxUses) {
        return jdbc.queryForObject("""
                INSERT INTO discounts (discount_restaurant_id, discount_name, discount_status,
                    discount_applicable_products, discount_type, discount_amount,
                    discount_start_timestamp, discount_end_timestamp, discount_max_uses)
                VALUES (?, ?, CAST(? AS discount_status_enum), 'Menu QA', 'PERCENTAGE', 15,
                    CURRENT_TIMESTAMP + CAST(? AS interval),
                    CURRENT_TIMESTAMP + CAST(? AS interval), ?)
                RETURNING discount_id
                """, Integer.class, restaurantId, name + "-" + UUID.randomUUID(), status, startOffset, endOffset, maxUses);
    }

    private void linkStaff(String ownerToken, int restaurantId, String staffEmail) throws Exception {
        mvc.perform(post("/api/restaurants/" + restaurantId + "/staff")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + staffEmail + "\"}"))
                .andExpect(status().isCreated());
    }

    private ClaimedCoupon claimCoupon(String customerToken, int promotionId) throws Exception {
        MvcResult res = mvc.perform(post("/api/coupons")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"promotionId\":" + promotionId + "}"))
                .andExpect(status().isCreated())
                .andReturn();
        String json = res.getResponse().getContentAsString();
        return new ClaimedCoupon(JsonPath.read(json, "$.couponId"), JsonPath.read(json, "$.couponHash"));
    }

    private void redeemSuccess(String actorToken, String couponHash) throws Exception {
        mvc.perform(post("/api/canjes")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + actorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"couponHash\":\"" + couponHash + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("USED"));
    }

    private void runConcurrentViews(int promoId, int threads) throws Exception {
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    go.await();
                    promotionMetricsService.recordView(promoId);
                    return null;
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            go.countDown();
            for (Future<?> f : futures) {
                f.get(30, TimeUnit.SECONDS);
            }
        }
    }

    private List<Outcome> fireParallelPosts(String uri, String token, List<String> payloads) throws Exception {
        CountDownLatch ready = new CountDownLatch(payloads.size());
        CountDownLatch go = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newFixedThreadPool(payloads.size())) {
            List<Future<Outcome>> futures = new ArrayList<>();
            for (String payload : payloads) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    go.await();
                    MockHttpServletResponse response = mvc.perform(post(uri)
                                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(payload))
                            .andReturn().getResponse();
                    return new Outcome(response.getStatus(), response.getContentAsString(StandardCharsets.UTF_8));
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            go.countDown();
            List<Outcome> outcomes = new ArrayList<>();
            for (Future<Outcome> future : futures) {
                outcomes.add(future.get(60, TimeUnit.SECONDS));
            }
            return outcomes;
        }
    }

    private String expiredTokenFor(Actor actor) {
        SecretKey key = Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8));
        Date now = new Date();
        return Jwts.builder()
                .subject(String.valueOf(actor.userId()))
                .claim("email", actor.email())
                .issuedAt(new Date(now.getTime() - 120_000L))
                .expiration(new Date(now.getTime() - 60_000L))
                .signWith(key)
                .compact();
    }
}

package com.apg.promociones.apg_api.controller;

import com.apg.promociones.apg_api.dto.ActivePromotionResponse;
import com.apg.promociones.apg_api.dto.PromocionRequest;
import com.apg.promociones.apg_api.dto.PromocionResponse;
import com.apg.promociones.apg_api.dto.PromotionDetailResponse;
import com.apg.promociones.apg_api.dto.PromotionMetricsResponse;
import com.apg.promociones.apg_api.exception.BadRequestException;
import com.apg.promociones.apg_api.exception.GlobalExceptionHandler;
import com.apg.promociones.apg_api.exception.ResourceNotFoundException;
import com.apg.promociones.apg_api.exception.UnauthorizedException;
import com.apg.promociones.apg_api.service.PromocionService;
import com.apg.promociones.apg_api.service.PromotionMetricsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class PromocionControllerTest {

    private static final String VALID_FIELDS = """
            "restaurantId":1,"name":"Lunch promotion","applicableProducts":"Lunch menu",
            "type":"PERCENTAGE","amount":20
            """;

    @Mock
    private PromocionService promocionService;

    @Mock
    private PromotionMetricsService promotionMetricsService;

    @InjectMocks
    private PromocionController promocionController;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(promocionController)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void returns200WithActivePromotionsList() throws Exception {
        ActivePromotionResponse promo = ActivePromotionResponse.builder()
                .discountId(5)
                .restaurantId(1)
                .restaurantName("Savory Grill")
                .name("Lunch 20% off")
                .applicableProducts("Executive menu")
                .type("PERCENTAGE")
                .amount(new BigDecimal("20.00"))
                .status("Active")
                .maxUses(100)
                .build();

        when(promocionService.getActivePromotions()).thenReturn(List.of(promo));

        mockMvc.perform(get("/api/promociones/activas")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].discountId").value(5))
                .andExpect(jsonPath("$[0].restaurantId").value(1))
                .andExpect(jsonPath("$[0].restaurantName").value("Savory Grill"))
                .andExpect(jsonPath("$[0].name").value("Lunch 20% off"))
                .andExpect(jsonPath("$[0].type").value("PERCENTAGE"))
                .andExpect(jsonPath("$[0].status").value("Active"));

        verify(promocionService).getActivePromotions();
    }

    @Test
    void returns200WithEmptyListWhenNoActivePromotionsExist() throws Exception {
        when(promocionService.getActivePromotions()).thenReturn(List.of());

        mockMvc.perform(get("/api/promociones/activas")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());

        verify(promocionService).getActivePromotions();
    }

    @ParameterizedTest
    @MethodSource("incompleteRequests")
    void returns400ForIncompleteInput(String body) throws Exception {
        mockMvc.perform(post("/api/promociones")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        verifyNoInteractions(promocionService);
    }

    static Stream<String> incompleteRequests() {
        String validBody = "{" + VALID_FIELDS + ",\"maxUses\":1}";
        return Stream.concat(
                Stream.of(validBody.replace("\"restaurantId\":1,", ""),
                        validBody.replace("\"restaurantId\":1", "\"restaurantId\":null")),
                Stream.of("\"name\":\"Lunch promotion\"", "\"applicableProducts\":\"Lunch menu\"",
                                "\"type\":\"PERCENTAGE\"")
                        .flatMap(field -> {
                            String key = field.substring(0, field.indexOf(':') + 1);
                            return Stream.of(validBody.replace(field + ",", ""),
                                    validBody.replace(field, key + "null"),
                                    validBody.replace(field, key + "\"\""),
                                    validBody.replace(field, key + "\"   \""));
                        }));
    }

    @ParameterizedTest
    @CsvSource({"maxUses,-1", "maxUses,0", "maxUseAmountPerUser,-1", "maxUseAmountPerUser,0"})
    void returns400ForLimitsBelowOne(String field, int limit) throws Exception {
        String body = "{" + VALID_FIELDS + ",\"endTimestamp\":\"2026-10-30T13:00:00\",\""
                + field + "\":" + limit + "}";
        String message = field.equals("maxUses")
                ? "El límite de usos debe ser mayor a 0."
                : "El límite de usos por usuario debe ser mayor a 0.";

        mockMvc.perform(post("/api/promociones")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value(message));

        verifyNoInteractions(promocionService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-10-30T11:00:00", "2026-10-30T12:00:00"})
    void returns400ForEndAtOrBeforeStart(String end) throws Exception {
        String body = "{" + VALID_FIELDS + ",\"maxUses\":1,\"startTimestamp\":\"2026-10-30T12:00:00\","
                + "\"endTimestamp\":\"" + end + "\"}";

        mockMvc.perform(post("/api/promociones")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message")
                        .value("La fecha de inicio debe ser anterior a la fecha de vencimiento."));

        verifyNoInteractions(promocionService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{", "{}"})
    void returns400ForEmptyOrMalformedBody(String body) throws Exception {
        mockMvc.perform(post("/api/promociones")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(promocionService);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"maxUses\":1,\"maxUseAmountPerUser\":1",
            "\"endTimestamp\":\"2026-10-30T13:00:00\"",
            "\"startTimestamp\":\"2026-10-30T12:00:00\",\"maxUses\":1"
    })
    void returns201ForValidOptionalDateAndLimitCombinations(String bounds) throws Exception {
        when(promocionService.create(any(PromocionRequest.class)))
                .thenReturn(PromocionResponse.builder().discountId(10).status("Active").build());

        mockMvc.perform(post("/api/promociones")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{" + VALID_FIELDS + "," + bounds + "}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.discountId").value(10))
                .andExpect(jsonPath("$.status").value("Active"));

        verify(promocionService).create(any(PromocionRequest.class));
    }

    @Test
    void returns201AndPassesValidDatesAndLimitsToService() throws Exception {
        when(promocionService.create(any(PromocionRequest.class)))
                .thenReturn(PromocionResponse.builder().discountId(10).status("Active").build());
        String body = "{" + VALID_FIELDS + ",\"maxUses\":1,\"maxUseAmountPerUser\":1,"
                + "\"startTimestamp\":\"2026-10-30T12:00:00\",\"endTimestamp\":\"2026-10-30T13:00:00\"}";

        mockMvc.perform(post("/api/promociones")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated());

        ArgumentCaptor<PromocionRequest> captor = ArgumentCaptor.forClass(PromocionRequest.class);
        verify(promocionService).create(captor.capture());
        assertEquals(1, captor.getValue().getMaxUses());
        assertEquals(1, captor.getValue().getMaxUseAmountPerUser());
        assertEquals(LocalDateTime.of(2026, 10, 30, 12, 0), captor.getValue().getStartTimestamp());
        assertEquals(LocalDateTime.of(2026, 10, 30, 13, 0), captor.getValue().getEndTimestamp());
    }

    // =========================================================================
    // GET /api/promociones/{discountId} — Promotion detail (APG-80)
    // =========================================================================

    @Test
    void detailReturns200WithPromotionData() throws Exception {
        PromotionDetailResponse detail = PromotionDetailResponse.builder()
                .discountId(5).restaurantId(1).restaurantName("Savory Grill")
                .name("Lunch 20% off").type("PERCENTAGE")
                .amount(new BigDecimal("20.00")).status("Active").build();

        when(promocionService.getPromotionDetail(5)).thenReturn(detail);

        mockMvc.perform(get("/api/promociones/5").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.discountId").value(5))
                .andExpect(jsonPath("$.restaurantName").value("Savory Grill"))
                .andExpect(jsonPath("$.name").value("Lunch 20% off"))
                .andExpect(jsonPath("$.type").value("PERCENTAGE"));

        verify(promocionService).getPromotionDetail(5);
    }

    @Test
    void detailReturns404WhenPromotionDoesNotExist() throws Exception {
        when(promocionService.getPromotionDetail(999))
                .thenThrow(new ResourceNotFoundException("Promoción no encontrada."));

        mockMvc.perform(get("/api/promociones/999").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));

        verify(promocionService).getPromotionDetail(999);
    }

    @Test
    void detailDoesNotConflictWithActivasRoute() throws Exception {
        when(promocionService.getActivePromotions()).thenReturn(List.of());

        mockMvc.perform(get("/api/promociones/activas").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk());

        verify(promocionService).getActivePromotions();
        verify(promocionService, never()).getPromotionDetail(any());
    }

    @Test
    void returns200WithExactSixAggregateMetricsFields() throws Exception {
        PromotionMetricsResponse response = PromotionMetricsResponse.builder()
                .promotionId(1)
                .promotionName("Almuerzo 20% off")
                .restaurantId(5)
                .viewCount(42)
                .totalClaimed(10L)
                .totalRedeemed(3L)
                .build();
        when(promotionMetricsService.getMetricsByPromotionId(1)).thenReturn(response);

        mockMvc.perform(get("/api/promociones/1/metrics")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(6))
                .andExpect(jsonPath("$.promotionId").value(1))
                .andExpect(jsonPath("$.promotionName").value("Almuerzo 20% off"))
                .andExpect(jsonPath("$.restaurantId").value(5))
                .andExpect(jsonPath("$.viewCount").value(42))
                .andExpect(jsonPath("$.totalClaimed").value(10))
                .andExpect(jsonPath("$.totalRedeemed").value(3));

        verify(promotionMetricsService).getMetricsByPromotionId(1);
        verifyNoInteractions(promocionService);
    }

    @Test
    void returns400WhenDiscountIdIsNonNumericOrNonPositive() throws Exception {
        mockMvc.perform(get("/api/promociones/abc/metrics")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("The value of discountId is invalid."));

        verifyNoInteractions(promotionMetricsService);

        when(promotionMetricsService.getMetricsByPromotionId(0))
                .thenThrow(new BadRequestException("The discountId must be a positive integer."));

        mockMvc.perform(get("/api/promociones/0/metrics")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("The discountId must be a positive integer."));
    }

    @Test
    void maps401_403_404FromMetricsServiceThroughGlobalExceptionHandler() throws Exception {
        when(promotionMetricsService.getMetricsByPromotionId(1))
                .thenThrow(new UnauthorizedException("Could not identify the authenticated user."));
        mockMvc.perform(get("/api/promociones/1/metrics"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        when(promotionMetricsService.getMetricsByPromotionId(2))
                .thenThrow(new AccessDeniedException("You do not have permission to view metrics for this promotion."));
        mockMvc.perform(get("/api/promociones/2/metrics"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.message").value("You do not have permission to view metrics for this promotion."));

        when(promotionMetricsService.getMetricsByPromotionId(999))
                .thenThrow(new ResourceNotFoundException("Promotion not found."));
        mockMvc.perform(get("/api/promociones/999/metrics"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.message").value("Promotion not found."));
    }
}

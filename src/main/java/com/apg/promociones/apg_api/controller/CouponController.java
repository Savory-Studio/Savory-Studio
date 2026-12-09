package com.apg.promociones.apg_api.controller;

import com.apg.promociones.apg_api.config.OpenApiConfig;
import com.apg.promociones.apg_api.dto.AssociatePromotionRequest;
import com.apg.promociones.apg_api.dto.AssociatePromotionResponse;
import com.apg.promociones.apg_api.dto.ErrorResponse;
import com.apg.promociones.apg_api.dto.UserDTOs.UserCouponResponse;
import com.apg.promociones.apg_api.exception.BadRequestException;
import com.apg.promociones.apg_api.exception.UnauthorizedException;
import com.apg.promociones.apg_api.security.SecurityUtils;
import com.apg.promociones.apg_api.service.AssociatePromotionService;
import com.apg.promociones.apg_api.service.CouponQrService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping({"/api/coupons", "/api/cupones"})
@RequiredArgsConstructor
@Tag(name = "Coupons", description = "Customer coupon management endpoints (requires JWT Bearer token)")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
public class CouponController {

    private final AssociatePromotionService associatePromotionService;
    private final CouponQrService couponQrService;

    @GetMapping("/{couponHash:.*[^0-9-].*|.+-+.*}/qr")
    @Operation(
            summary = "Get coupon QR code image (PNG) by couponHash",
            description = "Generates on the fly a scannable PNG QR image encoding exclusively the persisted coupon_hash (UUID v4) "
                    + "without sequential IDs or personal data. Only the customer who owns the coupon can retrieve it."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Scannable PNG QR image encoding exclusively coupon_hash",
                    content = @Content(mediaType = MediaType.IMAGE_PNG_VALUE,
                            schema = @Schema(type = "string", format = "binary"))),
            @ApiResponse(responseCode = "400", description = "Invalid couponHash format (must be a valid UUID)",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Missing, invalid, or expired Bearer token",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "Authenticated user does not own the requested coupon",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Coupon not found",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<byte[]> getCouponQrByHash(
            @Parameter(description = "UUID hash of the coupon whose QR code is requested",
                    example = "a3f1b2c4-d5e6-7890-abcd-ef1234567890", required = true)
            @PathVariable("couponHash") String couponHash) {
        Integer authenticatedUserId = SecurityUtils.getCurrentUserId()
                .orElseThrow(() -> new UnauthorizedException("Could not identify the authenticated user."));
        byte[] qrImage = couponQrService.generateCouponQrPng(couponHash, authenticatedUserId);
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .cacheControl(CacheControl.noStore())
                .body(qrImage);
    }

    @Deprecated
    @GetMapping("/{couponId:-?\\d+}/qr")
    @Operation(
            summary = "[Legacy Alias] Get coupon QR code image (PNG) by numeric couponId",
            description = "Backward-compatible alias for GET /api/coupons/{couponHash}/qr.",
            deprecated = true
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Scannable PNG QR image encoding exclusively coupon_hash",
                    content = @Content(mediaType = MediaType.IMAGE_PNG_VALUE,
                            schema = @Schema(type = "string", format = "binary"))),
            @ApiResponse(responseCode = "400", description = "Invalid couponId parameter",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Missing, invalid, or expired Bearer token",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "Authenticated user does not own the requested coupon",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Coupon not found",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<byte[]> getCouponQr(
            @Parameter(description = "Numeric ID of the coupon whose QR code is requested", example = "15", required = true)
            @PathVariable("couponId") Integer couponId) {
        Integer authenticatedUserId = SecurityUtils.getCurrentUserId()
                .orElseThrow(() -> new UnauthorizedException("Could not identify the authenticated user."));
        byte[] qrImage = couponQrService.generateCouponQrPng(couponId, authenticatedUserId);
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .cacheControl(CacheControl.noStore())
                .body(qrImage);
    }

    @GetMapping("/usuario/{userId}")
    @ResponseStatus(HttpStatus.OK)
    @Operation(
            summary = "Get user coupons (Mis Cupones)",
            description = "Retrieves all coupons (both UNUSED and USED) associated with the specified customer profile."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "User coupons retrieved successfully",
                    content = @Content(array = @ArraySchema(schema = @Schema(implementation = UserCouponResponse.class)))),
            @ApiResponse(responseCode = "400", description = "Invalid userId parameter",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Missing, invalid, or expired Bearer token",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "Authenticated user does not match requested userId",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "User not found",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public List<UserCouponResponse> getUserCoupons(
            @Parameter(description = "ID of the customer whose coupons are requested", example = "10", required = true)
            @PathVariable("userId") Integer userId) {
        Integer authUserId = SecurityUtils.getCurrentUserId()
                .orElseThrow(() -> new UnauthorizedException(
                        "The Bearer token is missing. Send Authorization: Bearer <token>."));
        if (!authUserId.equals(userId)) {
            throw new AccessDeniedException("Acceso denegado: el usuario autenticado no coincide con el ID solicitado");
        }
        return associatePromotionService.getUserCoupons(userId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(
            summary = "Associate an active promotion with a customer",
            description = "Creates an UNUSED coupon linking the customer and the promotion after verifying that the promotion exists and is currently valid. "
                    + "The customer identity is derived exclusively from the authenticated JWT session; sending userId in the request body is rejected."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Promotion associated with the customer profile",
                    content = @Content(schema = @Schema(implementation = AssociatePromotionResponse.class))),
            @ApiResponse(responseCode = "400", description = "Missing/invalid request data or prohibited userId field in body",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Missing, invalid, or expired Bearer token",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "User or promotion does not exist",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "Promotion is not active, out of date range, or already claimed",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public AssociatePromotionResponse associatePromotion(@Valid @RequestBody AssociatePromotionRequest request) {
        Integer authUserId = SecurityUtils.getCurrentUserId()
                .orElseThrow(() -> new UnauthorizedException(
                        "The Bearer token is missing. Send Authorization: Bearer <token>."));

        if (request.isUserIdSupplied()) {
            throw new BadRequestException(
                    "El campo userId no debe enviarse en el cuerpo de la petición; el usuario se identifica mediante el token JWT.");
        }

        return associatePromotionService.associate(authUserId, request);
    }
}

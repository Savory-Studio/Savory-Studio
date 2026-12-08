package com.apg.promociones.apg_api.controller;

import com.apg.promociones.apg_api.config.OpenApiConfig;
import com.apg.promociones.apg_api.dto.ErrorResponse;
import com.apg.promociones.apg_api.dto.RestaurantStaffDTOs.RestaurantStaffDTOs.AssignStaffRequest;
import com.apg.promociones.apg_api.dto.RestaurantStaffDTOs.RestaurantStaffDTOs.StaffMemberResponse;
import com.apg.promociones.apg_api.exception.UnauthorizedException;
import com.apg.promociones.apg_api.security.SecurityUtils;
import com.apg.promociones.apg_api.service.RestaurantStaffService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequiredArgsConstructor
@Tag(name = "Restaurant Staff", description = "Endpoints para la gestión de personal de restaurantes (Solo dueños)")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
public class RestaurantStaffController {

    private final RestaurantStaffService staffService;

    // RUTAS CANÓNICAS (CONTRATO MVP)
    @PostMapping("/api/restaurantes/{restaurantId}/personal")
    @Operation(
            summary = "Vincular un empleado",
            description = "Agrega un usuario existente como empleado del restaurante usando su email. Solo permitido para el dueño del restaurante."
    )
    @ApiResponses(value = {
            @ApiResponse(responseCode = "201", description = "Empleado vinculado exitosamente",
                    content = @Content(schema = @Schema(implementation = StaffMemberResponse.class))),
            @ApiResponse(responseCode = "400", description = "Datos inválidos o intento del dueño de vincularse a sí mismo",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Token JWT ausente o inválido",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "El usuario autenticado no es el dueño del restaurante",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Restaurante o usuario no encontrado",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "El usuario ya es empleado de este restaurante",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<StaffMemberResponse> assignStaff(
            @PathVariable Integer restaurantId,
            @Valid @RequestBody AssignStaffRequest request) {

        Integer currentUserId = SecurityUtils.getCurrentUserId()
                .orElseThrow(() -> new UnauthorizedException("Usuario no autenticado"));

        StaffMemberResponse response = staffService.assignStaff(restaurantId, currentUserId, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping("/api/restaurantes/{restaurantId}/personal")
    @Operation(
            summary = "Listar empleados",
            description = "Obtiene la lista de empleados autorizados en el restaurante. Solo permitido para el dueño del restaurante."
    )
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Lista de empleados obtenida exitosamente",
                    content = @Content(array = @ArraySchema(schema = @Schema(implementation = StaffMemberResponse.class)))),
            @ApiResponse(responseCode = "400", description = "restaurantId inválido o no positivo",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Token JWT ausente o inválido",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "El usuario autenticado no es el dueño del restaurante",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Restaurante no encontrado",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<List<StaffMemberResponse>> getStaff(
            @PathVariable Integer restaurantId) {

        Integer currentUserId = SecurityUtils.getCurrentUserId()
                .orElseThrow(() -> new UnauthorizedException("Usuario no autenticado"));

        return ResponseEntity.ok(staffService.getStaffMembers(restaurantId, currentUserId));
    }

    @DeleteMapping("/api/restaurantes/{restaurantId}/personal/{userId}")
    @Operation(
            summary = "Desvincular un empleado",
            description = "Revoca el acceso de un empleado al restaurante sin eliminar su cuenta de usuario."
    )
    @ApiResponses(value = {
            @ApiResponse(responseCode = "204", description = "Empleado desvinculado exitosamente (sin cuerpo)"),
            @ApiResponse(responseCode = "400", description = "restaurantId o userId inválido o no positivo",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Token JWT ausente o inválido",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "El usuario autenticado no es el dueño del restaurante",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Restaurante no encontrado o el usuario no es empleado del restaurante",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<Void> removeStaff(
            @PathVariable Integer restaurantId,
            @PathVariable Integer userId) {

        Integer currentUserId = SecurityUtils.getCurrentUserId()
                .orElseThrow(() -> new UnauthorizedException("Usuario no autenticado"));

        staffService.removeStaff(restaurantId, currentUserId, userId);
        return ResponseEntity.noContent().build();
    }

    // ALIAS LEGACY RETROCOMPATIBLES
    @Deprecated
    @PostMapping("/api/restaurants/{restaurantId}/staff")
    @Operation(
            summary = "[Legacy Alias] Vincular un empleado",
            description = "Alias retrocompatible para POST /api/restaurantes/{restaurantId}/personal.",
            deprecated = true
    )
    public ResponseEntity<StaffMemberResponse> assignStaffLegacy(
            @PathVariable Integer restaurantId,
            @Valid @RequestBody AssignStaffRequest request) {
        return assignStaff(restaurantId, request);
    }

    @Deprecated
    @GetMapping("/api/restaurants/{restaurantId}/staff")
    @Operation(
            summary = "[Legacy Alias] Listar empleados",
            description = "Alias retrocompatible para GET /api/restaurantes/{restaurantId}/personal.",
            deprecated = true
    )
    public ResponseEntity<List<StaffMemberResponse>> getStaffLegacy(
            @PathVariable Integer restaurantId) {
        return getStaff(restaurantId);
    }

    @Deprecated
    @DeleteMapping("/api/restaurants/{restaurantId}/staff/{userId}")
    @Operation(
            summary = "[Legacy Alias] Desvincular un empleado",
            description = "Alias retrocompatible para DELETE /api/restaurantes/{restaurantId}/personal/{userId}.",
            deprecated = true
    )
    public ResponseEntity<Void> removeStaffLegacy(
            @PathVariable Integer restaurantId,
            @PathVariable Integer userId) {
        return removeStaff(restaurantId, userId);
    }
}
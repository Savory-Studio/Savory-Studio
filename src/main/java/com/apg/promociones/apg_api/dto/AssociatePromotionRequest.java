package com.apg.promociones.apg_api.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.AccessLevel;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Data
@NoArgsConstructor
@Schema(description = "Request payload to associate an active promotion with a customer profile")
public class AssociatePromotionRequest {

    @JsonIgnore
    @Setter(AccessLevel.NONE)
    private boolean userIdSupplied;

    @NotNull(message = "The promotionId field is required.")
    @Positive(message = "The promotionId must be a positive integer.")
    @Schema(description = "ID of the promotion (discount) to associate", example = "20", requiredMode = Schema.RequiredMode.REQUIRED)
    private Integer promotionId;

    public AssociatePromotionRequest(Integer promotionId) {
        this.promotionId = promotionId;
    }

    @JsonSetter(value = "userId", nulls = Nulls.SET)
    @Schema(hidden = true)
    private void recordUserIdField(Object ignored) {
        userIdSupplied = true;
    }
}

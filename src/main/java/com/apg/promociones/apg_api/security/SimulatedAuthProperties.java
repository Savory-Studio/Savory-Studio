package com.apg.promociones.apg_api.security;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "app.simulated-auth")
public class SimulatedAuthProperties {

    /**
     * When true, fallback test token and simulated identity headers are accepted in test/local profiles.
     * Disabled by default for production safety.
     */
    private boolean enabled = false;

    /**
     * Shared test token accepted as Bearer or as the password of Basic auth.
     * Replaced by JWT in the security sprint.
     */
    private String token;
}

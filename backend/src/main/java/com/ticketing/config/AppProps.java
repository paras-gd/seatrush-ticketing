package com.ticketing.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public record AppProps(
        String jwtSecret,
        long jwtTtlMinutes,
        int holdTtlSeconds,
        int maxSeatsPerHold,
        int rateLimitPerMinute,
        int rateLimitAuthPerMinute,
        int admissionBatch,
        int admissionCapacity,
        int admissionTtlSeconds,
        double paymentFailureRate,
        String stripeSecretKey,
        String allowedOrigins,
        boolean allowOrganiserSignup,
        String demoPassword,
        boolean showDemoLogins,
        boolean seedDemoData) {

    public boolean stripeEnabled() {
        return stripeSecretKey != null && !stripeSecretKey.isBlank();
    }
}

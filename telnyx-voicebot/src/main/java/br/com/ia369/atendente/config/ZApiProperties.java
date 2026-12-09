package br.com.ia369.atendente.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "zapi")
public record ZApiProperties(
        String baseUrl,
        String instance,
        String token,
        String clientToken,
        String alertPhoneNumber
) {
}

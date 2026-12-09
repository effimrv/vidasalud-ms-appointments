package com.vidasalud.appointments.catalogo;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.Objects;

/**
 * Consulta y descuenta los cupos de una prestación en ms-catalog. La llamada reenvía el token del paciente,
 * porque ms-catalog exige un JWT válido en todas sus rutas.
 */
@Component
public class CuposCatalogo {

    private final RestClient cliente;

    public CuposCatalogo(@Value("${services.catalog-url}") @NonNull String url, RestClient.Builder builder) {
        SimpleClientHttpRequestFactory fabrica = new SimpleClientHttpRequestFactory();
        fabrica.setConnectTimeout(Objects.requireNonNull(Duration.ofSeconds(3)));
        fabrica.setReadTimeout(Objects.requireNonNull(Duration.ofSeconds(5)));
        this.cliente = builder.baseUrl(Objects.requireNonNull(url)).requestFactory(fabrica).build();
    }

    /** Descuenta un cupo. 409 si no quedan cupos; 503 si ms-catalog no responde. */
    public void reservar(Long servicioId, String authorization) {
        try {
            cliente.post().uri("/api/catalog/services/{id}/reservar", servicioId)
                    .headers(h -> { if (authorization != null) h.set(HttpHeaders.AUTHORIZATION, authorization); })
                    .retrieve().toBodilessEntity();
        } catch (HttpClientErrorException.Conflict e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "No quedan cupos disponibles para esta prestación.");
        } catch (HttpClientErrorException.NotFound e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La prestación indicada no existe.");
        } catch (RestClientException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "No se pudo verificar los cupos en este momento. Inténtalo más tarde.");
        }
    }

    /**
     * Devuelve un cupo al cancelar. Si falla, la cancelación no se aplica: así el cupo nunca queda
     * perdido y el paciente puede reintentar.
     */
    public void liberar(Long servicioId, String authorization) {
        try {
            cliente.post().uri("/api/catalog/services/{id}/liberar", servicioId)
                    .headers(h -> { if (authorization != null) h.set(HttpHeaders.AUTHORIZATION, authorization); })
                    .retrieve().toBodilessEntity();
        } catch (RestClientException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "No se pudo liberar el cupo en este momento. Inténtalo más tarde.");
        }
    }
}

package com.bodeganube.serverless;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Llama a POST {GATEWAY_URL}/api/v1/webhooks/ordenes con la API key en la cabecera X-Api-Key.
 * El gateway valida la clave (filtro ApiKey) y reenvia a ms-ordenes, que crea la orden y reserva el stock.
 */
public class ClienteGatewayHttp implements ClienteGateway {

    static final String RUTA = "/api/v1/webhooks/ordenes";

    private final HttpClient http;
    private final URI destino;
    private final String apiKey;

    public ClienteGatewayHttp(String gatewayUrl, String apiKey) {
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        this.destino = URI.create(gatewayUrl.replaceAll("/+$", "") + RUTA);
        this.apiKey = apiKey;
    }

    public static ClienteGatewayHttp desdeEntorno() {
        return new ClienteGatewayHttp(Entorno.obligatoria("GATEWAY_URL"), Entorno.obligatoria("WEBHOOK_API_KEY"));
    }

    @Override
    public Respuesta enviarOrden(String avisoJson) {
        HttpRequest peticion = HttpRequest.newBuilder(destino)
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .header("X-Api-Key", apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(avisoJson))
                .build();
        try {
            HttpResponse<String> respuesta = http.send(peticion, HttpResponse.BodyHandlers.ofString());
            return new Respuesta(respuesta.statusCode(), respuesta.body());
        } catch (IOException e) {
            throw new UncheckedIOException("No se pudo conectar con el gateway en " + destino, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Llamada al gateway interrumpida", e);
        }
    }
}

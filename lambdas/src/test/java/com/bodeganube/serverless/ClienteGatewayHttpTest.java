package com.bodeganube.serverless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Levanta un servidor HTTP local que hace de gateway y revisa la peticion que le envia la Lambda. */
class ClienteGatewayHttpTest {

    private HttpServer servidor;
    private final AtomicReference<String> ruta = new AtomicReference<>();
    private final AtomicReference<String> apiKey = new AtomicReference<>();
    private final AtomicReference<String> cuerpo = new AtomicReference<>();

    @BeforeEach
    void levantarGatewayFalso() throws IOException {
        servidor = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        servidor.createContext("/", intercambio -> {
            ruta.set(intercambio.getRequestURI().getPath());
            apiKey.set(intercambio.getRequestHeaders().getFirst("X-Api-Key"));
            cuerpo.set(new String(intercambio.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] respuesta = "{\"id\":1,\"estado\":\"LISTA_PARA_PICKING\"}".getBytes(StandardCharsets.UTF_8);
            intercambio.sendResponseHeaders(201, respuesta.length);
            try (OutputStream salida = intercambio.getResponseBody()) {
                salida.write(respuesta);
            }
        });
        servidor.start();
    }

    @AfterEach
    void detener() {
        servidor.stop(0);
    }

    @Test
    void enviaElAvisoALaRutaM2MConLaApiKey() {
        String url = "http://127.0.0.1:" + servidor.getAddress().getPort() + "/";
        ClienteGatewayHttp cliente = new ClienteGatewayHttp(url, "clave-m2m");

        ClienteGateway.Respuesta respuesta = cliente.enviarOrden("{\"externalOrderId\":\"shopify-1\"}");

        assertThat(respuesta.status()).isEqualTo(201);
        assertThat(ruta.get()).isEqualTo("/api/v1/webhooks/ordenes");
        assertThat(apiKey.get()).isEqualTo("clave-m2m");
        assertThat(cuerpo.get()).contains("shopify-1");
    }

    @Test
    void siElGatewayNoEstaArribaLanzaUnErrorClaro() {
        ClienteGatewayHttp cliente = new ClienteGatewayHttp("http://127.0.0.1:1", "clave-m2m");

        assertThatThrownBy(() -> cliente.enviarOrden("{}"))
                .hasMessageContaining("No se pudo conectar con el gateway");
    }
}

package com.bodeganube.serverless;

import static org.assertj.core.api.Assertions.assertThat;

import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Pruebas del receptor con una cola falsa en memoria: no necesita AWS. */
class ReceptorWebhookHandlerTest {

    private static final String TOKEN = "token-de-prueba";
    private static final String AVISO = """
            {"externalOrderId":"shopify-100","comercioId":"comercio-123",
             "items":[{"productoId":"SKU-1","cantidad":2}]}""";

    private final List<AvisoVenta> publicados = new ArrayList<>();
    private final ReceptorWebhookHandler receptor = new ReceptorWebhookHandler(aviso -> {
        publicados.add(aviso);
        return "msg-" + publicados.size();
    }, TOKEN);

    @Test
    void avisoValidoSeEncolaYRespondeAcceptedDeInmediato() {
        APIGatewayV2HTTPResponse respuesta = receptor.handleRequest(evento(TOKEN, AVISO, false), null);

        assertThat(respuesta.getStatusCode()).isEqualTo(202);
        assertThat(respuesta.getBody()).contains("\"estado\":\"RECIBIDO\"", "shopify-100", "msg-1");
        assertThat(publicados).hasSize(1);
        assertThat(publicados.get(0).items()).hasSize(1);
    }

    @Test
    void sinTokenResponde401YNoEncolaNada() {
        APIGatewayV2HTTPResponse respuesta = receptor.handleRequest(evento(null, AVISO, false), null);

        assertThat(respuesta.getStatusCode()).isEqualTo(401);
        assertThat(publicados).isEmpty();
    }

    @Test
    void conTokenIncorrectoResponde401() {
        APIGatewayV2HTTPResponse respuesta = receptor.handleRequest(evento("adivinado", AVISO, false), null);

        assertThat(respuesta.getStatusCode()).isEqualTo(401);
        assertThat(publicados).isEmpty();
    }

    @Test
    void avisoSinItemsResponde400() {
        String sinItems = "{\"externalOrderId\":\"shopify-101\",\"comercioId\":\"comercio-123\",\"items\":[]}";

        APIGatewayV2HTTPResponse respuesta = receptor.handleRequest(evento(TOKEN, sinItems, false), null);

        assertThat(respuesta.getStatusCode()).isEqualTo(400);
        assertThat(respuesta.getBody()).contains("al menos un item");
        assertThat(publicados).isEmpty();
    }

    @Test
    void cuerpoQueNoEsJsonResponde400() {
        APIGatewayV2HTTPResponse respuesta = receptor.handleRequest(evento(TOKEN, "esto no es json", false), null);

        assertThat(respuesta.getStatusCode()).isEqualTo(400);
    }

    @Test
    void aceptaElCuerpoEnBase64() {
        String base64 = Base64.getEncoder().encodeToString(AVISO.getBytes(StandardCharsets.UTF_8));

        APIGatewayV2HTTPResponse respuesta = receptor.handleRequest(evento(TOKEN, base64, true), null);

        assertThat(respuesta.getStatusCode()).isEqualTo(202);
    }

    @Test
    void siSqsFallaResponde503ParaQueElCanalReintente() {
        ReceptorWebhookHandler conColaCaida = new ReceptorWebhookHandler(aviso -> {
            throw new IllegalStateException("SQS no disponible");
        }, TOKEN);

        APIGatewayV2HTTPResponse respuesta = conColaCaida.handleRequest(evento(TOKEN, AVISO, false), null);

        assertThat(respuesta.getStatusCode()).isEqualTo(503);
    }

    private static APIGatewayV2HTTPEvent evento(String token, String cuerpo, boolean base64) {
        Map<String, String> cabeceras = token == null
                ? Map.of("content-type", "application/json")
                : Map.of("content-type", "application/json", ReceptorWebhookHandler.CABECERA_TOKEN, token);
        return APIGatewayV2HTTPEvent.builder()
                .withHeaders(cabeceras)
                .withBody(cuerpo)
                .withIsBase64Encoded(base64)
                .build();
    }
}

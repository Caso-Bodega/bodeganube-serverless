package com.bodeganube.serverless;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Map;

/**
 * Lambda 1 - RECEPTOR del webhook (productor de la cola).
 *
 * Amazon API Gateway (ruta POST /api/v1/webhooks/ventas) invoca esta funcion con cada aviso de venta del
 * canal externo. La funcion:
 *   1. Verifica el token del canal (cabecera X-Webhook-Token). Sin token valido responde 401.
 *   2. Valida el formato del aviso. Si esta mal formado responde 400.
 *   3. Lo publica en Amazon SQS y responde 202 Accepted de inmediato.
 *
 * Asi el canal recibe la confirmacion en milisegundos y no reenvia el webhook; la creacion de la orden,
 * el control de duplicados y la reserva de stock ocurren despues, de forma asincrona (problematica del caso).
 */
public class ReceptorWebhookHandler implements RequestHandler<APIGatewayV2HTTPEvent, APIGatewayV2HTTPResponse> {

    static final String CABECERA_TOKEN = "x-webhook-token";

    private final ColaAvisos cola;
    private final byte[] tokenEsperado;

    /** Constructor que usa Lambda: toma la cola y el token desde las variables de entorno. */
    public ReceptorWebhookHandler() {
        this(ColaSqs.desdeEntorno(), Entorno.obligatoria("WEBHOOK_TOKEN"));
    }

    ReceptorWebhookHandler(ColaAvisos cola, String tokenEsperado) {
        this.cola = cola;
        this.tokenEsperado = tokenEsperado.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public APIGatewayV2HTTPResponse handleRequest(APIGatewayV2HTTPEvent evento, Context context) {
        String token = cabecera(evento, CABECERA_TOKEN);
        // Comparacion en tiempo constante: el tiempo de respuesta no delata cuantos caracteres se acertaron.
        if (token == null || !MessageDigest.isEqual(tokenEsperado, token.getBytes(StandardCharsets.UTF_8))) {
            Entorno.log(context, "Webhook rechazado: token ausente o invalido");
            return respuesta(401, "{\"error\":\"Token del webhook ausente o invalido\"}");
        }

        AvisoVenta aviso;
        try {
            aviso = AvisoVenta.desdeJson(cuerpo(evento));
        } catch (AvisoVenta.AvisoInvalidoException e) {
            Entorno.log(context, "Webhook rechazado (400): " + e.getMessage());
            return respuesta(400, "{\"error\":\"" + e.getMessage() + "\"}");
        }

        try {
            String messageId = cola.publicar(aviso);
            Entorno.log(context, "Aviso " + aviso.externalOrderId() + " encolado en SQS con messageId " + messageId);
            return respuesta(202, "{\"estado\":\"RECIBIDO\",\"externalOrderId\":\"" + aviso.externalOrderId()
                    + "\",\"messageId\":\"" + messageId + "\"}");
        } catch (RuntimeException e) {
            // Si SQS no responde, se avisa al canal con 503 para que reintente: el aviso no se pierde.
            Entorno.log(context, "No se pudo encolar el aviso " + aviso.externalOrderId() + ": " + e);
            return respuesta(503, "{\"error\":\"No se pudo encolar el aviso, reintente mas tarde\"}");
        }
    }

    /** En la HTTP API de API Gateway las cabeceras llegan en minusculas, pero se busca sin importar mayusculas. */
    private static String cabecera(APIGatewayV2HTTPEvent evento, String nombre) {
        Map<String, String> cabeceras = evento.getHeaders();
        if (cabeceras == null) {
            return null;
        }
        return cabeceras.entrySet().stream()
                .filter(e -> e.getKey().equalsIgnoreCase(nombre))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(null);
    }

    private static String cuerpo(APIGatewayV2HTTPEvent evento) {
        String cuerpo = evento.getBody();
        if (cuerpo != null && evento.getIsBase64Encoded()) {
            return new String(Base64.getDecoder().decode(cuerpo), StandardCharsets.UTF_8);
        }
        return cuerpo;
    }

    private static APIGatewayV2HTTPResponse respuesta(int status, String json) {
        return APIGatewayV2HTTPResponse.builder()
                .withStatusCode(status)
                .withHeaders(Map.of("Content-Type", "application/json"))
                .withBody(json)
                .build();
    }
}

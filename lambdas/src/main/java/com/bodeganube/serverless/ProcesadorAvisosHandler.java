package com.bodeganube.serverless;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse;
import com.amazonaws.services.lambda.runtime.events.SQSEvent;
import java.util.ArrayList;
import java.util.List;

/**
 * Lambda 2 - PROCESADOR de avisos (consumidor de la cola).
 *
 * Amazon SQS invoca esta funcion con lotes de hasta 5 mensajes. Por cada aviso llama al Spring Cloud Gateway
 * (ruta M2M /api/v1/webhooks/ordenes con API key), que lo reenvia a ms-ordenes:
 *   - 201: orden nueva (ms-ordenes reserva el stock en ms-inventario).
 *   - 200: el aviso ya se habia procesado (Idempotent Receiver): no se duplica la orden.
 *   - Cualquier otro codigo o error de red: el mensaje se reporta como fallido y SQS lo reintenta. Despues
 *     de 3 intentos pasa a la Dead Letter Queue (DLQ), donde queda visible para revisarlo.
 *
 * Se usa "ReportBatchItemFailures": solo se reintentan los mensajes que fallaron, no el lote completo.
 */
public class ProcesadorAvisosHandler implements RequestHandler<SQSEvent, SQSBatchResponse> {

    private final ClienteGateway gateway;

    /** Constructor que usa Lambda: toma la URL del gateway y la API key desde las variables de entorno. */
    public ProcesadorAvisosHandler() {
        this(ClienteGatewayHttp.desdeEntorno());
    }

    ProcesadorAvisosHandler(ClienteGateway gateway) {
        this.gateway = gateway;
    }

    @Override
    public SQSBatchResponse handleRequest(SQSEvent evento, Context context) {
        List<SQSBatchResponse.BatchItemFailure> fallidos = new ArrayList<>();
        int total = evento.getRecords() == null ? 0 : evento.getRecords().size();
        Entorno.log(context, "Lote recibido desde SQS con " + total + " aviso(s)");

        if (evento.getRecords() != null) {
            for (SQSEvent.SQSMessage mensaje : evento.getRecords()) {
                if (!procesar(mensaje, context)) {
                    fallidos.add(SQSBatchResponse.BatchItemFailure.builder()
                            .withItemIdentifier(mensaje.getMessageId())
                            .build());
                }
            }
        }

        Entorno.log(context, "Lote terminado: " + (total - fallidos.size()) + " ok, " + fallidos.size() + " para reintentar");
        return SQSBatchResponse.builder().withBatchItemFailures(fallidos).build();
    }

    private boolean procesar(SQSEvent.SQSMessage mensaje, Context context) {
        String id = mensaje.getMessageId();
        try {
            ClienteGateway.Respuesta respuesta = gateway.enviarOrden(mensaje.getBody());
            switch (respuesta.status()) {
                case 201 -> Entorno.log(context, "Mensaje " + id + ": orden creada -> " + respuesta.cuerpo());
                case 200 -> Entorno.log(context, "Mensaje " + id + ": aviso repetido, la orden ya existia (idempotencia)");
                default -> {
                    Entorno.log(context, "Mensaje " + id + ": el gateway respondio " + respuesta.status() + " -> "
                            + respuesta.cuerpo());
                    return false;
                }
            }
            return true;
        } catch (RuntimeException e) {
            Entorno.log(context, "Mensaje " + id + ": error al llamar al gateway -> " + e.getMessage());
            return false;
        }
    }
}

package com.bodeganube.serverless;

import static org.assertj.core.api.Assertions.assertThat;

import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse;
import com.amazonaws.services.lambda.runtime.events.SQSEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Pruebas del procesador con un gateway falso: decide que mensajes se reintentan y cuales no. */
class ProcesadorAvisosHandlerTest {

    @Test
    void ordenCreadaYAvisoRepetidoNoSeReintentan() {
        Map<String, Integer> respuestas = Map.of("nuevo", 201, "repetido", 200);
        ProcesadorAvisosHandler procesador = new ProcesadorAvisosHandler(
                cuerpo -> new ClienteGateway.Respuesta(respuestas.get(cuerpo), "{}"));

        SQSBatchResponse resultado = procesador.handleRequest(lote("m1", "nuevo", "m2", "repetido"), null);

        assertThat(resultado.getBatchItemFailures()).isEmpty();
    }

    @Test
    void soloSeReintentaElMensajeQueFallo() {
        ProcesadorAvisosHandler procesador = new ProcesadorAvisosHandler(cuerpo -> cuerpo.equals("malo")
                ? new ClienteGateway.Respuesta(503, "{\"error\":\"Service Unavailable\"}")
                : new ClienteGateway.Respuesta(201, "{}"));

        SQSBatchResponse resultado = procesador.handleRequest(lote("m1", "bueno", "m2", "malo", "m3", "bueno"), null);

        assertThat(resultado.getBatchItemFailures())
                .extracting(SQSBatchResponse.BatchItemFailure::getItemIdentifier)
                .containsExactly("m2");
    }

    @Test
    void siElGatewayNoRespondeElMensajeSeReintenta() {
        ProcesadorAvisosHandler procesador = new ProcesadorAvisosHandler(cuerpo -> {
            throw new IllegalStateException("Connection refused");
        });

        SQSBatchResponse resultado = procesador.handleRequest(lote("m1", "aviso"), null);

        assertThat(resultado.getBatchItemFailures())
                .extracting(SQSBatchResponse.BatchItemFailure::getItemIdentifier)
                .containsExactly("m1");
    }

    @Test
    void apiKeyRechazadaTambienQuedaParaReintentoYLuegoEnLaDlq() {
        ProcesadorAvisosHandler procesador = new ProcesadorAvisosHandler(
                cuerpo -> new ClienteGateway.Respuesta(401, "{\"mensaje\":\"API key ausente o invalida\"}"));

        SQSBatchResponse resultado = procesador.handleRequest(lote("m1", "aviso"), null);

        assertThat(resultado.getBatchItemFailures()).hasSize(1);
    }

    /** Arma un lote de SQS con pares (messageId, cuerpo). */
    private static SQSEvent lote(String... idsYCuerpos) {
        List<SQSEvent.SQSMessage> mensajes = new ArrayList<>();
        for (int i = 0; i < idsYCuerpos.length; i += 2) {
            SQSEvent.SQSMessage mensaje = new SQSEvent.SQSMessage();
            mensaje.setMessageId(idsYCuerpos[i]);
            mensaje.setBody(idsYCuerpos[i + 1]);
            mensajes.add(mensaje);
        }
        SQSEvent evento = new SQSEvent();
        evento.setRecords(mensajes);
        return evento;
    }
}

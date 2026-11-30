package com.bodeganube.serverless;

import java.util.Map;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.MessageAttributeValue;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;

/**
 * Productor de la cola: publica cada aviso de venta en Amazon SQS. La URL de la cola llega por la variable
 * de entorno COLA_URL, que la plantilla CloudFormation toma del stack de la cola (01-cola-sqs.yaml).
 * Las credenciales las entrega Lambda segun el rol de la funcion (LabRole en AWS Academy).
 */
public class ColaSqs implements ColaAvisos {

    private final SqsClient sqs;
    private final String colaUrl;

    public ColaSqs(SqsClient sqs, String colaUrl) {
        this.sqs = sqs;
        this.colaUrl = colaUrl;
    }

    public static ColaSqs desdeEntorno() {
        SqsClient cliente = SqsClient.builder()
                .httpClient(UrlConnectionHttpClient.create())
                .build();
        return new ColaSqs(cliente, Entorno.obligatoria("COLA_URL"));
    }

    @Override
    public String publicar(AvisoVenta aviso) {
        SendMessageRequest mensaje = SendMessageRequest.builder()
                .queueUrl(colaUrl)
                .messageBody(aviso.aJson())
                // Atributo para identificar el aviso desde la consola de SQS sin abrir el cuerpo
                .messageAttributes(Map.of("externalOrderId", MessageAttributeValue.builder()
                        .dataType("String")
                        .stringValue(aviso.externalOrderId())
                        .build()))
                .build();
        return sqs.sendMessage(mensaje).messageId();
    }
}

package com.bodeganube.serverless;

/** Envia un aviso a ms-ordenes a traves del Spring Cloud Gateway. Devuelve el codigo HTTP de la respuesta. */
public interface ClienteGateway {

    Respuesta enviarOrden(String avisoJson);

    record Respuesta(int status, String cuerpo) {
    }
}

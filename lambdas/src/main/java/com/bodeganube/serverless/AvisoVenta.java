package com.bodeganube.serverless;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;

/**
 * Aviso de venta que envia el canal externo (por ejemplo Shopify) al webhook. Es el mismo JSON que recibe
 * ms-ordenes en POST /api/v1/ordenes: externalOrderId es la clave de idempotencia.
 */
public record AvisoVenta(String externalOrderId, String comercioId, List<Item> items) {

    public record Item(String productoId, Integer cantidad) {
    }

    private static final ObjectMapper JSON = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    /** Lee y valida el aviso. Si algo falta, lanza AvisoInvalidoException con un mensaje claro (respuesta 400). */
    public static AvisoVenta desdeJson(String json) {
        if (json == null || json.isBlank()) {
            throw new AvisoInvalidoException("El cuerpo del aviso esta vacio");
        }
        AvisoVenta aviso;
        try {
            aviso = JSON.readValue(json, AvisoVenta.class);
        } catch (JsonProcessingException e) {
            throw new AvisoInvalidoException("El cuerpo del aviso no es un JSON valido");
        }
        aviso.validar();
        return aviso;
    }

    private void validar() {
        if (externalOrderId == null || externalOrderId.isBlank()) {
            throw new AvisoInvalidoException("Falta externalOrderId (es la clave de idempotencia)");
        }
        if (comercioId == null || comercioId.isBlank()) {
            throw new AvisoInvalidoException("Falta comercioId");
        }
        if (items == null || items.isEmpty()) {
            throw new AvisoInvalidoException("El aviso debe traer al menos un item");
        }
        for (Item item : items) {
            if (item == null || item.productoId() == null || item.productoId().isBlank()) {
                throw new AvisoInvalidoException("Cada item debe traer productoId (SKU)");
            }
            if (item.cantidad() == null || item.cantidad() <= 0) {
                throw new AvisoInvalidoException("La cantidad de " + item.productoId() + " debe ser mayor que 0");
            }
        }
    }

    public String aJson() {
        try {
            return JSON.writeValueAsString(this);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("No se pudo serializar el aviso", e);
        }
    }

    /** El aviso no cumple el formato esperado: el canal externo debe corregirlo, reintentar no sirve. */
    public static class AvisoInvalidoException extends RuntimeException {
        public AvisoInvalidoException(String mensaje) {
            super(mensaje);
        }
    }
}

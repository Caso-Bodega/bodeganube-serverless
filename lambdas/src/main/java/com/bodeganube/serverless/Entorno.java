package com.bodeganube.serverless;

import com.amazonaws.services.lambda.runtime.Context;

/** Utilidades comunes de las funciones: variables de entorno y logs en CloudWatch. */
final class Entorno {

    private Entorno() {
    }

    /** Lee una variable de entorno obligatoria; si falta, la funcion falla al iniciar con un mensaje claro. */
    static String obligatoria(String nombre) {
        String valor = System.getenv(nombre);
        if (valor == null || valor.isBlank()) {
            throw new IllegalStateException("Falta la variable de entorno " + nombre);
        }
        return valor;
    }

    /** Escribe en CloudWatch Logs (o en la consola cuando se prueba sin Lambda). */
    static void log(Context context, String mensaje) {
        if (context != null && context.getLogger() != null) {
            context.getLogger().log(mensaje + "\n");
        } else {
            System.out.println(mensaje);
        }
    }
}

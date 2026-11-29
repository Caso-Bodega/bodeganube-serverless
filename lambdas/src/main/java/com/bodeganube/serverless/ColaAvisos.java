package com.bodeganube.serverless;

/** Donde el receptor deja los avisos. En AWS es Amazon SQS; en las pruebas, una cola falsa en memoria. */
public interface ColaAvisos {

    /** Publica el aviso y devuelve el id del mensaje que asigno la cola. */
    String publicar(AvisoVenta aviso);
}

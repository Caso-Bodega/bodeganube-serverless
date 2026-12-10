# bodeganube-serverless

Componentes **serverless** del caso BodegaNube (JVY0101) en AWS: la cola **Amazon SQS** de avisos de venta, las
funciones **AWS Lambda** (FaaS) que la producen y la consumen, y **Amazon API Gateway** como única entrada
pública. Todo se crea con **CloudFormation** desde los pipelines de GitHub Actions.

## Por qué serverless y por qué una cola
El canal de ventas (Shopify o similar) reenvía el webhook si no recibe respuesta rápida. Si el sistema creara la
orden y reservara stock en la misma petición, en un pico de ventas se generarían duplicados y sobrecarga en la
bodega. Por eso la recepción y el procesamiento están separados:

```
 Canal externo                        AWS (serverless)                              Cluster Docker Swarm (EC2)
 ─────────────   ┌──────────────────┐   ┌─────────────────┐   ┌──────────┐   ┌──────────────────┐   ┌──────────────┐
 POST webhook ──►│ Amazon API       │──►│ Lambda receptor │──►│   SQS    │──►│ Lambda procesador│──►│ ms-gateway   │
  (1)            │ Gateway (2)      │   │ valida, encola  │   │ avisos   │   │ lotes de 5,      │   │ API key (6)  │
                 │ POST /api/v1/    │   │ y responde 202  │   │ venta (4)│   │ max 2 a la vez(5)│   └──────┬───────┘
                 │  webhooks/ventas │   │ al instante (3) │   └────┬─────┘   └──────────────────┘          │
                 └────────┬─────────┘   └─────────────────┘        │ 3 fallas            ms-ordenes (7) ──►│
 Usuarios (JWT) ─────────►│ ANY /api/v1/{proxy+} ──────────────────┼────────────────────► ms-inventario (8)│
                                                              ┌────▼─────┐
                                                              │   DLQ    │ + alarma CloudWatch
                                                              └──────────┘
```
1-3: el canal recibe `202 Accepted` en milisegundos y no reenvía. 4: la cola absorbe el pico. 5: la procesadora
consume a un ritmo controlado. 6-8: el gateway valida la API key, ms-ordenes evita duplicados
(`externalOrderId`) y reserva el stock en ms-inventario. Si un aviso falla 3 veces, queda en la DLQ.

Repositorios del sistema: [ms-gateway](https://github.com/Caso-Bodega/ms-gateway),
[ms-ordenes](https://github.com/Caso-Bodega/ms-ordenes), [ms-inventario](https://github.com/Caso-Bodega/ms-inventario),
[bodeganube-infra](https://github.com/Caso-Bodega/bodeganube-infra) (clúster Swarm) y
[doc](https://github.com/Caso-Bodega/doc).

## 1. Cola Amazon SQS (`cloudformation/01-cola-sqs.yaml`)

| Recurso | Configuración | Para qué |
|---|---|---|
| `bodeganube-avisos-venta` | visibilidad 90 s, retención 4 días, long polling 20 s, cifrado SSE | guarda los avisos hasta que la Lambda procesadora los toma |
| `bodeganube-avisos-venta-dlq` | retención 14 días | recibe los avisos que fallaron 3 veces (`maxReceiveCount`) |
| Alarma `bodeganube-avisos-en-dlq` | `ApproximateNumberOfMessagesVisible > 0` en la DLQ | avisa apenas un aviso no se pudo procesar |

La plantilla exporta la URL y el ARN de la cola (`bodeganube-cola-url`, `bodeganube-cola-arn`) para que el stack de
las Lambdas los use sin copiarlos a mano.

**Productores y consumidores**: la Lambda receptora es el productor (`SendMessage`) y la Lambda procesadora el
consumidor (SQS la invoca con lotes). Para probar la cola sola desde la consola de AWS: *SQS* →
`bodeganube-avisos-venta` → *Send and receive messages* → pegar `pruebas/aviso-venta.json` → *Send message*.
Con las Lambdas desplegadas, el mensaje desaparece de la cola en segundos y la orden aparece en ms-ordenes.

### Pipeline `cola-sqs.yml`
| Etapa | Cuándo | Qué hace |
|---|---|---|
| 1. Validar plantilla | siempre | `cfn-lint` |
| 2. Provisionar | push a `main` o *Run workflow* | `aws cloudformation deploy` del stack `bodeganube-cola` y muestra los atributos de la cola |

## 2. Funciones Lambda (`lambdas/`, Java 17)

| Función | Handler | Disparador | Qué hace |
|---|---|---|---|
| `bodeganube-receptor-webhook` | `com.bodeganube.serverless.ReceptorWebhookHandler` | Amazon API Gateway | Valida el token del canal (`X-Webhook-Token`), valida el JSON, publica en SQS y responde **202**. Sin token: 401. JSON inválido: 400. SQS no disponible: 503 (el canal reintenta). |
| `bodeganube-procesador-avisos` | `com.bodeganube.serverless.ProcesadorAvisosHandler` | Amazon SQS (lotes de hasta 5) | Llama a `POST {GATEWAY_URL}/api/v1/webhooks/ordenes` con `X-Api-Key`. 201 = orden nueva, 200 = aviso repetido (idempotencia). Cualquier otro resultado se reporta como fallido (`ReportBatchItemFailures`): solo ese mensaje se reintenta y, tras 3 intentos, pasa a la DLQ. |

```
lambdas/src/main/java/com/bodeganube/serverless
├── ReceptorWebhookHandler.java   Lambda 1 (productor de la cola)
├── ProcesadorAvisosHandler.java  Lambda 2 (consumidor de la cola)
├── AvisoVenta.java               JSON del aviso y sus validaciones
├── ColaAvisos.java / ColaSqs.java              publicar en SQS (AWS SDK v2, cliente HTTP liviano)
├── ClienteGateway.java / ClienteGatewayHttp.java  llamada HTTP al gateway con la API key
└── Entorno.java                  variables de entorno y logs en CloudWatch
```

Buenas prácticas FaaS aplicadas: funciones chicas y de una sola responsabilidad; sin estado entre invocaciones;
configuración por variables de entorno; clientes creados una vez por contenedor (se reutilizan entre
invocaciones); cliente HTTP liviano para un arranque en frío más corto; reintentos delegados a SQS en vez de
programarlos a mano; y validación antes de encolar para no llenar la cola de basura.

### Compilar y probar
```bash
cd lambdas
.\mvnw.cmd verify        # Windows; en Linux o Git Bash: ./mvnw verify
```
Corre 13 pruebas sin AWS (cola y gateway falsos, más un servidor HTTP local) y genera
`target/bodeganube-lambdas.jar` (un solo `.jar` con las dos funciones).

Para probar una función en el runtime real de Lambda en tu PC (imagen oficial de AWS con el emulador incluido):
```bash
docker run --rm -p 9000:8080 -v "%cd%/target/bodeganube-lambdas.jar:/var/task/lib/app.jar" ^
  -e GATEWAY_URL=http://host.docker.internal:8080 -e WEBHOOK_API_KEY=clave-local-solo-para-desarrollo ^
  public.ecr.aws/lambda/java:17 com.bodeganube.serverless.ProcesadorAvisosHandler::handleRequest
curl -X POST localhost:9000/2015-03-31/functions/function/invocations -d @../pruebas/evento-sqs.json
```

### Despliegue (`cloudformation/02-lambdas.yaml`)
- Las dos funciones (`java17`, 512 MB; receptora 15 s y procesadora 30 s de timeout) con el rol `LabRole` de
  AWS Academy y grupos de logs en CloudWatch con 7 días de retención.
- La conexión SQS → procesadora (`EventSourceMapping`): lotes de 5, `ReportBatchItemFailures` y
  `MaximumConcurrency: 2`. Aunque lleguen mil avisos de golpe, el backend recibe a lo más 2 lotes a la vez y el
  resto espera en la cola (*Queue-Based Load Leveling*).
- El código viene de S3: el pipeline sube el `.jar` con el commit en el nombre, así cada despliegue es trazable.

### Pipeline `lambdas.yml`
| Etapa | Cuándo | Qué hace |
|---|---|---|
| 1. Build y test | siempre | `./mvnw verify` con JDK 17 y `cfn-lint` a la plantilla; guarda el `.jar` como artefacto |
| 2. Desplegar | push a `main` o *Run workflow* | crea el bucket `bodeganube-artefactos-<cuenta>` si no existe, sube el `.jar`, `aws cloudformation deploy` del stack `bodeganube-lambdas`, revisa que el disparador SQS de la procesadora esté activo (el Learner Lab a veces lo deja en *Disabled*) y prueba de humo: invoca la receptora sin token y espera 401 |

Ver los logs: consola de AWS → *CloudWatch* → *Log groups* → `/aws/lambda/bodeganube-procesador-avisos`.

## 3. Amazon API Gateway (`cloudformation/03-api-gateway.yaml`)
HTTP API `bodeganube-api`, única entrada pública del sistema:

| Ruta | Integración | Quién protege |
|---|---|---|
| `POST /api/v1/webhooks/ventas` | Lambda receptora (`AWS_PROXY`) | token del canal en `X-Webhook-Token` (lo valida la Lambda) |
| `ANY /api/v1/{proxy+}` | Spring Cloud Gateway del clúster (`HTTP_PROXY` a `http://<manager>:8080/api/v1/{proxy}`) | JWT y rol del usuario (los valida ms-gateway) |

- **Límite de tráfico** en la etapa `$default`: ráfagas de 100 y 50 peticiones por segundo; sobre eso responde
  429 en vez de saturar el backend.
- La Lambda receptora solo se puede invocar desde esta ruta (`AWS::Lambda::Permission` con `SourceArn`).
- Los microservicios nunca quedan expuestos: solo el gateway del clúster publica un puerto, y la ruta M2M del
  webhook exige además la API key.

### Pipeline `api-gateway.yml`
| Etapa | Cuándo | Qué hace |
|---|---|---|
| 1. Validar plantilla | siempre | `cfn-lint` |
| 2. Desplegar la API | push a `main` o *Run workflow* | `aws cloudformation deploy` del stack `bodeganube-api` y comprueba que el webhook sin token y la API sin JWT respondan 401 |

### Probar el flujo completo en la nube
- **Postman**: importar `postman/bodeganube-nube.postman_collection.json`, poner en `apiUrl` la salida `ApiUrl` del
  stack y en `webhookToken` el secreto `WEBHOOK_TOKEN`.
- **Postman, colección completa** (`postman/bodeganube-eft.postman_collection.json`, 49 peticiones con pruebas):
  salud de los 5 servicios, login y seguridad (401/403), CRUD de productos y de usuarios con sus errores
  (400/404/409), el aviso de venta que recorre webhook → SQS → Lambda → ms-ordenes, idempotencia, Tenant Isolation
  y el picking hasta el despacho. Variables: `apiUrl`, `gatewayUrl` (`http://<SWARM_HOST>:8080`) y `webhookToken`.
  Se corre entera con *Run collection*: la búsqueda de la orden se reintenta sola mientras la Lambda la procesa.
- **PowerShell**: `pruebas/e2e.ps1` y `pruebas/carga.ps1` del repositorio bodeganube-infra.

## Orden de despliegue
Los stacks dependen entre sí por valores exportados, así que se despliegan en este orden (y se borran al revés):
1. `bodeganube-cola` (pipeline *Cola SQS*)
2. `bodeganube-lambdas` (pipeline *Lambdas*; necesita la cola y el clúster con su IP en `SWARM_HOST`)
3. `bodeganube-api` (pipeline *API Gateway*; necesita la Lambda receptora)

## Cuenta de AWS por integrante
Cada integrante despliega en **su propio** Learner Lab: los tres pipelines tienen, en *Run workflow*, el campo
**integrante** (`lucas`, `nicolas` o `brandon`). Con `lucas` (y en los push a `main`) se usan los secretos de la
tabla de abajo; con `nicolas` o `brandon`, los mismos nombres terminados en `_NICOLAS` o `_BRANDON`
(`AWS_ACCESS_KEY_ID_NICOLAS`, `SWARM_HOST_NICOLAS`, ...). `WEBHOOK_API_KEY` y `WEBHOOK_TOKEN` son comunes. Antes
hay que crear el clúster en esa cuenta (pipeline *Infraestructura Swarm* de bodeganube-infra, con el mismo
integrante); los pasos completos están en el README de bodeganube-infra.

## Secretos de la organización que usan estos pipelines
| Secreto | Uso |
|---|---|
| `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`, `AWS_SESSION_TOKEN` | credenciales del Learner Lab (caducan cada 4 horas) |
| `SWARM_HOST` | IP pública del manager del clúster (la procesadora y API Gateway llaman al gateway en el puerto 8080) |
| `WEBHOOK_API_KEY` | clave M2M entre la procesadora y el gateway (la misma del clúster) |
| `WEBHOOK_TOKEN` | token que el canal externo envía en `X-Webhook-Token` |

## Ramas
`main` tiene la versión entregada, `develop` integra el trabajo en curso y cada cambio entra desde una rama
`feature/...` con un Pull Request hacia `develop`.

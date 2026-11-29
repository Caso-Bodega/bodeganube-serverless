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

## Secretos de la organización que usan estos pipelines
| Secreto | Uso |
|---|---|
| `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`, `AWS_SESSION_TOKEN` | credenciales del Learner Lab (caducan cada 4 horas) |

## Ramas
`main` tiene la versión entregada, `develop` integra el trabajo en curso y cada cambio entra desde una rama
`feature/...` con un Pull Request hacia `develop`.

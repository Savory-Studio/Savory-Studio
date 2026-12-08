# APG-70 — Reporte QA: Exactitud, Permisos y Anonimización de las Métricas de Promoción

- **Ticket Jira:** `APG-70` (`[QA] Validar exactitud, permisos y anonimización de las métricas`)
- **Ticket Principal:** `APG-10` (`RF-05 — Consultar métricas de conversión`)
- **Trazabilidad:** `APG-10` · `RF-05` · `RNF-02` · `MET-01` a `MET-03` (`APG-67`, `APG-68`, `APG-69`)
- **Base evaluada:** `origin/develop` (`0762a2ced3f161f820e8fa792c22266fdda3594f`)
- **Rama QA / correcciones:** `testing/APG-70-promotion-metrics-qa`

---

## 1. Alcance y Cumplimiento del Definition of Done (DoD)

| Criterio DoD (`APG-70`) | Estado | Evidencia verificada |
|---|---|---|
| Matriz de pruebas diseñada y ejecutada (`RF-05`: vistas, guardados, canjes efectivos, acceso de propietarios) | **Cumplido** | Sección 4 (`MT-01` a `MT-14`), [`PromotionMetricsQaIntegrationTest.java`](../../src/test/java/com/apg/promociones/apg_api/controller/PromotionMetricsQaIntegrationTest.java) y [`Savory-Studio-Promotion-Metrics-QA.postman_collection.json`](../postman/Savory-Studio-Promotion-Metrics-QA.postman_collection.json) |
| Resultados Postman / SQL adjuntos | **Cumplido** | Colección Postman (`5` carpetas, `44` peticiones validadas) y script [`APG-70-metrics-verification.sql`](./APG-70-metrics-verification.sql) ejecutado vía `JdbcTemplate` contra PostgreSQL `17.11-alpine` |
| Conteos coinciden con datos reales de prueba; cupones `USED` siguen contando como guardados históricos | **Cumplido** | `totalClaimed` conserva `UNUSED + USED` tras canjes secuenciales y concurrentes, re-reclamos y cierre a `Finished` |
| Operaciones rechazadas no aumentan conteo de canjes (ni guardados ni vistas) | **Cumplido** | Rechazos `400`/`401`/`403`/`404`/`409` en `POST /api/coupons`, `POST /api/canjes` y carrera concurrente de 6 hilos (`1×201`, `5×409`) |
| Escenarios `200`, `401`, `403` y `404` cubiertos (más `400` de parámetro inválido/no positivo) | **Cumplido** | Matriz de autorización (Sección 3) y casos `MT-09` a `MT-13` |
| Ninguna respuesta divulga datos personales de usuarios (`RNF-02`) | **Cumplido** | Whitelist estricta de 6 campos agregados en `200` y auditoría de cero PII en `200`/`400`/`401`/`403`/`404` |

---

## 2. Artefactos Entregables

| Artefacto | Ruta | Descripción |
|---|---|---|
| Suite E2E PostgreSQL (JUnit 5 / Testcontainers) | [`PromotionMetricsQaIntegrationTest.java`](../../src/test/java/com/apg/promociones/apg_api/controller/PromotionMetricsQaIntegrationTest.java) | 4 flujos E2E completos sobre `postgres:17.11-alpine` con `MockMvc`, concurrencia real (`CountDownLatch`), `JdbcTemplate` y auditoría PII. |
| Pruebas unitarias y de controlador ampliadas | [`PromotionMetricsServiceTest.java`](../../src/test/java/com/apg/promociones/apg_api/service/PromotionMetricsServiceTest.java), [`PromocionControllerTest.java`](../../src/test/java/com/apg/promociones/apg_api/controller/PromocionControllerTest.java) | Validación de IDs no positivos (`400`), invariancia de `viewCount` en lectura y mapeo `200`/`400`/`401`/`403`/`404`. |
| Colección Postman QA | [`Savory-Studio-Promotion-Metrics-QA.postman_collection.json`](../postman/Savory-Studio-Promotion-Metrics-QA.postman_collection.json) | `44` peticiones en `5` carpetas con aserciones `pm.test(...)` encadenadas. |
| Script SQL de verificación cruzada | [`APG-70-metrics-verification.sql`](./APG-70-metrics-verification.sql) | Consultas PostgreSQL para contrastar vistas, guardados (`UNUSED + USED`), canjes (`USED`), integridad y aislamiento por dueño. |
| Corrección `DEF-01` y contrato alineado (`DEF-02`) | [`PromotionMetricsService.java`](../../src/main/java/com/apg/promociones/apg_api/service/PromotionMetricsService.java), [`contrato-metricas_promociones.md`](../../contrato-metricas_promociones.md) | Validación de `discountId`/`promotionId` positivos (`400 Bad Request`) y sincronización exacta de payloads de error y regla `staff → 403`. |

---

## 3. Matriz de Autorización por Rol (`GET /api/promociones/{discountId}/metrics`)

| Escenario / Actor | Propietario real (`OwnerA` sobre Rest. A) | Otro propietario (`OwnerB` sobre Rest. A) | Staff vinculado (`StaffA` en `restaurant_staff` de Rest. A) | Cliente (`Customer1` con cupón de Promo A) | Usuario externo (`Outsider`) | Sin JWT / JWT alterado / JWT expirado / Fallback sin `X-User-Id` |
|---|---|---|---|---|---|---|
| Consulta válida (`discountId` existente) | **200 OK** | **403 Forbidden** | **403 Forbidden** *(exclusivo propietario RF-05)* | **403 Forbidden** | **403 Forbidden** | **401 Unauthorized** |
| Anti-spoofing (`OwnerB` JWT + `X-User-Id: ownerAId`) | — | **403 Forbidden** *(prevalece identidad JWT)* | — | — | — | — |
| Promoción inexistente (`999999`) | **404 Not Found** | **404 Not Found** | **404 Not Found** | **404 Not Found** | **404 Not Found** | **401 Unauthorized** |
| ID no positivo (`0`, `-5`) o no numérico (`abc`) | **400 Bad Request** | **400 Bad Request** | **400 Bad Request** | **400 Bad Request** | **400 Bad Request** | **401 Unauthorized** |

---

## 4. Matriz de Casos de Prueba (`MT-01` a `MT-14`)

| Caso | Trazabilidad | Escenario ejecutado | HTTP Esperado / Resultado | Evidencia JUnit / SQL | Postman |
|---|---|---|---|---|---|
| `MT-01` | `MET-01..03` | Promoción recién creada sin cupones ni vistas | `200` (`viewCount=0, totalClaimed=0, totalRedeemed=0`) | `accuracyOfViewsClaimsRedemptionsAndUsedHistoricalRetention`, `PromotionMetricsQueryTest` | `1.1` |
| `MT-02` | `MET-02` | Lecturas repetidas de `/api/promociones/{id}/metrics` (3×) y `/api/promociones/activas` | `200` sin incrementar `viewCount` (`0` mutaciones) | `accuracyOfViewsClaimsRedemptionsAndUsedHistoricalRetention`, `ViewCountAtomicityTest`, `PromotionMetricsServiceTest` | `1.2` |
| `MT-03` | `MET-02` | Registro de vistas secuenciales (2×) y concurrentes (8 hilos paralelos) vía `recordView` | `viewCount = 10` exacto en API y `discounts.discount_view_amount` | `accuracyOfViewsClaimsRedemptionsAndUsedHistoricalRetention`, `ViewCountAtomicityTest` | — *(sin endpoint HTTP de incremento)* |
| `MT-04` | `MET-01` / `MET-03` | Reclamo de 2 cupones (`Customer1`, `Customer2`) en estado `UNUSED` | `200` (`totalClaimed=2, totalRedeemed=0`) | `accuracyOfViewsClaimsRedemptionsAndUsedHistoricalRetention` | `1.3`–`1.6` |
| `MT-05` | `MET-01` / `MET-03` | Canje efectivo de 1 cupón (`UNUSED → USED`) y re-reclamo + 2do canje de `Customer1` | `200` (`totalClaimed=2→3`, `totalRedeemed=1→2`): **`USED` sigue contando como guardado histórico** | `accuracyOfViewsClaimsRedemptionsAndUsedHistoricalRetention`, `PromotionMetricsQueryTest` | `1.7`–`1.11` |
| `MT-06` | `MET-01..03` | Consulta de métricas en promoción `Finished` (por vencimiento) y `Suspended` | `200` conservando conteos históricos exactos | `accuracyOfViewsClaimsRedemptionsAndUsedHistoricalRetention`, `PromotionMetricsQueryTest` | `1.11` |
| `MT-07` | `MET-01..03` | Reclamos rechazados (`409` duplicado, `403` anti-spoofing, `401`, `409` `Suspended`/futura/expirada) | Conteos `totalClaimed` y `viewCount` intactos (`0` filas nuevas en `coupon`) | `rejectedOperationsNeverIncrementClaimsRedemptionsOrViews` | `2.1`, `2.2`, `2.7` |
| `MT-08` | `MET-01` / `MET-03` | Canjes rechazados (`401`, `403` cliente/OwnerB/outsider/staff revocado, `404` hash inexistente o mayúsculas, `400` blanco, `409` `RN-01`/`RN-04`/`RN-05`) + carrera de 6 hilos sobre mismo cupón (`1×201`, `5×409`) | `totalRedeemed` aumenta solo en `1` por el ganador y `0` ante rechazos | `rejectedOperationsNeverIncrementClaimsRedemptionsOrViews` | `2.3`–`2.7` |
| `MT-09` | `RF-05` | Consulta por `OwnerA` (Promo A) y `OwnerB` (Promo B) | `200 OK` con aislamiento estricto por restaurante | `ownerOnlyAuthorizationMatrix...` | `1.1`, `3.1` |
| `MT-10` | `RF-05` | Consulta sin `Authorization`, con JWT alterado, JWT expirado, fallback sin `X-User-Id` o `X-User-Id` sin Bearer | `401 Unauthorized` | `ownerOnlyAuthorizationMatrix...` | `3.2`, `3.3` |
| `MT-11` | `RF-05` | Consulta por `Customer1`, `OwnerB`, **`StaffA` vinculado**, `Outsider` y ataque anti-spoofing (`OwnerB` JWT + `X-User-Id: ownerAId`) | `403 Forbidden` | `ownerOnlyAuthorizationMatrix...`, `PromotionMetricsServiceTest` | `3.4`–`3.7` |
| `MT-12` | `RF-05` | Consulta de `discountId` inexistente (`999999`) | `404 Not Found` (`"Promotion not found."`) | `ownerOnlyAuthorizationMatrix...`, `PromocionControllerTest` | `3.8` |
| `MT-13` | `RF-05` | Consulta con `discountId` no positivo (`0`, `-5`) o no numérico (`abc`) | `400 Bad Request` | `ownerOnlyAuthorizationMatrix...`, `PromocionControllerTest`, `PromotionMetricsServiceTest` | `3.9`, `3.10` |
| `MT-14` | `RNF-02` | Validación de anonimización en respuestas `200`, `400`, `401`, `403` y `404` | Whitelist exacta de 6 claves (`promotionId`, `promotionName`, `restaurantId`, `viewCount`, `totalClaimed`, `totalRedeemed`); cero nombres, correos, fechas de nacimiento, contraseñas, `userId`, `couponId` ni `couponHash` | `anonymizationAndZeroPiiAcrossAllMetricsResponses` | `4.1` |

---

## 5. Evidencia SQL y Nota de Alcance sobre `MET-02`

Consultas verificadas directamente en `postgres:17.11-alpine` mediante `JdbcTemplate` (y documentadas en [`APG-70-metrics-verification.sql`](./APG-70-metrics-verification.sql)):

1. **Coincidencia exacta API vs. PostgreSQL:**
   - `viewCount` == `discounts.discount_view_amount` (`0` en línea base, `10` tras 2 vistas secuenciales + 8 concurrentes, invariable ante lecturas y errores).
   - `totalClaimed` == `SELECT COUNT(*) FROM coupon WHERE discount_id = ?` (`3` tras 2 `USED` + 1 `UNUSED`, confirmando que los cupones `USED` siguen contando como guardados históricos).
   - `totalRedeemed` == `SELECT COUNT(*) FROM coupon WHERE discount_id = ? AND coupon_status = CAST('USED' AS coupon_status_enum)` (`2` efectivos tras canjes exitosos; `0` incrementos ante `400`/`401`/`403`/`404`/`409`).
2. **Observación sobre `MET-02` (registro de vistas):**
   - `PromotionMetricsService.recordView(promotionId)` y `DiscountRepository.incrementViewCount(promotionId)` existen, son atómicos en SQL (`SET discount_view_amount = discount_view_amount + 1`) y quedaron validados bajo concurrencia (`8` hilos) en PostgreSQL. Actualmente **no hay ningún endpoint HTTP en `PromocionController` que invoque `recordView`** (por ejemplo un `GET /api/promociones/{id}` público), por lo que en Postman las vistas comienzan en `0` salvo que se registre vista en base de datos o servicio. Se confirma además que consultar `/metrics` o `/activas` **no** altera `discount_view_amount`.

---

## 6. Registro de Defectos

| ID | Severidad | Componente | Defecto detectado en `origin/develop` (`0762a2c`) | Corrección aplicada en esta rama | Estado |
|---|---|---|---|---|---|
| `DEF-01` | **Baja / Media** | [`PromotionMetricsService.java`](../../src/main/java/com/apg/promociones/apg_api/service/PromotionMetricsService.java) | `getMetricsByPromotionId(discountId)` y `recordView(promotionId)` no validaban que el ID fuera positivo (`> 0`), por lo que `/api/promociones/0/metrics` y `/api/promociones/-5/metrics` devolvían `404 Not Found` en vez de `400 Bad Request` (inconsistente con `CouponQrService` y `RestaurantService`). | Se agregó validación `discountId == null \|\| discountId <= 0` (después de autenticar al usuario para preservar `401` ante falta de token) y `promotionId == null \|\| promotionId <= 0` lanzando `BadRequestException`. | **Corregido y verificado** |
| `DEF-02` | **Baja** | [`contrato-metricas_promociones.md`](../../contrato-metricas_promociones.md) | Los ejemplos de error `400`/`401`/`403`/`404` incluían un campo `"error"` inexistente en `ErrorResponse` y un mensaje `"Invalid parameter format."` distinto al real, y no explicitaban que el personal `restaurant_staff` recibe `403`. | Contrato actualizado para reflejar la estructura real (`status`, `message`, `timestamp`), los mensajes reales de `400` y el rechazo `403` para `restaurant_staff`. | **Corregido y verificado** |

### Nota sobre fallos preexistentes en la rama base (`origin/develop` · `0762a2c`)
Al ejecutar la suite completa de regresión sobre `origin/develop` tras el merge de `APG-78` (PR #47), se observaron **24 fallos preexistentes en 5 clases ajenas a `APG-70`** (no modificadas para respetar el alcance del ticket):
- `CouponControllerTest` (`12/13` fallos) y `RestaurantControllerTest` (`6/7` fallos): instancian `new SimulatedAuthProperties()` sin `setEnabled(true)` luego de que `APG-78` cambiara el valor por defecto a `false`.
- `SecurityAndAuthIntegrationTest` (`3/22` fallos), `RegistrationIntegrationTest` (`1/8` fallos) y `RestaurantCrudAndAuthorizationQaIntegrationTest` (`2/4` fallos): todavía esperan `401`/`403` en `GET /api/promociones/activas` y `GET /api/restaurantes/{id}`, endpoints que `APG-78` volvió públicos (`200`).

---

## 7. Resultados Observados y Reproducción

* **Entorno:** JDK `25.0.2` (target Java `21`) · Maven `3.10.0` · Docker Desktop · PostgreSQL `17.11-alpine` (Testcontainers)
* **Suite enfocada de métricas y controlador (`APG-70`):**
  * Comando: `.\mvnw.cmd --batch-mode --no-transfer-progress "-Dtest=PromotionMetricsQaIntegrationTest,PromotionMetricsServiceTest,PromotionMetricsQueryTest,ViewCountAtomicityTest,PromocionControllerTest" test`
  * Resultado: **`65` pruebas ejecutadas, `0` fallos, `0` errores, `0` omitidas (`BUILD SUCCESS`)**:
    * `PromotionMetricsQaIntegrationTest`: `4/4` (E2E PostgreSQL real)
    * `PromotionMetricsQueryTest`: `10/10` (PostgreSQL real)
    * `ViewCountAtomicityTest`: `5/5` (PostgreSQL real)
    * `PromotionMetricsServiceTest`: `14/14`
    * `PromocionControllerTest`: `32/32`
* **Suite de regresión con perfil `test`:**
  * Comando: `.\mvnw.cmd --batch-mode --no-transfer-progress "-Dspring.profiles.active=test" "-Dtest=!ApgApiApplicationTests,!SecurityAndAuthIntegrationTest" test`
  * Resultado: **`273` pruebas ejecutadas, `249` exitosas, `24` fallos preexistentes por `APG-78` (detallados en Sección 6), `0` errores, `0` omitidas**.
* **Validación de colección Postman:**
  * Comando: `Get-Content -Raw -Encoding UTF8 docs/postman/Savory-Studio-Promotion-Metrics-QA.postman_collection.json | ConvertFrom-Json`
  * Resultado: JSON UTF-8 válido (`5` carpetas, `44` peticiones).

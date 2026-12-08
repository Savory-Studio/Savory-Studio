# Contrato API - Gestión de Personal del Restaurante (`Restaurant Staff` - APG-81)

Este documento describe los endpoints correspondientes a la gestión de empleados de un restaurante, alineados con los contratos MVP aprobados. Permite a los dueños vincular, listar y desvincular personal (`staff`) de sus respectivos restaurantes.

---

## 1. Resumen de Endpoints y Política de Compatibilidad (APG-81)

| Método | Ruta | Código Éxito | Estado | Descripción |
| :--- | :--- | :--- | :--- | :--- |
| `POST` | `/api/restaurantes/{restaurantId}/personal` | `201 Created` | **Canónica (MVP)** | Vincula un usuario existente como empleado del restaurante. |
| `GET` | `/api/restaurantes/{restaurantId}/personal` | `200 OK` | **Canónica (MVP)** | Lista los empleados vinculados al restaurante. |
| `DELETE` | `/api/restaurantes/{restaurantId}/personal/{userId}` | `204 No Content` | **Canónica (MVP)** | Desvincula un empleado del restaurante. |
| `POST` | `/api/restaurants/{restaurantId}/staff` | `201 Created` | *Alias Deprecado* | Alias retrocompatible hacia el mismo flujo de vinculación. |
| `GET` | `/api/restaurants/{restaurantId}/staff` | `200 OK` | *Alias Deprecado* | Alias retrocompatible hacia el mismo flujo de consulta. |
| `DELETE` | `/api/restaurants/{restaurantId}/staff/{userId}` | `204 No Content` | *Alias Deprecado* | Alias retrocompatible hacia el mismo flujo de desvinculación. |

> **Decisión de Compatibilidad (APG-81):** Se conservan las rutas `/api/restaurants/{restaurantId}/staff` como alias deprecados seguros mientras los clientes migran a `/api/restaurantes/{restaurantId}/personal`. Ambos conjuntos delegan en `RestaurantStaffService`, exigen autenticación JWT y validan estrictamente la propiedad del restaurante (`owner`) sin introducir riesgos de seguridad ni duplicación de lógica.

---

## 2. Detalle de los Endpoints Canónicos

### 2.1. Vincular Empleado a un Restaurante

Asocia un usuario existente a un restaurante específico mediante su correo electrónico.

- **URL:** `/api/restaurantes/{restaurantId}/personal`
- **Método:** `POST`
- **Autenticación:** Requerida (`Bearer Token` JWT).
- **Autorización:** Solo el `DUEÑO` del restaurante.

#### Parámetros de Ruta
- `restaurantId` (`Integer`): ID del restaurante (entero positivo).

#### Body (JSON)
```json
{
  "email": "emmanuel@example.com"
}
```

#### Respuestas
- **201 Created:** El empleado fue vinculado exitosamente al restaurante.
```json
{
  "userId": 7,
  "email": "emmanuel@example.com",
  "assignedAt": "2026-11-18T22:28:27.034"
}
```
- **400 Bad Request:** Datos inválidos en la petición (ej. `restaurantId` no positivo, formato del correo inválido, correo vacío o intento del propietario de vincularse a sí mismo como empleado).
- **401 Unauthorized:** No hay token o es inválido.
- **403 Forbidden:** El usuario autenticado no es el dueño de este restaurante.
- **404 Not Found:** El restaurante no existe o no existe un usuario registrado con el correo proporcionado.
- **409 Conflict:** El usuario con el correo proporcionado ya es empleado de este restaurante.

---

### 2.2. Listar Personal del Restaurante

Obtiene la lista de todos los empleados vinculados a un restaurante específico.

- **URL:** `/api/restaurantes/{restaurantId}/personal`
- **Método:** `GET`
- **Autenticación:** Requerida (`Bearer Token` JWT).
- **Autorización:** Solo el `DUEÑO` del restaurante.

#### Parámetros de Ruta
- `restaurantId` (`Integer`): ID del restaurante (entero positivo).

#### Respuestas
- **200 OK:** Devuelve la lista de empleados.
```json
[
  {
    "userId": 7,
    "email": "emmanuel@example.com",
    "assignedAt": "2026-11-18T22:28:27.034"
  },
  {
    "userId": 8,
    "email": "laura@example.com",
    "assignedAt": "2026-11-18T22:35:12.104"
  }
]
```
- **400 Bad Request:** `restaurantId` inválido o no positivo.
- **401 Unauthorized:** No hay token o es inválido.
- **403 Forbidden:** El usuario autenticado no es el dueño del restaurante.
- **404 Not Found:** El restaurante no existe.

---

### 2.3. Desvincular Empleado del Restaurante

Elimina la asociación entre un empleado y un restaurante. No elimina la cuenta del usuario, solo revoca su acceso a este restaurante específico.

- **URL:** `/api/restaurantes/{restaurantId}/personal/{userId}`
- **Método:** `DELETE`
- **Autenticación:** Requerida (`Bearer Token` JWT).
- **Autorización:** Solo el `DUEÑO` del restaurante.

#### Parámetros de Ruta
- `restaurantId` (`Integer`): ID del restaurante (entero positivo).
- `userId` (`Integer`): ID del empleado que se va a desvincular (entero positivo).

#### Respuestas
- **204 No Content:** El empleado fue desvinculado exitosamente (sin cuerpo de respuesta).
- **400 Bad Request:** `restaurantId` o `userId` inválido o no positivo.
- **401 Unauthorized:** No hay token o es inválido.
- **403 Forbidden:** El usuario autenticado no es el dueño de este restaurante.
- **404 Not Found:** El restaurante no existe o el usuario especificado no es empleado de este restaurante.

---

## 3. Casos de Uso / Escenarios de Prueba (QA)

1. **Vincular empleado (`POST /api/restaurantes/{restaurantId}/personal`):** Con el JWT del dueño y el email de otro usuario registrado, responde `201 Created` con `userId`, `email` y `assignedAt`.
2. **Duplicado (`409 Conflict`):** Repetir la petición anterior con el mismo empleado devuelve `409 Conflict`.
3. **Listar personal (`GET /api/restaurantes/{restaurantId}/personal`):** Devuelve `200 OK` con el arreglo de empleados vinculados.
4. **Control de autorización (`401` / `403`):** Sin token devuelve `401 Unauthorized`; con el token de un usuario que no es dueño del restaurante devuelve `403 Forbidden`.
5. **Desvincular empleado (`DELETE /api/restaurantes/{restaurantId}/personal/{userId}`):** Devuelve `204 No Content` y al volver a listar ya no aparece el empleado.
6. **Alias retrocompatible (`/api/restaurants/{restaurantId}/staff`):** Verificar que las rutas anteriores siguen respondiendo con los mismos códigos y validaciones.
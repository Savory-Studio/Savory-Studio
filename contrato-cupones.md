# REST Contract — Coupon Claiming & Customer Coupon History (APG-81)

**Jira Subtask:** [BE] APG-32 · APG-43 · APG-63 · [INT] APG-71 · [INT/BE] APG-81
**Traceability:** APG-7 · RF-02 · APG-35 · APG-46 · AUTH-03 · RN-10 · RN-11 · RN-12 · RN-13

---

## GET /api/cupones/usuario/{userId} (Alias: `/api/coupons/usuario/{userId}`)

### Description

Retrieves all coupons (`UNUSED` and `USED`) claimed by the specified customer, retaining their full redemption history along with promotion and restaurant details.

### Success Response

**HTTP 200 OK**

```json
[
  {
    "couponId": 15,
    "userId": 10,
    "promotionId": 20,
    "promotionName": "2x1 Lunch",
    "restaurantId": 1,
    "restaurantName": "Savory Grill",
    "type": "IXJ",
    "amount": null,
    "customerTakesAmount": 2,
    "customerPaysAmount": 1,
    "couponHash": "a3f1b2c4-d5e6-7890-abcd-ef1234567890",
    "status": "UNUSED",
    "claimTimestamp": "2026-10-30T14:35:00",
    "redemptionTimestamp": null,
    "endTimestamp": "2026-11-26T23:59:00",
    "imageUrl": "[https://example.com/promo.jpg](https://example.com/promo.jpg)"
  }
]
```

### Error Responses (`GET /api/cupones/usuario/{userId}`)

| Code | Scenario | Message |
|------|----------|---------|
| 400  | `userId <= 0` or non-integer path value | "The userId must be a positive integer." |
| 401  | Missing, invalid, or expired Bearer token | "The Bearer token is missing. Send Authorization: Bearer <token>." / "The Bearer token is invalid or expired." |
| 403  | Authenticated user does not match requested `userId` | "Acceso denegado: el usuario autenticado no coincide con el ID solicitado" |
| 404  | `userId` does not exist | "User not found." |

---

## POST /api/coupons (Alias: `/api/cupones`)

### Description

Allows an authenticated customer to claim an active promotion, creating an `UNUSED` coupon linked to their profile. The claiming customer is identified **exclusively** from the authenticated JWT session (`SecurityContext`), preventing identity spoofing. A unique UUID v4 hash (`coupon_hash`) is generated for each coupon via `CouponHashGenerator` to enable QR-based redemption at the restaurant and meet Supabase constraints.

> **Compatibility & Security Policy (APG-81 / APG-46):** Sending `userId` in the request body is strictly prohibited and rejected with **HTTP 400 Bad Request** (even if it matches the authenticated JWT user ID). Backward compatibility for body-supplied `userId` is intentionally omitted to comply with APG-46 anti-spoofing rules.

### Request Body

```json
{
  "promotionId": 9
}
```

- `promotionId`: required positive integer.
- `userId`: **prohibited**. Must not be sent in the request payload.

### Success Response

**HTTP 201 Created**

```json
{
  "couponId": 15,
  "userId": 3,
  "promotionId": 9,
  "couponHash": "a3f1b2c4-d5e6-7890-abcd-ef1234567890",
  "status": "UNUSED",
  "claimTimestamp": "2026-10-30T14:35:00",
  "message": "Promoción guardada en el perfil del cliente."
}
```

Side effects on success:
- A new row is inserted in the `coupon` table
- `coupon_status` is set to `UNUSED`
- `coupon_claim_timestamp` is set to the current server time
- `coupon_hash` is auto-generated (UUID v4, unique per coupon via `CouponHashGenerator`, required `NOT NULL` by Supabase)

### Error Responses (`POST /api/coupons`)

| Code | Scenario | Message | Rule |
|------|----------|---------|------|
| 400  | `promotionId` missing or null | "The promotionId field is required." | — |
| 400  | `userId` included in request body | "El campo userId no debe enviarse en el cuerpo de la petición; el usuario se identifica mediante el token JWT." | APG-46 / Anti-spoofing |
| 400  | Malformed JSON or empty body | "El cuerpo de la petición es inválido o está vacío." | — |
| 401  | Missing, invalid, or expired Bearer token | "The Bearer token is missing. Send Authorization: Bearer <token>." / "The Bearer token is invalid or expired." | RN-18 |
| 404  | `userId` from JWT does not exist | "User not found." | — |
| 404  | `promotionId` does not exist | "Promotion not found." | — |
| 409  | `discount_status` is not `Active` | "This promotion is no longer available." | RN-10 |
| 409  | `discount_start_timestamp` > current time | "This promotion is not active yet." | RN-11 |
| 409  | `discount_end_timestamp` < current time | "This promotion has expired." | RN-12 |
| 409  | `UNUSED` coupon already exists for user+discount | "This promotion is already associated with the customer profile." | RN-13 |

### No-Modification Guarantee

When any error response is returned, the database state remains unchanged. No coupon is created, no hash is generated, and no timestamp is written.

### Authorization

Protected — requires `Authorization: Bearer <token>` header containing a valid signed HS256 JWT token issued by `POST /api/auth/login` (or `TEST_AUTH_TOKEN` in local test environments). The claiming user ID is derived exclusively from the authenticated principal in `SecurityContext`.

### Business Rules

| Rule  | Description |
|-------|-------------|
| RN-10 | Only promotions with status `Active` can be claimed. |
| RN-11 | A promotion whose start date is in the future cannot be claimed yet. |
| RN-12 | A promotion past its end date cannot be claimed. |
| RN-13 | A user cannot have more than one `UNUSED` coupon for the same promotion. |

### QA Cross-Reference

| Test Case | Scenario | Expected | Status |
|-----------|----------|----------|--------|
| GC-01 | Valid JWT + `promotionId`, active promotion | 201 Created with `couponHash` and `UNUSED` status | Automated |
| GC-01b | Valid JWT + `userId` (even matching JWT) + `promotionId` | 400 Bad Request (`userId` prohibited in body per APG-46) | Automated |
| GC-02 | Non-existent `userId` in auth context | 404 Not Found | Automated |
| GC-03 | Non-existent `promotionId` | 404 Not Found | Automated |
| GC-04 | Promotion with status `Finished` or `Suspended` | 409 Conflict | Automated |
| GC-05 | Promotion not started yet | 409 Conflict | Automated |
| GC-06 | Promotion already expired | 409 Conflict | Automated |
| GC-07 | Duplicate claim (`UNUSED` coupon already exists) | 409 Conflict | Automated |
| GC-08 | Missing `promotionId` or empty request body | 400 Bad Request | Automated |
| GC-09 | `couponHash` is unique UUID v4 format | Validate format | Automated |
| GC-10 | Unauthenticated request without Bearer token | 401 Unauthorized | Automated |

### Data Model Dependencies

This contract operates on:
- `coupon` (`coupon_id`, `user_id`, `discount_id`, `coupon_status`, `coupon_hash`, `coupon_claim_timestamp`, `coupon_redemption_timestamp`)
- `discounts` (`discount_id`, `discount_status`, `discount_start_timestamp`, `discount_end_timestamp`)
- `users` (`user_id`)

---

## GET /api/coupons/{couponHash}/qr (Alias: `/api/cupones/{couponHash}/qr`)

**Jira Subtask:** [BE] APG-63 · [INT/BE] APG-81
**Traceability:** APG-7 · RF-02 · APG-35 · AUTH-03

### Description

Generates on the fly (in memory) a scannable `300x300` PNG QR code image for a coupon resolved by its unique `couponHash` (UUID v4) belonging to the authenticated customer. The QR payload contains **exclusively** the persisted `coupon_hash` — no sequential IDs (`couponId`, `userId`, `discountId`) and no personal data are embedded, and no database columns or entity fields are added.

> **Compatibility Policy (APG-81):** The legacy numeric route `GET /api/coupons/{couponId}/qr` (and `/api/cupones/{couponId}/qr`) is retained as a **deprecated backward-compatible alias**. It remains protected by JWT authentication and strict coupon ownership verification (`coupon.user_id == authenticatedUserId`), delegating to the same QR generation service without exposing unauthorized data.

### Endpoints Summary

| Method | Route | Status | Description |
|--------|-------|--------|-------------|
| `GET` | `/api/coupons/{couponHash}/qr` | **Canonical (MVP)** | Generates PNG QR resolved by UUID `couponHash` (alias: `/api/cupones/{couponHash}/qr`). |
| `GET` | `/api/coupons/{couponId}/qr` | *Deprecated Alias* | Backward-compatible alias resolved by numeric `couponId` (alias: `/api/cupones/{couponId}/qr`). |

### Request Headers

- `Authorization: Bearer <JWT>` (required)

*(In local test environments using `TEST_AUTH_TOKEN`, `X-User-Id: <userId>` identifies the caller.)*

### Path Parameters (Canonical)

| Parameter | Type | Required | Constraints |
|-----------|------|----------|-------------|
| `couponHash` | String (UUID v4) | Yes | 36-character valid UUID (`xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx`) identifying the customer's coupon |

### Success Response

**HTTP 200 OK**

- **Headers:**
  - `Content-Type: image/png`
  - `Cache-Control: no-store`
- **Body:** Binary PNG image (`300x300` px) whose decoded QR text equals `coupon.coupon_hash` (e.g. `a3f1b2c4-d5e6-7890-abcd-ef1234567890`).

### Error Responses (`GET /api/coupons/{couponHash}/qr`)

| Code | Scenario | Content-Type | Message |
|------|----------|--------------|---------|
| 400 | Invalid `couponHash` format (not a valid UUID) | `application/json` | "The couponHash must be a valid UUID." |
| 401 | Missing, invalid, or expired Bearer token / unidentified caller | `application/json` | "The Bearer token is missing. Send Authorization: Bearer <token>." / "The Bearer token is invalid or expired." / "Could not identify the authenticated user." |
| 403 | Authenticated user does not own the requested coupon | `application/json` | "Acceso denegado: no tiene permiso para consultar el QR de este cupón." |
| 404 | `couponHash` does not exist | `application/json` | "Coupon not found." |

### Security & Privacy Guarantees

- Only the coupon owner (`coupon.user_id == authenticatedUserId`) can retrieve the QR image (`403 Forbidden` otherwise).
- The encoded QR string contains solely `coupon_hash` — never `coupon_id`, `user_id`, email, or personal metadata.
- No binary image or image URL is persisted in `coupon`; generation occurs ephemerally in memory via ZXing.

### QA Cross-Reference (`APG-63` / `APG-81`)

| Test Case | Scenario | Expected | Status |
|-----------|----------|----------|--------|
| QR-01 | Valid JWT owner requests `GET /api/coupons/{couponHash}/qr` | 200 OK (`image/png`, `Cache-Control: no-store`); ZXing decodes exact `coupon_hash` | Automated |
| QR-02 | Valid JWT owner requests alias `GET /api/cupones/{couponHash}/qr` | 200 OK (`image/png`); ZXing decodes exact `coupon_hash` | Automated |
| QR-03 | Missing, tampered, or unidentified Bearer token | 401 Unauthorized (`application/json`) | Automated |
| QR-04 | Authenticated user requests a coupon owned by another user | 403 Forbidden (`application/json`) | Automated |
| QR-05 | Non-existent valid UUID `couponHash` | 404 Not Found (`application/json`) | Automated |
| QR-06 | Malformed `couponHash` (non-UUID string such as `invalid-hash`) | 400 Bad Request (`application/json`) | Automated |
| QR-07 | Legacy numeric alias `GET /api/coupons/{couponId}/qr` by owner | 200 OK (`image/png`) backward-compatible response | Automated |
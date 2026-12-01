# EncuentraTuChollo.com - Fullstack Travel Platform

Plataforma fullstack para una agencia de viajes moderna: catálogo de destinos, hoteles con enlaces reales de reserva, paneles Admin/SuperAdmin, autenticación JWT, carga de imágenes, PostgreSQL y buscador inteligente con fallback local Y PROTOCOLO MCP.

> Proyecto creado como demo profesional de portfolio. La aplicación no procesa pagos dentro de la plataforma: las reservas se completan mediante enlaces externos reales, principalmente Booking.

## Demo

- Live demo: `añade aqui la URL cuando la despliegues`
- API docs local: `http://localhost:8080/swagger-ui/index.html`
- Frontend local: `http://localhost:3001`
- Backend local: `http://localhost:8080`

### Demo Credentials

Usa estas credenciales solo en un entorno demo/resetable, nunca en producción real.

| Role | Email | Password | Access |
| --- | --- | --- | --- |
| Admin | `admin@encuentratuchollo.com` | `Admin123!` | Destinos, hoteles y usuarios sin privilegios SuperAdmin |
| SuperAdmin | `superadmin@encuentratuchollo.com` | `SuperAdmin123!` | Gestión completa con reglas protegidas |

## Highlights

- Vue 3 + Vuetify responsive UI, adaptada a móvil, tablet y escritorio.
- Kotlin + Spring Boot REST API.
- PostgreSQL como base de datos principal.
- JWT authentication con roles `USER`, `ADMIN` y `SUPER_ADMIN`.
- Panel Admin para gestionar destinos, hoteles e imágenes.
- Panel SuperAdmin con permisos avanzados y protección de cuentas críticas.
- Carga real de imágenes vía multipart upload.
- Enlaces externos de reserva hacia Booking.
- Buscador inteligente con OpenAI y fallback local si la API no está disponible.
- Paginación, caché frontend y endpoints optimizados.
- Reglas de negocio protegidas también en backend, no solo en la UI.

## Booking And Reservations

La web muestra hoteles y destinos reales o curados por el administrador. Cada hotel puede tener un `externalUrl` que apunta a Booking u otro proveedor externo.

El flujo es:

1. El usuario explora destinos y hoteles dentro de EncuentraTuChollo.com.
2. Pulsa **Acceder** en un hotel.
3. La app abre el enlace real externo de reserva.
4. La reserva, disponibilidad, pago y confirmación final se realizan en Booking o en el proveedor configurado.

Esto mantiene la demo honesta y profesional: la plataforma actúa como escaparate, recomendador y panel de gestión, mientras que la transacción queda delegada en un proveedor especializado.

## Screenshots

Cuando publiques el repo, añade capturas en `docs/screenshots/` y enlázalas aquí:

- Home responsive.
- Catálogo de destinos.
- Hoteles por destino.
- Detalle de hotel con enlace externo.
- Login y registro.
- Panel Admin.
- Panel SuperAdmin.
- Buscador IA.

## Architecture

```text
Frontend: Vue 3 + Vuetify + Vite
        |
        | Axios + JWT
        v
Backend: Kotlin + Spring Boot + Spring Security
        |
        | Spring Data JPA
        v
Database: PostgreSQL

External services:
- OpenAI API for intelligent search, with local fallback
- Booking/external URLs for final reservations
- Wikimedia/Wikipedia image fallback for destination images
```

## Tech Stack

### Frontend

- Vue 3
- Vuetify
- Vite
- TypeScript
- Axios
- Typed routes

### Backend

- Kotlin
- Spring Boot
- Spring Security
- Spring Data JPA
- PostgreSQL
- JWT
- OpenAPI/Swagger
- JUnit 5

## Main Features

### Public/User Flow

- Responsive homepage.
- Browse destinations grouped by country.
- View hotels for a destination.
- Open real external booking links.
- Login/register.
- AI-powered search with fallback.

### Admin Flow

- Create, update and delete destinations.
- Create, update and delete hotels.
- Upload and persist images.
- Manage regular users.
- Cannot edit `SUPER_ADMIN` users.
- Cannot create or assign `SUPER_ADMIN` role.
- Cannot delete users.

### SuperAdmin Flow

- Full admin access.
- Create and assign roles.
- Manage users with protected rules.
- Cannot delete `SUPER_ADMIN` accounts.
- Cannot delete their own account.

## Security Notes

- JWT-based authentication.
- Backend enforces role permissions. The UI only hides actions for better UX; security does not rely on frontend checks.
- Uploaded files are validated as images before being persisted.
- `JWT_SECRET` and database credentials must be provided through environment variables.
- `OPENAI_API_KEY` is required for the intelligent search endpoint. Missing OpenAI or MCP connectivity returns an explicit retryable `503`; it never masquerades as an AI result.
- Do not publish your real `.env` file.

## Getting Started

### Requirements

- Java 21 (recommended through `JAVA_HOME`)
- Node.js 20+
- PostgreSQL
- Gradle wrapper included in the repository

### Backend Setup

Create a local environment file from the example:

```bash
cp .env.example .env
```

Configure at least:

```env
DATABASE_URL=jdbc:postgresql://localhost:5432/agencia_db
DATABASE_USERNAME=postgres
DATABASE_PASSWORD=change-me
JWT_SECRET=change-me-base64-64-bytes
RECOMMENDATIONS_AI_ENABLED=true
OPENAI_API_KEY=your-real-key
CORS_ALLOWED_ORIGINS=http://localhost:3001
FILE_STORAGE_PATH=./storage
```

### Recommendation Modes

The intelligent search always uses active destinations stored in PostgreSQL. It never creates destinations, prices, hotels or availability.

The intelligent endpoint requires Spring AI, OpenAI and the application's MCP client:

```env
RECOMMENDATIONS_AI_ENABLED=true
OPENAI_API_KEY=your-real-key
OPENAI_MODEL=gpt-4o-mini
OPENAI_MAX_TOKENS=500
```

The model receives MCP tool schemas instead of the complete catalog. It dynamically identifies destination, hotel, mixed or comparison intent and sequences the required tools. The backend returns `mode: "AI"` only after at least one MCP tool has executed and every selected identifier has appeared in that run's evidence. Missing configuration, provider errors, MCP failures, malformed responses and budget exhaustion return a retryable `503` with a safe reason code; there is no silent intelligent-search fallback.

### MCP Runtime

The backend contains a real MCP server and client using Spring AI 1.1.8 and Streamable HTTP:

- Server endpoint: `http://localhost:8080/mcp`
- Client connection: `MCP_SERVER_URL` (defaults to `http://localhost:8080`)
- Transport: MCP Streamable HTTP
- Initialization: deferred until Tomcat is ready, so the loopback client never blocks application startup
- Tool execution budget: six tool rounds and six tool executions by default, with hard caps of six rounds and eight executions
- Model output budget: configurable through `OPENAI_MAX_TOKENS`
- Usage telemetry: every model round is accumulated, including failures, with provider/model, provider request IDs, safe MCP summaries, tokens, estimated cost, duration and origin. `GET /admin/ai/diagnostics` and its UI tab are restricted to `SUPER_ADMIN`; prompts and API keys are never recorded.

The server exposes eight native, read-only tools with validated input and output schemas:

| Tool | Purpose | Important constraints |
| --- | --- | --- |
| `recommend_destinations` | Rank one to five destinations for an open travel request | Accepts structured average-cost bounds, currency, exact dates, preferences, exclusions, accessibility and pet requirements; unknown evidence never satisfies a hard restriction |
| `search_destinations` | Search the verified catalog by text, country and average-cost range | Average cost is catalog guidance, not a complete trip quotation |
| `get_destination` | Read verifiable details for one active destination | Returns only local catalog fields and explicit missing-value flags |
| `compare_destinations` | Compare two to five destination identifiers | Cheapest is reported only when comparable average costs exist; cheapest does not automatically mean best match |
| `search_hotels` | Search configured hotel providers for exact dates and travelers | Preserves `LIVE`, `PARTIAL` or `DEMO`; only live offers with explicit availability are marked verified for the requested dates |
| `search_catalog_hotels` | Search PostgreSQL hotel records by destination, nightly price, rating, amenities and location | Returns only records explicitly marked verified; legacy rows without provenance are excluded |
| `compare_hotels` | Compare two to five verified PostgreSQL hotel records | Rejects unverified records and never claims live price or availability |
| `list_flights` | List local flight references by destination, origin, price and stops | Always marks results as non-live, date-unmatched and without a verified currency |

Typical routing is dynamic: a general request uses `recommend_destinations`; an explicit catalog lookup uses `search_destinations`; comparison adds `compare_destinations`; exact hotel dates can add `search_hotels`; and a flight request can add `list_flights`. Identical repeated calls are blocked to prevent loops.

The tools return ranked MCP-specific evidence DTOs, not JPA entities, and expose no SQL, repository, write or administration operations. Missing values carry explicit availability flags instead of being presented as facts. A destination cannot leave the agent unless its identifier appeared in destination evidence during the same run. The MCP server does not republish callbacks discovered by its own client, preventing a loop in the same application.

Additional Streamable HTTP servers can be added under `spring.ai.mcp.client.streamable-http.connections`; Spring AI aggregates their tools through the same client provider. If `SERVER_PORT` changes, set `MCP_SERVER_URL` to the matching origin. The current `/mcp` route is intended for the loopback client and is unauthenticated, so deployments must not expose it to an untrusted network without an authentication layer or network restriction.

Run the backend:

```bash
./gradlew bootRun
```

Gradle uses the JDK that starts the wrapper and targets Java 21 without scanning every locally installed JDK. Set `JAVA_HOME` to a working JDK 21 before running the wrapper; no machine-specific Java path is stored in the project.

### Hotel Search Modes

`POST /hotels/search` accepts a destination, check-in/check-out dates, adults, child ages, rooms and currency. Without approved provider credentials it returns `mode: "DEMO"`; local prices remain clearly marked as estimates and availability is not claimed.

Booking.com live search uses the official Demand API `Search, look and redirect` flow. It requires a Managed Affiliate Partner contract, API token, affiliate ID and a Booking.com city ID for each enabled local destination:

```env
HOTEL_LIVE_SEARCH_ENABLED=true
BOOKING_DEMAND_ENABLED=true
BOOKING_DEMAND_API_KEY=your-token
BOOKING_DEMAND_AFFILIATE_ID=your-affiliate-id
BOOKING_DEMAND_DESTINATION_IDS=1:-2140479
BOOKING_DEMAND_BOOKER_COUNTRY=es
```

The destination mapping format is `localDestinationId:bookingCityId`, separated by commas. Credentials remain in the backend. Live results use Booking.com prices, availability, content, photos, ratings and HTTPS redirect URLs; provider failures fall back to DEMO without presenting local availability as verified.

### Frontend Setup

```bash
cd client/agencia-viajes-client
npm install
npm run dev -- --host
```

## Testing

### Backend Tests

Run the complete backend test suite:

```bash
./gradlew test
```

Run backend build without tests:

```bash
./gradlew build -x test
```

The current minimum tests cover important business rules:

- Duplicated usernames are rejected.
- User data is normalized and passwords are encoded before saving.
- `SUPER_ADMIN` accounts cannot be deleted.
- Local recommendations preserve geography, budget and interest constraints for the documented demo queries.
- Missing external-provider credentials activate DEMO mode without visible provider errors.
- Simulated model responses verify dynamic routing across all six MCP tools and multi-tool hotel, flight and comparison sequences without paid API calls.
- Agent tests reject destination IDs absent from MCP evidence and aggregate token usage across every simulated model round.

### Frontend Build Check

```bash
cd client/agencia-viajes-client
npm run build
```

This runs TypeScript checks and produces the production build.

## Useful API Endpoints

### Auth

- `POST /auth/login`
- `POST /auth/register`

### Destinations

- `GET /destinations`
- `GET /destinations?page=0&size=50`
- `GET /destinations/slug/{slug}`
- `POST /destinations`
- `PUT /destinations/{id}`
- `DELETE /destinations/{id}`

### Hotels

- `GET /hotels`
- `GET /hotels?page=0&size=50`
- `GET /destination/{id}/hotels`
- `POST /hotels`
- `PUT /hotels/{id}`
- `DELETE /hotels/{id}`

### Users

- `GET /users`
- `GET /users?page=0&size=50`
- `POST /users`
- `PUT /users/{id}`
- `DELETE /users/{id}`

### Uploads

- `POST /uploads/images`
- Public image access through `/storage/**`

### AI Search

- `GET /recommendations/search?query=playa barata`

The response preserves `destinations` and `explanation` and also reports:

- `mode`: `AI` or `DEMO`;
- `detectedFilters`: criteria extracted from the query;
- `reasonsByDestination`: evidence-based reasons keyed by destination ID;
- `limitations`: criteria detected but not represented reliably in the catalog.

## Deployment Notes

Recommended production setup:

- Backend deployed as a Spring Boot service.
- PostgreSQL managed database.
- Frontend deployed as static assets behind a CDN or web server.
- Storage path mounted as persistent volume for uploaded images.
- Environment variables configured in the hosting provider.
- Demo database reset periodically if you expose Admin/SuperAdmin credentials publicly.

## Portfolio Summary

This project demonstrates:

- Fullstack architecture.
- REST API design.
- Authentication and authorization.
- Role-based access control.
- Real database persistence.
- File uploads.
- External provider handoff for bookings.
- AI integration with graceful fallback.
- Responsive frontend implementation.
- Business-rule testing.

## Disclaimer

This is a portfolio/demo application. External booking links may point to real third-party booking pages, but availability, prices, payments and final reservations are handled outside this application by the corresponding provider.

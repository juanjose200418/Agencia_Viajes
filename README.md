# EncuentraTuChollo

Plataforma fullstack de viajes con un buscador inteligente basado en OpenAI, Spring AI y Model Context Protocol (MCP). El agente interpreta consultas en lenguaje natural y recomienda exclusivamente destinos y alojamientos activos del catálogo PostgreSQL.

El proyecto prioriza recomendaciones fundamentadas: el modelo no accede directamente a la base de datos y los identificadores que devuelve se validan contra la evidencia obtenida mediante herramientas MCP.

## Funcionalidades

- Búsqueda de viajes en lenguaje natural por presupuesto, ubicación y preferencias.
- Recomendaciones de destinos y hoteles activos del catálogo PostgreSQL.
- Alternativas similares cuando no existen coincidencias exactas, indicando requisitos cumplidos y diferencias.
- Validación de `destinationIds` y `hotelIds` frente a la evidencia MCP.
- Comparación de destinos y alojamientos del catálogo.
- Respuestas estructuradas con GPT-5.4-mini.
- Límites de rondas y ejecuciones MCP para controlar latencia y consumo de tokens.
- Registro de tokens, coste estimado, herramientas utilizadas y tiempos de respuesta.
- Autenticación JWT con roles `USER`, `ADMIN` y `SUPER_ADMIN`.
- Paneles de administración para usuarios, destinos, hoteles e imágenes.
- Historial de búsquedas, caché y gestión centralizada de errores.
- Interfaz responsive desarrollada con Vue 3 y Vuetify.

Los precios almacenados en el catálogo son orientativos. La búsqueda inteligente no afirma disponibilidad para fechas concretas ni consulta proveedores hoteleros externos.

## Arquitectura

```mermaid
flowchart LR
    U[Usuario] --> V[Vue 3 + TypeScript]
    V -->|REST + JWT| API[Spring Boot API]
    API --> RS[RecommendationService]
    RS --> A[TravelAgent]
    A -->|Structured output + tool calls| O[OpenAI GPT-5.4-mini]
    A --> MC[MCP Client]
    MC -->|Streamable HTTP| MS[MCP Server]
    MS --> T[TravelMcpTools]
    T --> S[Servicios y repositorios]
    S --> DB[(PostgreSQL)]
    A -->|Valida IDs con evidencia MCP| RS
```

### Flujo del buscador inteligente

1. `RecommendationService` recibe y normaliza la consulta.
2. `TravelAgent` detecta fechas, presupuesto, ubicación y preferencias sin inventar valores ausentes.
3. GPT-5.4-mini selecciona las herramientas MCP necesarias.
4. Las herramientas consultan destinos y hoteles activos en PostgreSQL.
5. MCP devuelve evidencia ordenada, requisitos cumplidos, diferencias y limitaciones.
6. El agente produce una respuesta estructurada con `destinationIds` y `hotelIds`.
7. El backend rechaza cualquier identificador que no estuviera presente en la evidencia MCP.
8. Los IDs validados se materializan nuevamente desde el catálogo activo antes de responder al frontend.

### Herramientas MCP

- `recommend_destinations`: recomendaciones abiertas según la consulta.
- `search_destinations`: búsqueda explícita por texto, país, ubicación o coste.
- `get_destination`: información de un destino identificado.
- `compare_destinations`: comparación de dos a cinco destinos.
- `search_catalog_hotels`: hoteles activos de PostgreSQL, con filtros de ubicación, precio y preferencias.
- `compare_hotels`: comparación de dos a cinco hoteles activos.
- `list_flights`: consulta del catálogo local de vuelos cuando se solicita expresamente.

## Tecnologías

### Backend

| Tecnología | Versión |
| --- | --- |
| Java | 21 |
| Kotlin | 1.9.24 |
| Spring Boot | 3.4.1 |
| Spring AI | 1.1.8 |
| Spring Security | 6.x, gestionado por Spring Boot |
| Hibernate ORM | 6.5.2.Final |
| PostgreSQL JDBC | 42.5.0 |
| Gradle | 8.8 mediante wrapper |
| springdoc OpenAPI | 2.7.0 |

### Frontend

| Tecnología | Versión |
| --- | --- |
| Vue | 3.5 |
| TypeScript | 5.4 |
| Vuetify | 3.6 |
| Pinia | 2.2 |
| Vite | 5.3 |
| Axios | 1.7 |
| Vitest | 2.1 |

### Inteligencia artificial

- OpenAI GPT-5.4-mini.
- Spring AI Chat Model.
- Model Context Protocol con transporte Streamable HTTP.
- Tool Calling y Structured Outputs.
- `reasoning_effort=none` para reducir latencia y consumo en la selección de herramientas.
- `max_completion_tokens` y presupuestos configurables de rondas y ejecuciones.

## Requisitos

- Java 21.
- PostgreSQL 14 o superior.
- Node.js 20 o superior.
- Una clave de OpenAI con acceso al modelo configurado.

No es necesario instalar Gradle globalmente; el repositorio incluye Gradle Wrapper.

## Instalación

1. Clona el repositorio:

```bash
git clone https://github.com/juanjose200418/Agencia_Viajes.git
cd Agencia_Viajes
```

2. Crea la base de datos PostgreSQL:

```sql
CREATE DATABASE agencia_db;
```

3. Crea tu configuración local a partir de la plantilla:

```bash
cp .env.example .env
```

4. Completa `.env` con credenciales propias. Nunca añadas este archivo a Git.

Variables principales:

| Variable | Descripción | Ejemplo seguro |
| --- | --- | --- |
| `DATABASE_URL` | URL JDBC de PostgreSQL | `jdbc:postgresql://localhost:5432/agencia_db` |
| `DATABASE_USERNAME` | Usuario de PostgreSQL | `postgres` |
| `DATABASE_PASSWORD` | Contraseña local | `change-me` |
| `OPENAI_API_KEY` | Clave de OpenAI | valor privado, sin ejemplo real |
| `OPENAI_MODEL` | Modelo de chat | `gpt-5.4-mini` |
| `OPENAI_MAX_TOKENS` | Máximo de tokens de salida | `1200` |
| `OPENAI_REASONING_EFFORT` | Esfuerzo de razonamiento | `none` |
| `JWT_SECRET` | Secreto de firma JWT | generado localmente |
| `MCP_SERVER_URL` | URL del servidor MCP integrado | `http://localhost:8080` |
| `CORS_ALLOWED_ORIGINS` | Orígenes frontend permitidos | `http://localhost:3000` |

Genera un secreto JWT con:

```bash
openssl rand -base64 64
```

5. Inicia el backend. `bootRun` carga automáticamente las variables de `.env`:

```bash
./gradlew bootRun
```

6. En otra terminal, instala e inicia el frontend:

```bash
cd client/agencia-viajes-client
npm ci
npm run dev
```

Servicios locales:

- API: `http://localhost:8080`
- Swagger UI: `http://localhost:8080/swagger-ui.html`
- MCP: `http://localhost:8080/mcp`
- Frontend: utiliza la URL indicada por Vite al iniciar el servidor.

## Pruebas

Backend, integración y MCP:

```bash
./gradlew test
```

Build completo del backend:

```bash
./gradlew build
```

Frontend:

```bash
cd client/agencia-viajes-client
npm test
npm run build
```

Las pruebas cubren, entre otros casos:

- Selección y combinación de herramientas MCP.
- Rechazo de destinos y hoteles ausentes de la evidencia MCP.
- Hoteles activos aunque todavía no estén verificados editorialmente.
- Registros históricos con `deleted=NULL`.
- Filtros de precio, ubicación y preferencias.
- Ranking de coincidencias exactas y alternativas similares.
- Límites de rondas, ejecuciones y llamadas repetidas.
- Autenticación, autorización y reglas administrativas.
- Estado y servicios principales del frontend.

## Seguridad

- `.env` y sus variantes locales están excluidos mediante `.gitignore`.
- `.env.example` contiene únicamente nombres de variables y placeholders.
- Las claves, contraseñas y secretos JWT se inyectan mediante variables de entorno.
- Las reglas de autorización se aplican en backend además de en la interfaz.
- No se incluyen credenciales predeterminadas de cuentas privilegiadas.
- Los logs del agente registran métricas y IDs de petición, pero no claves de API.

Para despliegues utiliza el gestor de secretos de la plataforma, rota las credenciales periódicamente y configura una base de datos independiente de desarrollo.

## Estructura

```text
.
├── client/agencia-viajes-client/    # SPA Vue 3
├── src/main/kotlin/com/example/
│   ├── config/                      # Seguridad, OpenAPI y configuración IA
│   ├── controller/                  # API REST
│   ├── mcp/                         # Herramientas y modelos MCP
│   ├── model/                       # Entidades y DTOs
│   ├── repository/                  # Repositorios Spring Data
│   ├── security/                    # JWT y filtros de autenticación
│   └── service/                     # Negocio, agente y telemetría
├── src/main/resources/              # Configuración de Spring Boot
├── src/test/                        # Pruebas backend e integración MCP
└── .github/workflows/               # Integración y entrega continua
```

## API y observabilidad

Swagger documenta los endpoints REST y el esquema de autenticación Bearer JWT. El diagnóstico administrativo de IA permite revisar:

- modelo utilizado;
- tokens de entrada, caché y salida;
- coste estimado cuando existe una tarifa conocida;
- herramientas MCP ejecutadas;
- duración de la búsqueda;
- resultado y código de error normalizado.

## CI/CD

GitHub Actions compila el backend con Java 21 y genera el artefacto ejecutable. El workflow puede publicar una imagen en GitHub Container Registry cuando se configuran los secretos requeridos por el repositorio.

El repositorio no incluye credenciales de despliegue. Configura los secretos exclusivamente desde `Settings > Secrets and variables > Actions`.

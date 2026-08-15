# AGENTS.md - GameEvalSys-Backend

## Project Overview

Game Evaluation System Backend — a scoring platform for managing project evaluations, reviewer groups, scoring standards, scoring records, statistics, and data export. Frontend repo: https://github.com/AleFlyX/GameEvalSys-Frontend

## Tech Stack

- Java 17 / Spring Boot 3.2.5 / Maven (mvnw)
- Spring Security (JWT + Redis session, stateless)
- MyBatis-Plus 3.5.5 + MyBatis 3.0.3 (annotation-based SQL, no XML mappers)
- MariaDB / MySQL (HikariCP connection pool)
- Redis 7+ (Lettuce) — token sessions, caching, online-user tracking
- JWT (jjwt 0.11.5), BCrypt password encoding
- Apache POI 4.1.2 (Excel export), Hutool 5.8.22, ip2region 3.3.7
- Lombok 1.18.30, Jackson (jsr310 for Java time)
- JaCoCo 0.8.11 (30% minimum line coverage)

## Package Structure

Base package: `com.eval.gameeval`

```
com.eval.gameeval/
  aspect/          — AOP: @LogRecord annotation + LogAspect
  config/          — CORS, Redis, Spring Security config
  controller/      — REST controllers (14)
  exception/       — GlobalExceptionHandler
  init/            — AdminInitializer, CacheMaintenanceScheduler
  interceptor/     — Token filter, 401/403/404 handlers
  logging/         — Custom Logback appender for recent warn/error
  mapper/          — MyBatis/MyBatis-Plus mapper interfaces (15)
  models/
    DTO/           — Request DTOs, grouped by domain
    VO/            — Response VOs
    entity/        — MyBatis entities (19)
    enums/         — UserRole, ProjectStatus enums
  security/        — JWT service, session store, current-user context
  service/         — Service interfaces + impl/
  util/            — Redis utils, cache utils, IP geolocation
```

## Architecture Conventions

### Layered Architecture

Request flow: Controller → Service (interface) → ServiceImpl → Mapper → DB

- Controllers handle HTTP concerns (validation, response wrapping)
- Services contain business logic, always behind interfaces
- Mappers are either MyBatis-Plus `BaseMapper<T>` or plain `@Mapper` with annotation SQL

### Unified Response Model

All endpoints return `ResponseVO<T>` with code/message/data. Use factory methods: `success()`, `error()`, `badRequest()`, `unauthorized()`, `forbidden()`, `notFound()`.

### Soft-Delete Pattern

Users and projects use `is_deleted` + `delete_token` (set to record ID on delete, allowing re-creation of same-name records).

### Caching Strategy

Redis keys defined in `RedisKeyUtil.java`. Key TTLs: token (4h/7d), standard (30-60min), project (5-60min), overview (varies), menu routes (60min per role). Null-value caching (5min) to prevent cache penetration. Cache maintenance via `CacheMaintenanceScheduler`.

### Security & Auth

- JWT access token (Bearer header) + refresh token (HttpOnly cookie)
- Roles: `super_admin`, `admin`, `scorer`, `normal` (prefixed `ROLE_` in Spring Security)
- SSE monitor endpoint accepts `accessToken` query param as fallback

### AOP Logging

Use `@LogRecord(value, module)` annotation for operation logging. Intercepted by `LogAspect`.

### Async Tasks

`@Async` services: `ProjectMaliciousRebuildTaskService`, `ProjectStatisticsSummaryRebuildService`.

## Build & Run

```bash
# Build
./mvnw clean package -DskipTests

# Run (dev)
./mvnw spring-boot:run

# Test
./mvnw test

# Verify (with JaCoCo coverage check)
./mvnw verify
```

## Configuration

- `application.yml` — active dev config
- `application.template.yml` — template for local dev (localhost:3306)
- `application-test.yml` — test profile (separate DB `gameeval_test`, Redis DB 1)
- `application-docker.yml` — Docker profile
- `application-lxc.yml` — LXC profile

Database schema: `deploy/shared/mariadb/01-schema.sql`
DB event scheduler (auto project status): `src/main/resources/db/sqlScheduler.sql`

## Coding Standards

- Entity classes: use `@TableName`, `@Data`, `@Accessors(chain=true)` from Lombok + MyBatis-Plus
- DTOs grouped by domain under `models/DTO/{Domain}/`
- VOs under `models/VO/`
- Mapper SQL: annotation-based only (`@Select`, `@Insert`, `@Update`, `@Delete`), no XML
- Redis key constants: all in `RedisKeyUtil.java` with TTL definitions
- ID strategy: auto-increment
- Field mapping: underscore (DB) to camelCase (Java), handled by MyBatis-Plus

## Testing

- Unit tests: `src/test/java/com/eval/gameeval/service/`
- Integration tests: `src/test/java/com/eval/gameeval/integration/` (require real DB + Redis)
- Test profile: `application-test.yml`
- JaCoCo enforces 30% minimum line coverage at `verify` phase

## Deployment

- Docker Compose (single-host): `deploy/docker-single/`
- LXC/Proxmox (multi-container): `deploy/lxc-multi-ct/`
- Both include backend + MariaDB 11.4 + Redis 7.2
- Redis init via one-shot container for app user creation

## Documentation

- `docs/project-logic-overview.md` — comprehensive logic walkthrough (start here)
- `docs/architectural-plan.md` / `architectural-plan-backend.md` — architecture plans
- `docs/refactor/` — refactoring changelogs
- `docs/redis/` — cache strategy, JWT session, online user plans
- `docs/monitoring/` — monitoring plans
- `docs/testing/` — integration test plan and reports

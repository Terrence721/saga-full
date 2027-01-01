# Developing

## Setup

```shell
./gradlew build
```

## Testing

```shell
./gradlew test
```

### Testing a specific service module

```shell
./gradlew :order-service:test
./gradlew :<module-name>:test
```

### Consolidated test report (all modules, one file)

Each module's own HTML report lives at `<module>/build/reports/tests/test/index.html`. To see every module's results merged into a single file instead:

```shell
./gradlew test --continue
./gradlew aggregateTestReport
```

Output: `build/reports/tests/aggregate/index.html`. Run as two separate commands, not one — `--continue` lets every module's tests run independently of one another, but if `aggregateTestReport` depended on the `test` tasks directly, a single failing module would block it from running at all (a failed dependency always prevents a dependent task from executing). Running it standalone means it always reflects whatever's currently on disk, pass or fail.

## Running against real Postgres + Kafka (Docker)

Tests use H2 (in-memory) and don't need this. To run a module against real infrastructure instead (e.g. `./gradlew :order-service:bootRun`), start the local stack:

```shell
docker compose up -d
```

`docker-compose.yml` has no `profiles:` key, so this brings up the whole stack — `postgres-db`, `kafka-broker` and all six service containers. For `bootRun`-style development against individual modules, name the infra services instead: `docker compose up -d postgres-db kafka-broker`. (`POSTGRES_PASSWORD` and `JWT_SECRET` are required either way — compose interpolates every service in the file, including ones you did not name, and both are declared `${VAR:?…}`.) A schema-init script (`docker/init-schemas.sql`) creates each service's Postgres schema automatically on first startup.

`postgres-db` maps to host port **5433**, not the standard 5432 — some dev machines already have another project's Postgres container bound to 5432. Activate the `postgres` profile and point at that port:

```shell
SPRING_PROFILES_ACTIVE=postgres DATABASE_PORT=5433 ./gradlew :order-service:bootRun
```

`kafka-broker` uses the standard `9092` and needs no override.

Tear down with `docker compose down` when done.

## Running the full stack (Docker)

Each service module has its own `Dockerfile` (six of them: multi-stage, `eclipse-temurin:25-jdk` to build, `eclipse-temurin:25-jre` to run). `docker-compose.yml` wires up all six alongside Postgres and Kafka - the whole saga, containerized:

```shell
docker compose up -d --build
```

This brings up `postgres-db`, `kafka-broker`, and all six services, in dependency order (each service waits on Postgres/Kafka's healthchecks before starting). The gateway is reachable at **`http://localhost:8090`**, not 8080 - this dev machine already has another project's proxy bound to 8080 (same reasoning as Postgres's 5433 remap above); the container's own internal port is still 8080, so this only affects host access. `reservation-service` is remapped the same way - host **`8184`**, container `8084`. `user-service` has no HTTP port - it's gRPC-only, published at host **`9090`** and reachable inside the compose network at `user-service:9090`.

`JWT_SECRET` defaults to `local-dev-secret-change-me` if unset (matching the non-Docker `bootRun` launch configs) - override it via a real environment variable or an `.env` file for anything beyond local use.

Each `Dockerfile` builds with the **repo root** as its context (`docker build -f order-service/Dockerfile .`), not its own directory - `settings.gradle.kts` `include()`s all six modules, and Gradle refuses to configure the build if any included module's directory doesn't physically exist, even for a module (like `order-service`) with zero actual dependency on the others.

Tear down with `docker compose down -v` when done (`-v` also drops Postgres's data volume, so schemas are recreated fresh next time).

## Running the frontend

The register/POS frontend (`frontend/`) is a Vite + React + TypeScript + Tailwind app, on Yarn 4 (`node-modules` linker) rather than npm:

```shell
cd frontend
yarn install
yarn dev
```

The dev server is pinned to **`http://localhost:5180`**, not Vite's default 5173 — some dev machines already run another project's Vite server there. It calls `api-gateway-service` directly (no separate backend-for-frontend), so the gateway needs to be running first, either via `./gradlew :api-gateway-service:bootRun` or the full Docker stack above.

The gateway's CORS config only allows one configured origin (`FRONTEND_ORIGIN`, defaulting to `http://localhost:5180`) — if you run the frontend dev server on a different port, set `FRONTEND_ORIGIN` to match when starting the gateway, or the browser's preflight requests will be rejected.

### Frontend tests

```shell
cd frontend
yarn test
```

Vitest + React Testing Library — a separate suite from the Gradle modules' own, run by CI's `Frontend` job rather than folded into the consolidated Java test report.

## Submitting pull requests

Please follow these steps to simplify review:

- Rebase your branch against the current `main`.
- Run `./gradlew build` to make sure the project still builds cleanly.
- Run the test suite before submitting.
- Add tests for any new functionality.

## Submitting bug reports

- Search existing issues on this repo before opening a new one.
- Include a small reproduction where possible.
- State the JDK version and OS in use.

## Submitting new features

- Keep each service's API surface small and concise.
- Open an issue describing the proposal before submitting a PR.

## Commit message guidelines

Commit messages follow a fixed format so history stays readable.

### Format

Each commit message has a header, an optional body, and an optional footer:

```text
<type>(<scope>): <subject>
<BLANK LINE>
<body>
<BLANK LINE>
<footer>
```

The header is mandatory; scope is optional. No line may exceed 100 characters.

Example:

```text
fix(order-service): avoid duplicate compensation event on retry
```

### Type

One of: `build`, `ci`, `docs`, `feat`, `fix`, `perf`, `refactor`, `style`, `test`.

### Scope

The service module affected, matching the module layout as it gets built out:

- **api-gateway-service**
- **order-service**
- **payment-service**
- **restaurant-service**
- **user-service**
- **user-contract**
- **frontend**

### Subject and body

Imperative, present tense ("change" not "changed"/"changes"), no capital letter or trailing period on the subject. The body explains motivation and contrasts with previous behavior.

### Footer

Reference closed issues and note breaking changes here, starting with `BREAKING CHANGE:`.

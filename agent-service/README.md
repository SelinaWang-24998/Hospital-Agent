# Hospital Agent Service

This is the independent Agent service in the same repository as the original
hospital backend.

## Current scope

- `GET /api/agent/health` checks that the Agent service is running.
- `GET /api/agent/integration/departments` proves the Agent-to-hospital HTTP
  boundary. It forwards the current user's `Authorization: Bearer <JWT>` to
  the original hospital backend and does not access the hospital database or
  Redis directly.

The LLM client, session state machine, tool registry, confirmation flow, and
appointment execution will be added incrementally after this boundary is
verified.

## Local run

```powershell
$env:HOSPITAL_BASE_URL = "https://localhost:8443"
mvn spring-boot:run
```

The service listens on `http://localhost:8090` by default.

When the hospital backend uses its local self-signed HTTPS certificate, the
Agent JVM must load its dedicated truststore before startup. Follow
[`docs/runbooks/local-agent-https-truststore.md`](../docs/runbooks/local-agent-https-truststore.md)
to create the truststore, configure IntelliJ or PowerShell, and verify the
Agent-to-hospital HTTPS boundary without disabling certificate validation.

## IntelliJ IDEA

Open the repository root (`Hospital-Agent`) and import the root `pom.xml` as
Maven. The root project contains two independent Maven modules: `backend` and
`agent-service`. Do not open `agent-service/src` as a plain Java folder.

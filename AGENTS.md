# Working on Wakeel

Rules for people and AI agents changing this repo. `RulesTest` enforces most of them; when it fails,
fix the code, not the rule or its allowlist.

## Boundaries
- The business always comes from the verified call token (`CallIdentity.business()`), never from a
  request field. Don't add `business_id` to a request message.
- Every gRPC method needs a rule in `security/MethodPolicy.kt` (scope, writes, needs a business).
  A method without one is refused.
- The agent role reaches scheduling data only through gRPC stubs (`grpc/Stubs.kt`) with a token.
  It may use the database only for conversations, messages and owner sign-in.
- Gemini is called only from `agent/GeminiPlanner.kt`, behind the `Planner` interface. Tests use
  `ScriptedPlanner`; never call a real model in tests.
- Money never moves. Refunds, fees and deposits are approvals the owner decides.

## HTTP
- Every controller is `@Secured`. Anonymous controllers are listed in `RulesTest` with a reason.
- Every `@Body` is `@Valid` with a `@Serdeable` data class whose fields carry constraints.
- Errors leave as `{"error": "..."}` (`http/Errors.kt`). Unexpected errors are logged and return a
  generic 500; never put exception messages or connection details in a response.
- State-changing calls from other sites are refused (`SameOriginFilter`).

## Data
- jOOQ DSL with the generated tables only; no SQL strings.
- Schema changes are new Flyway migrations (`db/src/main/resources/db/migration/V<n>__name.sql`),
  written to be safe to re-run (`IF NOT EXISTS`), then `./gradlew :db:jooqCodegen` and commit the
  generated code. CI fails if it is out of date.
- Store times as `timestamptz`; compute slots in the business's time zone.
- Demo and test data are made up. No real people or businesses.

## Before pushing
```bash
cd web && npm run build && cd ..
./gradlew build
```

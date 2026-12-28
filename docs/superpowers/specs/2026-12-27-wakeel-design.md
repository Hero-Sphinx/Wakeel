# Wakeel: design

**Intent.** Make the Wakeel README true: an AI front desk for appointment businesses that books,
reschedules and cancels from customer messages, works a waitlist, sends reminders and gives the owner
a daily summary. Anything that moves money waits for the owner. It is a portfolio piece that has to be
real, demoable and tested, built on the stack the README names.

**Decided by the user:** customers reach Wakeel through a web chat (no SMS or WhatsApp). Build all of it.

## Goals
- A customer opens `/b/<business>` and books, reschedules, cancels or joins the waitlist in chat.
- The owner signs in and sees today's bookings, the approval queue, the waitlist, the activity log and
  a daily summary, and can cancel bookings and approve or decline money requests.
- Freed slots go to the waitlist in order, by an emailed offer link that expires.
- Reminders go out the day before each appointment.

## Non-goals
- Taking payments. Approving a refund or fee records the decision; no money system is wired in.
- SMS, WhatsApp, staff apps, multi-location businesses.

## Anti-goals
- The model deciding anything the code can decide: hours, lengths, policies and conflicts are code.
- One business seeing another's clients. A double booking. A retried message booking twice.

## Approaches considered
1. **Separate Micronaut apps per service.** Most "microservice", but four build files, four images and
   four sets of config to keep in step, for little gain in a demo.
2. **One process, no gRPC.** Simplest, but drops the typed service boundary the README promises.
3. **One codebase, real gRPC boundary, two deployable roles (picked).** The scheduling, waitlist and
   notification services are gRPC services; the agent and the dashboard API call them only through gRPC
   clients. Locally one process runs both; in Kubernetes the same image runs as a `services` pod and an
   `agent` pod, and the smoke test goes through the cross-pod gRPC hop.

## Design
- **Modules:** `proto` (protobuf + gRPC stubs), `db` (Flyway migrations, committed jOOQ code generated
  from a migrated Postgres, CI checks it is current), `app` (Micronaut: gRPC services, agent, HTTP API,
  security, jobs), `web` (React + Vite, served by the app).
- **Tenancy and permissions:** no proto message carries a business id. Every gRPC call carries a signed,
  short-lived token naming one business and the actions allowed (`agent` scope: book, find, reschedule,
  cancel, waitlist, propose; `owner` scope adds owner actions). A server interceptor verifies it and every
  query filters on that business.
- **No double booking:** booking locks the staff row (`FOR UPDATE`), checks overlap, then inserts; a
  Postgres exclusion constraint on (staff, time range) backs it up. Each booking carries an idempotency
  key from the chat message, unique per business.
- **Agent:** Gemini function calling plans tool calls (at most 6 steps per message); tools are thin
  wrappers over gRPC calls. A scripted planner drives the evaluation suite. Reschedule and cancel need the
  booking code and the email it was made with.
- **Money:** a cancellation inside the policy window, a refund or a fee becomes an approval request.
  Only an owner can approve or decline, and that only records the decision.
- **Owner sign-in:** email + password (bcrypt), JWT in an HttpOnly cookie, every controller `@Secured`.
- **Notifications:** an outbox table; SMTP when configured, the log otherwise.
- **Audit:** every tool call and owner action, with inputs and result.
- **CI:** Gradle build and tests (unit, integration on embedded Postgres, evals, architecture rules),
  jOOQ-is-current check, web typecheck and build, Docker image, kind deploy + smoke test, Terraform
  validate (GKE + Cloud SQL, never applied from CI).

## Left to the builder
Exact UI layout (emerald and gold, mobile first), seed data, policy defaults (24 h cancellation window,
2 h waitlist offers, reminders 24 h ahead).

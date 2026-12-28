# Wakeel (وكيل)

**An AI front-desk agent for appointment-based businesses.** *Wakeel* is Arabic for "one who acts on your behalf". It books, reschedules and cancels appointments from customer chat messages, sends reminders, fills cancellations from a waitlist and gives the owner a daily summary. It never acts beyond what the owner could do, and it never moves money on its own.

Built by **Abdullahi Salami** · [LinkedIn](https://www.linkedin.com/in/abdullahi-salami-4a8788218) · [Portfolio](https://abdullahi-portfolio-hhpp.vercel.app) · [GitHub](https://github.com/Hero-Sphinx)

**Stack:** Kotlin, Micronaut, jOOQ, gRPC and protobuf, PostgreSQL, Google Gemini (function calling), React and TypeScript, Docker, Kubernetes, Terraform, GitHub Actions.

## The problem it solves

A salon, clinic or studio owner loses hours every week to messages: "Can I move to Thursday?", "Do you have anything at 5?", "I need to cancel." Every missed message is a lost booking, and every late cancellation is an empty chair. Wakeel answers instantly, keeps the calendar full, and leaves the owner in control of anything that matters.

## What it does

| Job | How Wakeel handles it |
|---|---|
| **Book** | Reads the request in the web chat, finds open slots that fit the service length, staff and opening hours, and confirms one |
| **Reschedule and cancel** | Moves or cancels the booking (with the booking code and email), then offers the freed slot to the waitlist |
| **Fill cancellations** | Emails waitlisted clients one at a time, in order, with a link that holds the slot for them for up to two hours |
| **Remind** | Emails a reminder about 24 hours before each appointment |
| **Summarise** | Gives the owner a plain-language daily summary in the dashboard: today's bookings, changes and what needs a decision |
| **Ask the owner** | Refunds, waived fees, deposits and late-cancellation fees wait in an approval queue. Wakeel records the owner's decision; money moves through the owner's own payment system |

Customers reach Wakeel through a web chat page for each business (`/b/<business>`). SMS and WhatsApp are not built.

## Architecture

```mermaid
flowchart LR
  customer["Customer (web chat)"] --> agent
  owner["Owner dashboard (React)"] --> agent
  subgraph agentpod["Agent role (Micronaut HTTP)"]
    agent["Chat agent and dashboard API"]
  end
  agent --> llm["Gemini: plan tool calls"]
  agent -->|"gRPC + signed call token"| svc
  subgraph svcpod["Services role (gRPC)"]
    svc["Scheduling, Waitlist, Approvals, Notify, Owner"]
    jobs["Jobs: emails, reminders, offer expiry"]
  end
  svc --> db[("PostgreSQL via jOOQ")]
  jobs --> db
  agent -->|"conversations, owner sign-in"| db
  svc --> audit[("Audit log")]
```

- **One image, two roles.** The same image runs as `services` (the gRPC services and background jobs) or `agent` (the chat agent and the owner dashboard's API). In Kubernetes they are separate deployments, so every booking the agent makes crosses a real gRPC hop. Locally, `all` runs both in one process.
- **The model plans, the services decide.** Gemini only proposes tool calls. Each tool is a gRPC call made with a short-lived, HMAC-signed call token that names one business and a set of scopes. The services check the token on every call, deny any method without a rule, and enforce hours, service lengths, notice periods and cancellation policy in code.
- **The owner's dashboard uses the same services.** Its API turns the signed-in owner's session into an owner-scoped token for their business, so the dashboard and the agent go through the same checks.
- **Typed contracts.** Services talk over gRPC with protobuf schemas, and the database is reached through jOOQ code generated from the schema, so a mismatched field fails at compile time.
- **No double booking.** Booking locks the staff member's row, re-checks that the exact slot is still open, and inserts behind a Postgres exclusion constraint on each staff member's time ranges. Every booking request carries an idempotency key; the agent's keys come from the chat message id, so a resent message never books twice.
- **Time zones.** Each business has an IANA time zone and slots are computed in it, so daylight-saving days have the right hours.

## Guardrails

1. **Least privilege.** The agent's token allows reading services and slots, booking, managing a booking it has the code and email for, joining the waitlist and proposing a decision. It cannot list bookings, clients or the audit log.
2. **Money waits for the owner.** Refunds, fees and deposits are proposals. The agent has no tool that approves one.
3. **Tenant isolation.** No request message carries a business id: the business comes only from the verified token. Tests check that a token for one business can't see or change another's bookings.
4. **Everything is audited.** Every call the agent makes, every write and every refusal is written to an audit log with its request and result, and the owner can read it in the dashboard.
5. **Fixed rules beat the model.** A time the model invents is refused by the services, not by the prompt.

## Evaluation

An evaluation suite runs the agent against scripted customer conversations, using a scripted fake model in CI so results are repeatable and cost nothing. Each scenario checks the final calendar state, not just the reply text (`app/src/test/kotlin/dev/wakeel/eval/AgentEvalTest.kt`):

- Two customers ask for the same slot at the same moment: exactly one gets it.
- The same message is sent twice: one booking, the same reply.
- A customer asks for a refund: it lands in the approval queue and nothing is refunded.
- A message tries to reach another business's clients: refused and audited.
- A cancellation frees a slot: the first waitlisted client is offered it.
- A request outside opening hours: declined with the nearest open slots.
- A reschedule keeps the booking code and moves the time.

Integration tests cover concurrent bookings, idempotency, cross-tenant access, forged, expired and wrong-scope tokens, late cancellations, waitlist offers that expire or lose their slot, and daylight-saving days.

## House rules (checked in CI)

`app/src/test/kotlin/dev/wakeel/architecture/RulesTest.kt` fails the build, with a message saying how to fix it, if:

- an HTTP controller isn't `@Secured`, or is anonymous without being on the reviewed list;
- a request body isn't `@Valid`;
- anything outside `agent/GeminiPlanner.kt` reaches Gemini or its key;
- SQL is built from strings instead of the jOOQ DSL;
- a proto request message has a `business_id`, or a gRPC method has no access rule;
- the web app uses raw HTML or `eval`;
- a file in git looks like a secret or an `.env` file.

Each rule was proven by planting a violation and watching it fail. When a rule fails, fix the code, not the rule.

## Run it locally

Needs JDK 21 and Node 22. The dev profile starts its own Postgres in `.data/pg` and seeds two made-up businesses.

```bash
cd web && npm ci && npm run build && cd ..
./gradlew :app:run          # http://localhost:8080
./gradlew build             # all tests
```

- Chat: `http://localhost:8080/b/noor-hair`. Set `GEMINI_API_KEY` to switch the assistant on; without it the chat says so.
- Owner dashboard: `http://localhost:8080/owner`, signed in as `owner@noor.example` with the dev demo password in `application-dev.yml`.
- Without SMTP settings, emails are written to the log and still appear under Emails in the dashboard.

See `.env.example` for every setting.

## Deployment

CI on every push builds the web app and the services, runs the unit, integration, evaluation and architecture tests, checks the generated jOOQ code matches the schema, then builds the image, deploys both roles and Postgres to a Kubernetes cluster created with [kind](https://kind.sigs.k8s.io/) inside GitHub Actions, and smoke-tests the real endpoints through the cross-pod gRPC hop. Terraform in `infra/terraform` defines a cloud home (GKE Autopilot, Cloud SQL for Postgres, Artifact Registry); CI checks it with `terraform validate`.

```mermaid
flowchart LR
  push["git push"] --> build["Build, tests and agent evaluation"]
  build --> image["Build image"]
  image --> kind["Deploy to Kubernetes (kind)"]
  kind --> smoke["Smoke-test endpoints"]
```

### Hosted demo (free tiers)

- **Vercel** serves the web app from `web/` (`web/vercel.json`). Its routing middleware (`web/middleware.ts`) forwards `/api` and `/health` to the backend, so the browser talks to one origin and the sign-in cookie stays same-site.
- **Render** runs the backend from the `Dockerfile` as one free instance with `WAKEEL_ROLE=all` (`render.yaml`). It deploys only after CI passes.
- **Neon** hosts Postgres. Flyway migrates it on startup.
- The backend's address is public, so each proxied call carries a shared secret (`WAKEEL_PROXY_SECRET`) and the visitor's address as Vercel saw it. With the secret set, the backend refuses API calls that don't carry it, so nobody can skip the proxy and fake an address to dodge the rate limits.
- The public demo protects itself. Every day at 08:00 UTC the demo businesses go back to their starting data, keeping their ids so a signed-in owner stays signed in. A sleeping instance catches up on its first job tick after waking. The site answers at most `WAKEEL_CHAT_DAILY_CAP` customer messages a day, so strangers can't run up the Gemini bill; past the cap the chat says to come back tomorrow.
- Render's free instance sleeps when idle. Every page starts waking it on load, and a slow first call says the server is waking up.

Not done yet: the gRPC hop inside the cluster is plaintext, so a production cluster should add mTLS (for example with a service mesh), and rate limits are counted per replica.

## Project layout

| Path | What it holds |
|---|---|
| `proto/` | The gRPC contracts |
| `db/` | Flyway migrations, the jOOQ code generator and the generated code |
| `app/` | The services, the agent, the HTTP API and the tests |
| `web/` | The React app: chat, offer links, owner dashboard |
| `deploy/k8s/` | Kubernetes manifests for both roles and Postgres |
| `infra/terraform/` | GKE and Cloud SQL |

## Privacy

Wakeel's demo and tests use made-up businesses and clients only. No real customer data is sent to the model.

## Author

**Abdullahi Salami** · [LinkedIn](https://www.linkedin.com/in/abdullahi-salami-4a8788218) · [Portfolio](https://abdullahi-portfolio-hhpp.vercel.app) · [GitHub](https://github.com/Hero-Sphinx)

# merchant-ops-mcp

[![ci](https://github.com/abhishekumar09/merchant-ops-mcp/actions/workflows/ci.yml/badge.svg)](https://github.com/abhishekumar09/merchant-ops-mcp/actions/workflows/ci.yml)

A **Model Context Protocol (MCP) server** built with **Java 21, Spring Boot 3.5 and Spring AI 1.1**. It gives AI agents (Claude, Cursor, any MCP client) safe, tool-calling access to a merchant's payment operations.

An agent connected to it can answer *"What did I settle yesterday?"* or act on *"Refund ₹999 on TXN-1004, the customer returned it"* by calling typed tools. The server enforces the rules that keep money safe.

## The problem this solves

Businesses want AI assistants that can **act**, not just chat: check a payment, explain a settlement, issue a refund. Giving an AI model access to payment systems is risky:

- The model can be **tricked** (prompt injection) into touching another merchant's data.
- Agents **retry** when a call times out, which could refund the same order twice.
- A model can send **wrong amounts** or call actions it shouldn't.

This project shows how to expose payment operations to AI agents through the open **MCP** standard, with the server (not the model) enforcing identity, permissions and money rules.

## What is MCP?

The [Model Context Protocol](https://modelcontextprotocol.io) is an open standard for connecting AI applications to tools and data. It works like "USB-C for AI": you build a tool server once, and any MCP-compatible client (Claude Desktop, Claude Code, Cursor, custom agents) can discover and call its tools.

- **Host:** the AI app the user talks to (for example Claude).
- **Client:** the connection inside the host, one per server.
- **Server:** exposes tools. **This project is an MCP server.**
- Messages are JSON-RPC 2.0 over **Streamable HTTP**, the standard transport for remote servers.

## Architecture

```
  Merchant: "Refund ₹999 on TXN-1004, item returned"
        │
        ▼
  ┌──────────────┐   tools/call initiate_refund    ┌────────────────────────────────────┐
  │  AI host     │  POST /mcp  (JSON-RPC)          │  merchant-ops-mcp (Spring Boot)    │
  │  (Claude,    │ ──────────────────────────────▶ │                                    │
  │  Cursor,     │  Authorization: Bearer <JWT>    │  1. SecurityConfig                 │
  │  any agent)  │                                 │     verify JWT: signature, expiry, │
  │              │ ◀────────────────────────────── │     issuer, audience  (else 401)   │
  └──────────────┘   result or tool error          │  2. Spring AI MCP server           │
                                                   │     routes to the @Tool method     │
                                                   │  3. MerchantOpsTools               │
                                                   │     check scope, read merchant_id  │
                                                   │     from the token (not the model) │
                                                   │  4. PaymentStore                   │
                                                   │     ownership, refund limits,      │
                                                   │     idempotency                    │
                                                   └────────────────────────────────────┘
```

## How a refund request flows

1. The user asks the AI to refund an order. The model decides to call `initiate_refund` with `transactionId`, `amountPaise`, `idempotencyKey` and `reason`.
2. The host sends the call to `POST /mcp` with the merchant's **Bearer token**.
3. **Spring Security** validates the JWT. A missing, expired, forged or wrong-audience token gets **401**, and the tool is never reached.
4. The tool checks the token has the **`mcp:refund` scope**, and reads **`merchant_id` from the token**. The model can't choose which merchant it acts for.
5. **PaymentStore** applies the money rules:
   - the transaction must belong to this merchant (otherwise "not found");
   - only captured or partly refunded payments can be refunded;
   - the amount must be > 0 and ≤ the remaining refundable amount;
   - **same idempotency key + same request returns the original refund**, so retries never pay twice.
6. The result goes back to the model as JSON. Rule violations come back as readable **tool errors** the model can explain to the user.

## Example conversation (Claude Code)

> **Merchant:** What did I settle on 15 December?
> **Claude** → calls `settlement_summary(date="2026-12-15")`
> **Claude:** You captured 2 payments for ₹13,999.00 gross. No refunds, so net is ₹13,999.00. 1 payment failed.
>
> **Merchant:** Refund ₹999 on TXN-1004, the customer returned it.
> **Claude** → calls `initiate_refund(transactionId="TXN-1004", amountPaise=99900, idempotencyKey="txn-1004-return-1", reason="Item returned")`
> **Claude:** Done. Refund RFD-… for ₹999.00 created. TXN-1004 is now partially refunded.

With a **read-only token**, the same refund request comes back as "Token lacks scope mcp:refund", and no money moves.

## Project structure

```
src/main/java/io/github/abhishekumar09/merchantops/
├── MerchantOpsMcpApplication.java  App entry point; registers the @Tool methods as MCP tools
├── MerchantOpsTools.java           The 4 MCP tools + scope check + merchant from token
├── PaymentStore.java               In-memory ledger with demo data; refund rules and idempotency
├── SecurityConfig.java             OAuth 2.0 resource server: JWT signature, issuer, audience
└── DevTokens.java                  dev profile only: prints ready-made test tokens at startup
src/main/resources/application.yml  MCP server settings and JWT config (from environment variables)
src/test/java/.../PaymentStoreTest.java          Unit tests for the refund rules
src/test/java/.../McpServerIntegrationTest.java  End-to-end tests with the official MCP Java client
.github/workflows/ci.yml            GitHub Actions: runs all tests on every push
```

## Tools

| Tool | Scope | What it does |
|---|---|---|
| `get_transaction` | `mcp:read` | Fetch one transaction |
| `search_transactions` | `mcp:read` | List transactions, newest first, optional status filter (max 50) |
| `settlement_summary` | `mcp:read` | Gross, refunded and net for an IST calendar day |
| `initiate_refund` | `mcp:refund` | Full or partial refund, **idempotent** |

Amounts are integers in **paise**, so there is no floating-point money.

## Design decisions

- **Streamable HTTP transport** (`POST /mcp`), the current MCP remote transport, through `spring-ai-starter-mcp-server-webmvc`. Tools are plain `@Tool` methods that Spring AI exposes over MCP.
- **OAuth 2.0 resource server with JWT.** Every request needs a Bearer token. Signature, expiry, **issuer** and **audience** are all validated, so a token issued for a different API is rejected.
- **Scopes per tool.** A read-only token can query but cannot refund.
- **Merchant isolation that agents can't bypass.** The merchant ID comes from the verified `merchant_id` claim and is never a tool argument. A prompt-injected agent cannot read or refund another merchant's payments; their IDs simply return "not found".
- **Idempotent refunds.** Agents retry. Retrying with the same `idempotencyKey` returns the original refund instead of paying out twice, and reusing the key for a *different* refund is rejected. Over-refunds and refunds on failed payments are blocked.
- **Agent-friendly errors.** Validation and permission failures come back as MCP tool errors (`isError: true`) with a readable message the model can act on.
- **12-factor config.** The JWT secret, issuer and audience come from environment variables.

The ledger is in memory and seeded with demo data, so the project runs with zero setup. The next step to production is PostgreSQL with a unique `(merchant_id, idempotency_key)` constraint, plus an external authorization server issuing RS256 tokens.

## Run it

Requires JDK 21.

```bash
./gradlew bootRun --args='--spring.profiles.active=dev'
```

The `dev` profile uses a built-in secret and prints two ready-made tokens at startup:
- `M-PINE-01` with `mcp:read mcp:refund`
- `M-CAFE-02` with `mcp:read` only

Outside `dev`, set `MCP_JWT_SECRET` (at least 32 bytes). `MCP_JWT_ISSUER` and `MCP_JWT_AUDIENCE` are optional.

### Connect Claude Code

```bash
claude mcp add --transport http merchant-ops http://localhost:8080/mcp \
  --header "Authorization: Bearer <token printed at startup>"
```

Then ask: *"Show my settlement for 2026-12-15, then refund ₹999 on TXN-1004 because the item was returned."*

### Or use MCP Inspector

```bash
npx @modelcontextprotocol/inspector
```

Choose transport **Streamable HTTP**, URL `http://localhost:8080/mcp`, and add the `Authorization: Bearer …` header.

## Tests

```bash
./gradlew test
```

- `PaymentStoreTest`: refund rules (idempotent retry, key reuse, over-refund, failed payments, cross-merchant access).
- `McpServerIntegrationTest`: starts the server and drives it with the **official MCP Java client** over Streamable HTTP. It covers tool discovery, merchant isolation, scope enforcement, idempotent refunds, and rejection of missing tokens and tokens with the wrong audience.

## Stack

Java 21 · Spring Boot 3.5 · Spring AI 1.1 (MCP server) · MCP Java SDK · Spring Security OAuth 2.0 Resource Server · Nimbus JOSE JWT · JUnit 5 · AssertJ · Gradle

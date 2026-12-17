# Delivery Operations Suite — Module 01: Support Frontend

React 19 + TypeScript 6 + Vite 8 web application for **Delivery Operations Suite — Module 01 (Support & Bug Raising)**.

## Tech Stack

- **Framework:** React 19, TypeScript 6, Vite 8
- **HTTP Client:** Axios (`src/services/apiClient.ts`) with in-memory Bearer token, single-flight 401 refresh, and CSRF (`X-XSRF-TOKEN`) support
- **Icons:** `lucide-react`
- **Testing & Linting:** Vitest 5, React Testing Library, jsdom, Oxlint

## Folder Structure

```text
support-frontend/
├── public/                 # Static public SVG assets
├── src/
│   ├── assets/             # Imported images and SVGs
│   ├── components/
│   │   ├── common/         # Shared UI primitives (ModalDialog.tsx)
│   │   ├── layout/         # Application chrome (Header.tsx)
│   │   └── ticket/         # Ticket subviews (TicketAttachmentsView.tsx, TicketHistoryView.tsx)
│   ├── context/            # AuthContext.tsx
│   ├── hooks/              # Custom hooks (useAuth.ts)
│   ├── pages/              # Role-specific screens (login, requester, agent, resolver, admin)
│   ├── routes/             # AppRoutes.tsx & ProtectedRoute.tsx
│   ├── services/           # apiClient.ts, feature services, and api.ts facade
│   ├── styles/             # Global CSS (index.css)
│   ├── types/              # TypeScript domain & DTO interfaces (index.ts)
│   ├── utils/              # Auth and file helper utilities
│   ├── __tests__/          # Vitest unit & component tests
│   ├── App.tsx
│   ├── main.tsx
│   └── setupTests.ts
├── Dockerfile
├── nginx.conf
├── package.json
└── vite.config.ts
```

## Environment Variables

Copy `.env.example` to `.env` if you need to override the API base path:

```env
VITE_API_BASE_URL=/api/v1
```

In development (`npm run dev`), Vite serves on port `3000` and proxies `/api` and `/actuator` to `http://localhost:8080` (`vite.config.ts`). In Docker/production, Nginx (`nginx.conf`) proxies `/api/` and `/actuator/health` to the backend container.

## Key Capabilities

- **Role-Protected Routing:** `AppRoutes.tsx` and `ProtectedRoute.tsx` enforce role-scoped access across `REQUESTER`, `AGENT`, `RESOLVER`, and `ADMIN` views.
- **Per-User Jira Account Linking:** `Header.tsx` provides a Jira Account connection modal (`/api/v1/integrations/jira/connection/me`), `ResolverConsole.tsx` displays an unlinked-Jira prompt banner when disconnected, and `AdminConsole.tsx` surfaces a **Jira** status column (`Connected` / `Not Linked`) in the Members tab.
- **Single-Flight Auth & CSRF:** `services/apiClient.ts` injects in-memory Bearer tokens, echoes `XSRF-TOKEN` via `X-XSRF-TOKEN`, and serializes concurrent `401` token refreshes.

## Local Development & Verification

Verified suite status: **63 tests passing across 12 test files** (`npx tsc --noEmit`, `npm run lint` (`oxlint`), `npm test -- --run`, and `npm run build` clean).

```bash
# Install dependencies
npm ci

# Start local dev server (http://localhost:3000)
npm run dev

# Type-check
npx tsc --noEmit

# Lint
npm run lint

# Run unit & component tests (12 files / 63 tests)
npm test -- --run

# Build production bundle
npm run build
```

## Related Documentation

- [Root Overview & Docker Setup](../README.md)
- [REST API & Webhook Reference](../support-backend/docs/API_REFERENCE.md)

## Docker Build

```bash
docker build ./support-frontend
```

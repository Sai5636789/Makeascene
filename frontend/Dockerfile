# Frontend image: builds the Angular app, then serves the static output
# with nginx. The app calls relative /api/... URLs, so nginx proxies /api
# to the backend service (Compose service name `backend`); the STOMP
# client connects straight to the browser host's :8080/ws, which Compose
# publishes from the backend service.
#
# NOTE (2026-11-30, final verification): this file was missing — the
# Compose file already referenced it, so `docker compose up --build`
# would have failed on the frontend service. It is added here but could
# NOT be build-tested in the build VM (Docker is blocked there:
# `setns: operation not permitted`). The first `docker compose up
# --build` on Sai's Mac is the verification for it.
FROM node:22-alpine AS build
WORKDIR /build
COPY package.json package-lock.json ./
RUN npm ci
COPY . .
RUN npm run build

FROM nginx:alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /build/dist/scenemind/browser /usr/share/nginx/html
EXPOSE 80
CMD ["nginx", "-g", "daemon off;"]

# Multi-stage build: build the React app with Node, serve the static files with nginx.
#
# Base images are pinned to a patch release and its digest, so every build uses
# exactly the same images. To upgrade, update both the tag and the digest.

# ---- Build stage ----
FROM node:22.23.5-alpine@sha256:4e5e4d771c83a7427bf92fa7706b43a3bb0e0374ff2583319a4af2e46e05e694 AS build
WORKDIR /app

# Dependencies first, in their own layer, so code-only changes reuse the cache.
# npm ci installs exactly what package-lock.json lists.
COPY package.json package-lock.json ./
RUN npm ci

COPY . .
RUN npm run build

# ---- Runtime stage ----
FROM nginx:1.30.8-alpine@sha256:8eb04fe3b385090e9aa02961f77398ad09b6bf33ab07f6669a5bb7acce22c0d3

# Replaces nginx's default site: serves the build and proxies /api to the backend.
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html

EXPOSE 80

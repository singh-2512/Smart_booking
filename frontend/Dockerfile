# syntax=docker/dockerfile:1
# Local "production-like" frontend: static build served by nginx, which also proxies
# /api to the backend so the browser sees one origin, as CloudFront does in AWS (D-02).
# In AWS the same dist/ output is uploaded to S3 instead; this image is local-only.

FROM node:24.22.1-alpine AS build
WORKDIR /app
COPY package.json package-lock.json .npmrc ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-fund --no-audit
COPY . .
RUN npm run build

FROM nginx:1.30.6-alpine
# The published base image can lag Alpine security fixes (CI's image scan found brotli and curl
# CVEs fixed upstream). nginx stays pinned by the tag; only OS packages are brought up to date.
RUN apk upgrade --no-cache
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY security-headers.conf /etc/nginx/snippets/security-headers.conf
COPY --from=build /app/dist /usr/share/nginx/html
EXPOSE 8080

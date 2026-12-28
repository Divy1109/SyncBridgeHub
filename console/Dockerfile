# Console image (ADR-0021, C09 §2): the web build and the BFF in one container. Node 24 LTS runs the BFF's
# TypeScript directly (type stripping), so the runtime holds only production dependencies, the BFF source, the
# shared contracts and the built assets. No secrets: the host writes them to an env file the container reads.
# The web build is the same on every platform: run it natively on the CI runner, not under arm64 emulation.
FROM --platform=$BUILDPLATFORM public.ecr.aws/docker/library/node:24-bookworm-slim AS build
WORKDIR /src
COPY package.json package-lock.json ./
COPY web/package.json web/
COPY shared/package.json shared/
COPY bff/package.json bff/
RUN npm ci --no-audit --no-fund --ignore-scripts
COPY tsconfig.json ./
COPY shared shared
COPY web web
# vite.config.ts names the fixture plugin for `npm run dev`; the production build does not load it.
COPY fixtures fixtures
RUN npx vite build web

FROM public.ecr.aws/docker/library/node:24-bookworm-slim
# The base image can lag Debian's security fixes; take them at build time (as the hub image does).
RUN apt-get update && apt-get upgrade -y --no-install-recommends && rm -rf /var/lib/apt/lists/*
WORKDIR /app
ENV NODE_ENV=production
COPY package.json package-lock.json ./
COPY web/package.json web/
COPY shared/package.json shared/
COPY bff/package.json bff/
RUN npm ci --omit=dev --no-audit --no-fund --ignore-scripts && npm cache clean --force
COPY shared shared
COPY bff/src bff/src
COPY --from=build /src/web/dist web/dist
USER node
EXPOSE 8095
# 192 MB container limit (C09 §4): keep the heap well inside it.
CMD ["node", "--max-old-space-size=128", "bff/src/main.ts"]

FROM node:20-slim

WORKDIR /app

ENV NPM_CONFIG_REGISTRY=https://registry.npmmirror.com \
    NPM_CONFIG_CACHE=/tmp/npm-cache

COPY package.json ./
RUN npm install --omit=dev && npm cache clean --force 2>/dev/null || true

COPY server.mjs ./

EXPOSE 8090
CMD ["node", "server.mjs"]

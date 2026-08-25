# syntax=docker/dockerfile:1

FROM node:24-alpine AS build

WORKDIR /app/haozgpt-web
COPY haozgpt-web/package.json haozgpt-web/package-lock.json ./
COPY scripts/normalize-npm-lock-registry.mjs /tmp/normalize-npm-lock-registry.mjs
RUN node /tmp/normalize-npm-lock-registry.mjs package-lock.json package-lock.public.json \
    && mv package-lock.public.json package-lock.json \
    && npm ci --registry=https://registry.npmjs.org/
COPY haozgpt-web ./
COPY docs /app/docs
RUN npm run build

FROM nginx:1.28-alpine

RUN cat > /etc/nginx/conf.d/default.conf <<'EOF'
server {
    listen 80;
    server_name _;

    root /usr/share/nginx/html;
    index index.html;
    client_max_body_size 25m;

    location = /healthz {
        access_log off;
        add_header Content-Type text/plain;
        return 200 "ok\n";
    }

    location /api/ {
        proxy_pass http://backend:8080;
        proxy_http_version 1.1;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_set_header Connection "";
        proxy_request_buffering off;
        proxy_buffering off;
        proxy_cache off;
        proxy_read_timeout 610s;
        proxy_send_timeout 610s;
    }

    location / {
        try_files $uri $uri/ /index.html;
    }
}
EOF

COPY --from=build /app/haozgpt-web/dist /usr/share/nginx/html

EXPOSE 80

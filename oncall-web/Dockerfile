# 前端镜像：Vite 构建后交给 nginx 托管静态资源，并把 /api 与 /actuator 反代到后端。
# 构建（在 oncall-web 目录）：
#   docker build -t oncall-web:local .
# 注意：本文件构建时使用 oncall-web/.dockerignore 作为忽略规则。

# ---------- 构建阶段 ----------
FROM node:26.15.0-alpine AS build
WORKDIR /app

# 锁文件先落地，源码变动不会触发依赖层重建。
COPY package.json package-lock.json .npmrc* ./
RUN npm ci

COPY . .
# vite build 内部已执行 vue-tsc --noEmit，类型错误会直接中断构建。
RUN npm run build

# ---------- 运行阶段 ----------
FROM nginx:1.27-alpine AS runtime
COPY --from=build /app/dist /usr/share/nginx/html
COPY nginx.conf /etc/nginx/conf.d/default.conf
EXPOSE 80

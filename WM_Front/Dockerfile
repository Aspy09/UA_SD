# imagen pequeña de node, no hace falta instalar librerias (el servidor solo usa lo que trae node)
FROM node:20-alpine
WORKDIR /app
COPY package.json server.js ./
COPY public ./public

# API_CENTRAL: direccion de la api de la central (en railway se pone en Variables)
# PORT: puerto del front (railway lo pone solo)
ENV PORT=3000
EXPOSE 3000
CMD ["node", "server.js"]

// WM_Front: servidor web del panel de la release 2
// solo sirve la pagina. los datos los pide el navegador directamente a API_Central (la api rest de la central)
// configuracion por variables de entorno (nada fijo en el codigo):
//   API_CENTRAL: direccion de la api de la central, ej. https://wmcentral-production.up.railway.app
//   PORT:        puerto de este servidor (railway lo pone solo, si no 3000)
const http = require('http');
const fs = require('fs');
const path = require('path');

const PUERTO = process.env.PORT || 3000;
const API = (process.env.API_CENTRAL || '').replace(/\/$/, ''); // sin la barra del final

if (!API) {
    console.log('Falta la variable de entorno API_CENTRAL (ej. http://localhost:8080)');
    process.exit(1);
}

// la pagina se lee una vez al arrancar
const pagina = fs.readFileSync(path.join(__dirname, 'public', 'index.html'));

const servidor = http.createServer((pet, res) => {
    if (pet.method !== 'GET') {
        res.writeHead(405, { 'Content-Type': 'text/plain; charset=utf-8' });
        res.end('Solo GET');
        return;
    }
    if (pet.url === '/' || pet.url === '/index.html') {
        res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
        res.end(pagina);
    } else if (pet.url === '/config.js') {
        // asi la pagina sabe donde esta la api sin tenerla escrita dentro
        res.writeHead(200, { 'Content-Type': 'application/javascript; charset=utf-8' });
        res.end('window.API_CENTRAL = ' + JSON.stringify(API) + ';');
    } else {
        res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
        res.end('No encontrado');
    }
});

servidor.listen(PUERTO, () => {
    console.log('WM_Front en el puerto ' + PUERTO + ', datos de ' + API);
});

// Starts the pilot server. Data stays in server/data, which git ignores.
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { createApp } from './app.mjs';

const here = path.dirname(fileURLToPath(import.meta.url));
const port = Number(process.env.PORT ?? 8787);
const app = createApp({ dataDir: process.env.DATA_DIR ?? path.join(here, 'data') });
if (app.homes().length === 0) app.createHome('Pilot home');

app.server.on('error', (error) => {
  console.error(error.code === 'EADDRINUSE' ? `Port ${port} is already in use. Is the server already running?` : error);
  process.exit(1);
});
app.server.listen(port, '127.0.0.1', () => {
  console.log(`Parent Care is running on http://127.0.0.1:${port} (this computer only).`);
  for (const home of app.homes()) {
    console.log(`\n${home.name}`);
    console.log(`  Family page, works once, for 24 hours: http://127.0.0.1:${port}/#${app.issueCode(home.id, 'family').code}`);
    console.log(`  Tablet pairing code, works once, for 15 minutes: ${app.issueCode(home.id, 'device').code}`);
  }
  console.log('\nPress Ctrl+C to stop.');
});
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => app.close().then(() => process.exit(0)));

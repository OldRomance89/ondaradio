// Imposta la versione dell'app desktop (usato dal workflow di rilascio).
// Uso: node set-version.mjs <x.y.z>
import { readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const version = process.argv[2] ?? '';
if (!/^\d{1,3}\.\d{1,2}\.\d{1,2}$/.test(version)) {
  console.error(`Versione non valida: "${version}"`);
  process.exit(1);
}
const root = join(dirname(fileURLToPath(import.meta.url)), '..', 'src-tauri');

const confPath = join(root, 'tauri.conf.json');
const conf = JSON.parse(readFileSync(confPath, 'utf8'));
conf.version = version;
writeFileSync(confPath, `${JSON.stringify(conf, null, 2)}\n`);

const cargoPath = join(root, 'Cargo.toml');
const cargo = readFileSync(cargoPath, 'utf8');
const updated = cargo.replace(/^version = "[^"]*"$/m, `version = "${version}"`);
if (updated === cargo && !cargo.includes(`version = "${version}"`)) {
  console.error('Versione non trovata in Cargo.toml');
  process.exit(1);
}
writeFileSync(cargoPath, updated);
console.log(`Versione desktop impostata a ${version}`);

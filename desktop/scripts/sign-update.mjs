// Firma l'exe per l'aggiornamento automatico (usato solo dal workflow di rilascio).
// Uso: node sign-update.mjs <versione> <file.exe>   (chiave privata PEM in UPDATE_SIGNING_KEY)
// Scrive <file.exe>.sig con la firma Ed25519 (base64) di "OndaRadio|windows|<versione>|<sha256>".
import { createHash, createPrivateKey, createPublicKey, sign, verify } from 'node:crypto';
import { readFileSync, writeFileSync } from 'node:fs';

const [version, file] = process.argv.slice(2);
if (!/^\d{1,3}\.\d{1,2}\.\d{1,2}$/.test(version ?? '') || !file) {
  console.error('Uso: node sign-update.mjs <x.y.z> <file.exe>');
  process.exit(1);
}
const pem = process.env.UPDATE_SIGNING_KEY;
if (!pem) {
  console.error('Manca il secret UPDATE_SIGNING_KEY');
  process.exit(1);
}
const key = createPrivateKey(pem);

// La chiave del secret deve corrispondere a quella pubblica inserita nell'app
const appSource = readFileSync(new URL('../src-tauri/src/update.rs', import.meta.url), 'utf8');
const embedded = appSource.match(/UPDATE_PUBLIC_KEY: &str = "([^"]+)"/)?.[1];
const derived = createPublicKey(key).export({ format: 'der', type: 'spki' }).subarray(-32).toString('base64');
if (embedded !== derived) {
  console.error("La chiave UPDATE_SIGNING_KEY non corrisponde alla chiave pubblica dell'app");
  process.exit(1);
}
const exe = readFileSync(file);
const digest = createHash('sha256').update(exe).digest('hex');
const message = Buffer.from(`OndaRadio|windows|${version}|${digest}`);
const signature = sign(null, message, key);
// Controllo immediato con la chiave pubblica derivata
if (!verify(null, message, createPublicKey(key), signature)) {
  console.error('Verifica della firma fallita');
  process.exit(1);
}
writeFileSync(`${file}.sig`, signature.toString('base64'));
console.log(`Firmato ${file} (sha256 ${digest})`);

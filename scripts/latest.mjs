// Signs the setup file in release/ and writes release/latest.json, which the apps read to find updates.
// Usage: node scripts/latest.mjs "What's new in one sentence" "Yenilik, tek cümleyle"
// The signing key comes from the environment: TAURI_SIGNING_PRIVATE_KEY.
import { execFileSync } from "node:child_process";
import { existsSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";

const [en, tr] = process.argv.slice(2);
if (!en || !tr) throw new Error("Give the news in English and in Turkish.");
const { version } = JSON.parse(readFileSync("package.json", "utf8"));
const setup = join("release", `TKPlay_${version}_x64-setup.exe`);
if (!process.env.TAURI_SIGNING_PRIVATE_KEY) throw new Error("TAURI_SIGNING_PRIVATE_KEY is not set.");

execFileSync(process.execPath, ["node_modules/@tauri-apps/cli/tauri.js", "signer", "sign", "-p", "", setup], { stdio: "ignore" });
const signature = Buffer.from(readFileSync(`${setup}.sig`, "utf8"), "base64").toString("utf8");
rmSync(`${setup}.sig`);

const android = ["android", "android_32bit"].every((kind) => existsSync(join("release", `TKPlay_${version}_${kind}.apk`)));
writeFileSync(join("release", "latest.json"), JSON.stringify({ version, notes: { en, tr }, signature, android }, null, 2) + "\n");
console.log(`release/latest.json: ${version}, Android files: ${android ? "yes" : "no"}`);

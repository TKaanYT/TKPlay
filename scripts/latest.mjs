// Signs the setup file in release/ and writes release/latest.json, which the apps read to find updates.
// Usage: node scripts/latest.mjs "What's new in one sentence" "Yenilik, tek cümleyle"
// The signing key is outside the project, in ~/.tkplay-keys/updater.key.
import { execFileSync } from "node:child_process";
import { existsSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";

const [en, tr] = process.argv.slice(2);
if (!en || !tr) throw new Error("Give the news in English and in Turkish.");
const { version } = JSON.parse(readFileSync("package.json", "utf8"));
const setup = join("release", `TKPlay_${version}_x64-setup.exe`);
const key = join(homedir(), ".tkplay-keys", "updater.key");

execFileSync(process.execPath, ["node_modules/@tauri-apps/cli/tauri.js", "signer", "sign", "-f", key, "-p", "", setup], { stdio: "ignore" });
const signature = Buffer.from(readFileSync(`${setup}.sig`, "utf8"), "base64").toString("utf8");
rmSync(`${setup}.sig`);

const android = ["android", "android_32bit"].every((kind) => existsSync(join("release", `TKPlay_${version}_${kind}.apk`)));
writeFileSync(join("release", "latest.json"), JSON.stringify({ version, notes: { en, tr }, signature, android }, null, 2) + "\n");
console.log(`release/latest.json: ${version}, Android files: ${android ? "yes" : "no"}`);

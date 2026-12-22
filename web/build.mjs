// Builds the browser version into web/dist:   node web/build.mjs
//
// 1. compiles ../src + web/java to WebAssembly (and plain JavaScript as a
//    fallback) with TeaVM, which is downloaded once into web/.tools
// 2. copies web/site, with a version stamp so browsers never mix old and new files
import { execFile, execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { promisify } from "node:util";

const web = path.dirname(fileURLToPath(import.meta.url)), src = path.join(web, "..", "src");
const tools = path.join(web, ".tools"), work = path.join(tools, "work"), dist = path.join(web, "dist");
const TEAVM = "0.14.1";
const JARS = [
  ...["cli", "tooling", "core", "classlib", "interop", "jso", "jso-apis", "jso-impl", "platform", "metaprogramming-api", "metaprogramming-impl",
    "c-incremental", "devserver", ...["asm", "asm-analysis", "asm-commons", "asm-tree", "asm-util", "commons-cli", "commons-io", "hppc", "rhino"].map((n) => `relocated-libs-${n}`)]
    .map((n) => ["org/teavm", `teavm-${n}`, TEAVM]),
  ["joda-time", "joda-time", "2.12.2"], ["com/jcraft", "jzlib", "1.1.3"], ["com/google/code/gson", "gson", "2.8.9"],
];

function javaBin() {
  const dirs = [process.env.JAVA_HOME, ...["C:/Program Files/Java", "C:/Program Files/Eclipse Adoptium"].flatMap((d) => (fs.existsSync(d) ? fs.readdirSync(d).map((n) => path.join(d, n)) : []))];
  const home = dirs.find((d) => d && (fs.existsSync(path.join(d, "bin/javac.exe")) || fs.existsSync(path.join(d, "bin/javac"))));
  return home ? path.join(home, "bin") + path.sep : "";
}
const bin = javaBin();
const run = (cmd, args) => execFileSync(bin + cmd, args, { stdio: ["ignore", "pipe", "inherit"], encoding: "utf8" });

async function jar([group, name, version]) {
  const file = path.join(tools, "lib", `${name}-${version}.jar`);
  if (fs.existsSync(file)) return;
  const url = `https://repo1.maven.org/maven2/${group}/${name}/${version}/${name}-${version}.jar`;
  const [data, sum] = await Promise.all([fetch(url).then((r) => { if (!r.ok) throw new Error(`${r.status} ${url}`); return r.arrayBuffer(); }), fetch(`${url}.sha1`).then((r) => r.text())]);
  const buf = Buffer.from(data);
  if (createHash("sha1").update(buf).digest("hex") !== sum.trim().slice(0, 40)) throw new Error(`damaged download: ${url}`);
  fs.writeFileSync(file, buf);
}

fs.mkdirSync(path.join(tools, "lib"), { recursive: true });
fs.mkdirSync(work, { recursive: true });
fs.mkdirSync(dist, { recursive: true });
await Promise.all(JARS.map(jar));
const lib = path.join(tools, "lib", "*");

// web/java replaces same-named files of src (Helpers.java)
const own = fs.readdirSync(path.join(web, "java"));
const sources = [...fs.readdirSync(src).filter((f) => f.endsWith(".java") && !own.includes(f)).map((f) => path.join(src, f)), ...own.map((f) => path.join(web, "java", f))];
const classes = path.join(work, "classes");
const javaHash = createHash("sha256");
for (const f of [...sources, path.join(src, "openings.txt")]) javaHash.update(fs.readFileSync(f));
const stamp = path.join(work, "java.sha256"), now = javaHash.digest("hex");
if (!fs.existsSync(path.join(dist, "chess.wasm")) || !fs.existsSync(stamp) || fs.readFileSync(stamp, "utf8") !== now) {     // skip when no Java changed
fs.mkdirSync(classes, { recursive: true });
run("javac", ["--release", "11", "-Xlint:-options", "-encoding", "UTF-8", "-cp", lib, "-d", classes, ...sources]);

const sep = path.delimiter;
await Promise.all([["wasm-gc", "chess.wasm", []], ["js", "chess.js", ["--js-module-type", "es2015"]]].map(async ([target, file, extra]) => {
  const { stdout: log } = await promisify(execFile)(bin + "java", ["-Xmx1200m", "-cp", lib + sep + classes, "org.teavm.cli.TeaVMRunner", "-t", target, "-O", "3", "-m", ...extra, "-d", dist, "-f", file, "WebMain"]);
  if (/^ERROR/m.test(log) || !/successfully built/.test(log)) { console.error(log); process.exit(1); }
}));
execFileSync(bin + "jar", ["xf", path.join(tools, "lib", `teavm-core-${TEAVM}.jar`), "org/teavm/backend/wasm/wasm-gc-module-runtime.min.js"], { cwd: work });
fs.copyFileSync(path.join(work, "org/teavm/backend/wasm/wasm-gc-module-runtime.min.js"), path.join(dist, "chess-runtime.js"));

run("java", ["-cp", classes + sep + src, "NameIndex", path.join(dist, "names.txt")]);
fs.writeFileSync(stamp, now);
}
fs.copyFileSync(path.join(src, "book.txt"), path.join(dist, "book.txt"));

const site = fs.readdirSync(path.join(web, "site"));
const hash = createHash("sha256");
for (const f of site) hash.update(fs.readFileSync(path.join(web, "site", f)));
for (const f of ["chess.wasm", "chess.js", "names.txt", "book.txt"]) hash.update(fs.readFileSync(path.join(dist, f)));
const version = hash.digest("hex").slice(0, 10);
for (const f of site) fs.writeFileSync(path.join(dist, f), fs.readFileSync(path.join(web, "site", f), "utf8").replaceAll("__V__", version));
const size = fs.readdirSync(dist).reduce((n, f) => n + fs.statSync(path.join(dist, f)).size, 0);
console.log(`Built web/dist, version ${version}, ${Math.round(size / 1024)} KB in all`);

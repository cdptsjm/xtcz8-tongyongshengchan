// Overwrite latest release assets: node update_release.js <tag> <file1> [file2...]
const fs = require("fs");
const path = require("path");
const https = require("https");
const confFile = "D:/mindows/work/.github/config.json";
const c = JSON.parse(fs.readFileSync(confFile, "utf8"));
const owner = c.owner, repo = c.repo, token = process.env.GITHUB_TOKEN || c.token;
const tag = process.argv[2];
const files = process.argv.slice(3);
function req(method, host, p, headers, body) {
  return new Promise((res, rej) => {
    const r = https.request({ host, path: p, method, headers }, (x) => {
      let d = "";
      x.on("data", (k) => (d += k));
      x.on("end", () => res({ status: x.statusCode, body: d }));
    });
    r.on("error", rej);
    if (body) r.write(body);
    r.end();
  });
}
const auth = { Authorization: "Bearer " + token, "User-Agent": "z8sbf" };
(async () => {
  const rel = await req("GET", "api.github.com", `/repos/${owner}/${repo}/releases/tags/${tag}`, auth);
  if (rel.status !== 200) { console.log("get release failed", rel.status, rel.body.slice(0,200)); process.exit(1); }
  const data = JSON.parse(rel.body);
  for (const a of data.assets) {
    const d = await req("DELETE", "api.github.com", `/repos/${owner}/${repo}/releases/assets/${a.id}`, auth);
    console.log("deleted", a.name, d.status);
  }
  for (const f of files) {
    const name = path.basename(f);
    const buf = fs.readFileSync(f);
    const up = await new Promise((res, rej) => {
      const r = https.request({
        host: "uploads.github.com",
        path: `/repos/${owner}/${repo}/releases/${data.id}/assets?name=${encodeURIComponent(name)}`,
        method: "POST",
        headers: { ...auth, "Content-Type": "application/octet-stream", "Content-Length": buf.length },
      }, (x) => { let d=""; x.on("data",(k)=>(d+=k)); x.on("end",()=>res({status:x.statusCode,body:d})); });
      r.on("error", rej); r.write(buf); r.end();
    });
    console.log("uploaded", name, up.status);
  }
})();
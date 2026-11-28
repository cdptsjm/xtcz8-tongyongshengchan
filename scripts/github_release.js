// Create a GitHub release and upload assets.
// Usage: node --use-system-ca scripts/github_release.js <tag> <asset1> [asset2...]
const fs = require("fs");
const path = require("path");
const https = require("https");

function conf() {
  const f = "D:/mindows/work/.github/config.json";
  if (fs.existsSync(f)) {
    const c = JSON.parse(fs.readFileSync(f, "utf8"));
    return { owner: c.owner, repo: c.repo, token: process.env.GITHUB_TOKEN || c.token };
  }
  return { owner: process.env.GH_OWNER, repo: process.env.GH_REPO, token: process.env.GITHUB_TOKEN };
}

function req(method, host, p, headers, body) {
  return new Promise((resolve, reject) => {
    const r = https.request({ host, path: p, method, headers }, (x) => {
      let d = "";
      x.on("data", (c) => (d += c));
      x.on("end", () => resolve({ status: x.statusCode, body: d }));
    });
    r.on("error", reject);
    if (body) r.write(body);
    r.end();
  });
}

(async () => {
  const { owner, repo, token } = conf();
  const tag = process.argv[2] || "v3.0";
  const assets = process.argv.slice(3);
  if (!token) throw new Error("no token");
  let notesFile = path.join(__dirname, "..", "docs", "RELEASE_" + tag + ".md");
  if (!fs.existsSync(notesFile)) notesFile = path.join(__dirname, "..", "docs", "RELEASE_v3.0.md");
  const body = fs.existsSync(notesFile) ? fs.readFileSync(notesFile, "utf8") : "";
  const auth = { Authorization: "Bearer " + token, "User-Agent": "z8sbf" };

  const payload = JSON.stringify({ tag_name: tag, name: "Z8 StatusBarFix " + tag, body, draft: false, prerelease: false });
  const cr = await req("POST", "api.github.com", `/repos/${owner}/${repo}/releases`,
    Object.assign({ "Content-Type": "application/json", "Content-Length": Buffer.byteLength(payload) }, auth), payload);
  if (cr.status !== 201) { console.error("create failed", cr.status, cr.body.slice(0, 300)); process.exit(1); }
  const rel = JSON.parse(cr.body);
  console.log("release created:", rel.html_url);

  for (const a of assets) {
    const name = path.basename(a);
    const data = fs.readFileSync(a);
    const up = await req("POST", "uploads.github.com",
      `/repos/${owner}/${repo}/releases/${rel.id}/assets?name=${encodeURIComponent(name)}`,
      Object.assign({ "Content-Type": "application/octet-stream", "Content-Length": data.length }, auth), data);
    console.log(up.status === 201 ? "uploaded: " + name : "upload failed: " + name + " " + up.status + " " + up.body.slice(0, 200));
  }
})().catch((e) => { console.error(e.message); process.exit(1); });
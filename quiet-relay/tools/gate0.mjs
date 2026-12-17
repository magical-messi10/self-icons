import { timingSafeEqual, randomBytes, createCipheriv, createDecipheriv } from "node:crypto";
import { request } from "node:https";
import { performance } from "node:perf_hooks";
import { once } from "node:events";
import { createInterface } from "node:readline/promises";
import assert from "node:assert/strict";

const API = "https://api.day.app/push";
const chars = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz_-";
const routeShape = /^[A-Za-z0-9_-]{10,128}$/;
const keyShape = /^[!-~]{32}$/;
const nonceShape = /^[0-9A-Za-z_-]{12}$/;
function newDesktopNonce() {
  return "D" + Array.from(randomBytes(11), n => chars[n & 63]).join("");
}
function wire(deviceKey, secret, nonce, message) {
  if (!routeShape.test(deviceKey) || !keyShape.test(secret) || !nonceShape.test(nonce)) {
    throw new Error("Invalid local test configuration");
  }
  const bytes = Buffer.from(secret, "ascii");
  const json = Buffer.from(JSON.stringify({title: message.title, body: message.body}), "utf8");
  try {
    const cipher = createCipheriv("aes-256-gcm", bytes, nonce);
    const ciphertext = Buffer.concat([cipher.update(json), cipher.final(), cipher.getAuthTag()]).toString("base64");
    return JSON.stringify({device_key: deviceKey, ciphertext, iv: nonce});
  } finally { bytes.fill(0); json.fill(0); }
}
function selfTest() {
  const key = "0123456789ABCDEFGHIJKLMNOPQRSTUV", nonce = "A12345670000", dev = "fake_route_key_1234";
  const payload = {title: "无隐私测试", body: "合成样本 123456"};
  const expected = "RFDe2GfJ2n1I9jbnBhvOoAH8xZiICVVmsSd9MUd4+dsab1OLYOo+TZ8DakXEtB+n+Nagmr9Tg/I9K4BRI83niMS4i3Xyi6M3";
  const request = JSON.parse(wire(dev, key, nonce, payload));
  assert.deepEqual(Object.keys(request).sort(), ["ciphertext", "device_key", "iv"]);
  assert.equal(request.ciphertext, expected);
  const bytes = Buffer.from(request.ciphertext, "base64");
  function decrypt(data) {
    const decipher = createDecipheriv("aes-256-gcm", key, nonce);
    decipher.setAuthTag(data.subarray(-16));
    return Buffer.concat([decipher.update(data.subarray(0,-16)), decipher.final()]).toString();
  }
  assert.deepEqual(JSON.parse(decrypt(bytes)), payload);
  bytes[0] ^= 1;
  assert.throws(() => decrypt(bytes));
  assert.throws(() => wire("https://api.day.app/abc",key,nonce,payload));
  assert.throws(() => wire(dev,key,"fixed",payload));
  for (const a of Array.from({length:256}, newDesktopNonce)) assert.match(a,/^D[0-9A-Za-z_-]{11}$/);
  console.log("Gate 0 离线自检：格式、独立固定向量、认证篡改拒绝、外层字段与安全输入通过。未联网。");
}
async function ask(prompt) {
  const io = createInterface({input: process.stdin, output: process.stdout});
  try { return (await io.question(prompt)).trim(); } finally { io.close(); }
}
async function secret(prompt) {
  if (!process.stdin.isTTY || !process.stdout.isTTY) throw new Error("Live mode requires a trusted interactive local terminal");
  process.stdout.write(prompt);
  const input = [];
  process.stdin.setRawMode(true);
  process.stdin.resume();
  try {
    for (;;) {
      const [chunk] = await once(process.stdin, "data");
      for (const token of chunk) {
        if (token === 3 || token === 27) throw new Error("Cancelled");
        if (token === 13 || token === 10) { process.stdout.write("\n"); return Buffer.from(input).toString("ascii"); }
        if (token === 8 || token === 127) { if (input.length) { input.pop(); process.stdout.write("\b \b"); } continue; }
        if (token >= 33 && token <= 126 && input.length < 128) { input.push(token); process.stdout.write("*"); }
      }
    }
  } finally { input.fill(0); process.stdin.setRawMode(false); process.stdin.pause(); }
}
function send(json) {
  return new Promise(resolve => {
    const r = request(API, {
      method: "POST", headers: {"Content-Type": "application/json; charset=utf-8","Content-Length": Buffer.byteLength(json)},
      maxHeaderSize: 8192, rejectUnauthorized: true, signal: AbortSignal.timeout(12000)
    }, response => {
      let body = "";
      response.on("data", b => {
        if (body.length + b.length > 8192) { r.destroy(); return; }
        body += b.toString("utf8");
      });
      response.on("end", () => {
        try {
          const accepted = response.statusCode >= 200 && response.statusCode < 300 && JSON.parse(body).code === 200;
          resolve(accepted ? "accepted" : "rejected");
        } catch { resolve("uncertain"); }
      });
    });
    r.setTimeout(10000, () => r.destroy());
    r.on("error", () => resolve("uncertain"));
    r.end(json);
  });
}
async function live() {
  console.log("此流程只发送一条加密合成通知；不支持真实通知、明文或双发。所选设备需要自行配置 Bark AES256/GCM/noPadding。");
  const route = (await ask("A = Apple Watch 直推 / B = iPhone 接收：")).toUpperCase();
  const state = (await ask("L = iPhone 锁屏 / U = iPhone 解锁：")).toUpperCase();
  if (!["A","B"].includes(route) || !["L","U"].includes(state)) return console.log("未选择有效条件，没有发送。");
  let device = await secret("设备 Key（输入隐藏）：");
  let key = await secret("32 位内容密钥（输入隐藏）：");
  if (!routeShape.test(device) || !keyShape.test(key)) return console.log("格式不符，没有发送。");
  if ((await ask("确认向此目标发送合成加密测试？键入 SEND：")) !== "SEND") return console.log("未发送。");
  const token = randomBytes(4).toString("hex").toUpperCase();
  const text = "QR-" + route + state + "-" + token;
  let serialized = wire(device, key, newDesktopNonce(), {title:"Quiet Relay · 合成测试", body:text});
  device = ""; key = "";
  const start = performance.now();
  console.log("T0：已触发。看到通知时可按手机秒表圈时；HTTP 完成只是服务响应。");
  const response = await send(serialized);
  serialized = "";
  const t2 = Math.round(performance.now() - start);
  console.log("T2 请求 " + response + " · " + t2 + " ms。未自动重发。");
  if (response !== "accepted") return;
  const received = await ask("只填收到的合成编号（60 秒未收到按回车）：");
  const good = received.length === text.length && /^[A-Z0-9-]+$/.test(received) &&
    timingSafeEqual(Buffer.from(received), Buffer.from(text));
  const where = (await ask("出现在哪个设备：W=表 / P=手机 / B=两者 / N=没有：")).toUpperCase();
  const secs = await ask("自行记录的端到端秒数（不知道就留空）：");
  const ms = /^\d{1,3}(\.\d{1,3})?$/.test(secs) ? Number(secs) * 1000 : null;
  console.log(JSON.stringify({route, iphone:state, submitted:true, submissionMs:t2,
    matched:good, observed:["W","P","B","N"].includes(where) ? where : "N", displayMs:ms}, null, 2));
  console.log("该摘要不含 Key、内容密钥、消息原文或可用于推送的链接。");
}

try {
  if (process.argv.includes("--live")) await live();
  else selfTest();
} catch {
  process.exitCode = 1;
  console.error("已取消或出现本机错误。不会打印凭据、请求体或服务响应内容。");
}

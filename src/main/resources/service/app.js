"use strict";
// The page never builds markup from model text: everything goes in with textContent.
// EventSource cannot send a header, so the stream is read with fetch and the key stays in a header.
const el = (id) => document.getElementById(id);
let sessionId = null;

function setStatus(text) { el("status").textContent = text; }

function addEvent(name, data) {
  const li = document.createElement("li");
  li.textContent = name + " " + JSON.stringify(data);
  el("events").appendChild(li);
}

function handleFrame(frame) {
  let name = "";
  let data = "";
  for (const line of frame.split("\n")) {
    if (line.startsWith("event: ")) { name = line.slice(7); }
    else if (line.startsWith("data: ")) { data = line.slice(6); }
  }
  if (!name) { return; }
  const parsed = JSON.parse(data);
  if (name === "text") { el("answer").textContent += parsed.chunk; }
  else if (name === "error") { setStatus(parsed.message); }
  else { addEvent(name, parsed); }
}

async function api(path, init) {
  const headers = { "X-Api-Key": el("key").value, "Content-Type": "application/json" };
  return fetch(path, { ...init, headers });
}

async function ensureSession() {
  if (sessionId) { return true; }
  const res = await api("/sessions", { method: "POST" });
  if (!res.ok) { setStatus("Could not start a session (" + res.status + ")"); return false; }
  sessionId = (await res.json()).id;
  return true;
}

async function send(event) {
  event.preventDefault();
  el("answer").textContent = "";
  el("events").textContent = "";
  setStatus("Working");
  el("send").disabled = true;
  el("cancel").disabled = false;
  try {
    if (!(await ensureSession())) { return; }
    const res = await api("/sessions/" + sessionId + "/messages",
      { method: "POST", body: JSON.stringify({ text: el("text").value }) });
    if (!res.ok) { setStatus("The server said " + res.status); return; }
    const reader = res.body.getReader();
    const decoder = new TextDecoder();
    let buffer = "";
    for (;;) {
      const { value, done } = await reader.read();
      if (done) { break; }
      buffer += decoder.decode(value, { stream: true });
      let cut;
      while ((cut = buffer.indexOf("\n\n")) >= 0) {
        handleFrame(buffer.slice(0, cut));
        buffer = buffer.slice(cut + 2);
      }
    }
    if (el("status").textContent === "Working") { setStatus("Done"); }
  } catch (e) {
    setStatus("The connection failed");
  } finally {
    el("send").disabled = false;
    el("cancel").disabled = true;
  }
}

async function cancel() {
  if (sessionId) { await api("/sessions/" + sessionId + "/cancel", { method: "POST" }); }
}

el("chat").addEventListener("submit", send);
el("cancel").addEventListener("click", cancel);

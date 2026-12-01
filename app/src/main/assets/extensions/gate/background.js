"use strict";

/*
 * Netzwerk-Routing für ArchiveGate. Die App sendet die aktive Route über Native Messaging.
 *
 * Fail-closed: Bis die App eine Route geschickt hat, wird JEDE Anfrage blockiert.
 * So kann beim Start nichts über die normale Verbindung abfließen, bevor die App
 * (z. B. Tor) bereit ist. Bricht die Verbindung zur App ab, gilt wieder "block".
 */
let route = { type: "block", reason: "startup" };
let port = null;

function send(msg) {
  try {
    if (port) port.postMessage(msg);
  } catch (e) {
    // Port gerade weg – Meldung ist nicht kritisch.
  }
}

function connect() {
  port = browser.runtime.connectNative("archivegate");
  port.onMessage.addListener((msg) => {
    if (msg && msg.type === "setRoute") {
      route = msg.route;
      send({ type: "routeApplied", seq: msg.seq, route: route.type });
    }
  });
  port.onDisconnect.addListener(() => {
    port = null;
    route = { type: "block", reason: "disconnected" };
    // Die App registriert ihren Delegate evtl. erst nach dem Start der Erweiterung.
    setTimeout(connect, 500);
  });
  send({ type: "ready" });
  if (webrtcResult) send({ type: "webrtc", result: webrtcResult });
}

// Seitenaufrufe blockiert webRequest (mit Meldung an die App, die eine Fehlerseite zeigt).
browser.webRequest.onBeforeRequest.addListener(
  (details) => {
    if (route.type === "block") {
      send({ type: "blocked", url: details.url, reason: route.reason || "" });
      return { cancel: true };
    }
    return {};
  },
  { urls: ["<all_urls>"] },
  ["blocking"]
);

// Port 9 auf localhost: Ports < 1024 kann keine normale App öffnen -> Verbindung scheitert sicher.
const DEAD_PROXY = [{ type: "socks", host: "127.0.0.1", port: 9, proxyDNS: true }];

browser.proxy.onRequest.addListener(
  (details) => {
    // Kill-Switch auch für Anfragen ANDERER Erweiterungen (z. B. uBlock-Listen-Updates):
    // webRequest sieht diese nicht, proxy.onRequest schon. Ein toter Proxy führt in Gecko zu
    // einem Fehler, nicht zu einem Rückfall auf die Direktverbindung (Gerätetest).
    if (route.type === "block") {
      send({ type: "blocked", url: details.url, reason: (route.reason || "") + " (Erweiterung)" });
      return DEAD_PROXY;
    }
    if (route.type === "socks") {
      return [{ type: "socks", host: route.host, port: route.port, proxyDNS: true, failoverTimeout: 5 }];
    }
    return { type: "direct" };
  },
  { urls: ["<all_urls>"] }
);

browser.proxy.onError.addListener((error) => {
  send({ type: "proxyError", message: String(error && error.message) });
});

// WebRTC baut UDP-Verbindungen am SOCKS-Proxy vorbei auf und kann so die echte IP verraten
// (klassisches Tor-Leck). ArchiveGate braucht kein WebRTC -> ganz abschalten.
let webrtcResult = null;

async function hardenWebRtc() {
  const result = {};
  for (const [name, setting, value] of [
    ["peerConnection", browser.privacy.network.peerConnectionEnabled, false],
    ["ipHandling", browser.privacy.network.webRTCIPHandlingPolicy, "proxy_only"],
  ]) {
    try {
      result[name] = await setting.set({ value });
    } catch (e) {
      result[name] = "Fehler: " + e;
    }
  }
  webrtcResult = JSON.stringify(result);
  send({ type: "webrtc", result: webrtcResult });
}

connect();
hardenWebRtc();

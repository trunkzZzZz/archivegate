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
}

// Blockieren erfolgt über webRequest, nicht über einen toten Proxy:
// so greift kein Proxy-Failover auf eine Direktverbindung.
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

browser.proxy.onRequest.addListener(
  () => {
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

connect();

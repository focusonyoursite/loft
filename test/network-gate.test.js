const test = require("node:test");
const assert = require("node:assert/strict");
const {
  NetworkGate,
  isLoopbackHost,
  isLanHost,
  createGatedFetch,
  installSessionGate,
  networkStatus,
} = require("../app/network-gate");
const { normalizeNetworkPolicy } = require("../app/providers");

test("isLoopbackHost accepts loopback addresses and rejects public or malformed hosts", () => {
  for (const host of [
    "localhost",
    "LOCALHOST",
    "127.0.0.1",
    "127.0.0.2",
    "127.0.0.1:8080",
    "::1",
    "[::1]",
    "[::1]:9178",
  ]) {
    assert.equal(isLoopbackHost(host), true, host);
  }
  for (const host of [
    "",
    null,
    undefined,
    "localhost.example.com",
    "127.0.0.1.example.org",
    "127.999.0.1",
    "192.168.1.10",
    "api.openai.com",
    "[2001:db8::1]",
  ]) {
    assert.equal(isLoopbackHost(host), false, String(host));
  }
});

test("isLanHost accepts RFC1918, .local, and private IPv6 hosts while rejecting loopback and metadata IPs", () => {
  for (const host of [
    "192.168.1.20",
    "192.168.1.20:8080",
    "10.0.0.4",
    "172.16.0.1",
    "172.31.255.254",
    "studio.local",
    "[fc00::1]",
    "[fd12:3456:789a:1::1]",
    "[fe80::1]",
    "fe80::1",
  ]) {
    assert.equal(isLanHost(host), true, host);
  }
  for (const host of [
    "127.0.0.1",
    "localhost",
    "::1",
    "169.254.169.254",
    "172.32.0.1",
    "11.0.0.1",
    "192.168.1.20.example.com",
    "[2001:db8::1]",
    "api.github.com",
  ]) {
    assert.equal(isLanHost(host), false, host);
  }
});

test("NetworkGate allows loopback always and blocks all non-loopback requests when air-gapped", () => {
  const gate = new NetworkGate(
    {
      allowGoogle: true,
      allowCloudProviders: true,
      allowLanHosts: true,
      allowModelDownloads: true,
      allowUpdateChecks: true,
      airGapped: false,
    },
    { airGapped: true },
  );

  for (const url of [
    "http://127.0.0.1:8080/v1/chat/completions",
    "http://localhost:11434/api/tags",
    "http://[::1]:9000/inference",
  ]) {
    assert.equal(gate.isAllowed(url, "loopback"), true);
    assert.equal(gate.isAllowed(url, "cloud"), true);
  }

  for (const [url, scope] of [
    ["http://192.168.1.20:8080/v1", "lan"],
    ["https://generativelanguage.googleapis.com/v1beta/models", "google"],
    [
      "wss://generativelanguage.googleapis.com/ws/test?key=secret-key",
      "google",
    ],
    ["https://api.openai.com/v1/responses", "cloud"],
    ["https://huggingface.co/Qwen/model.gguf", "downloads"],
    ["https://api.github.com/repos/focusonyoursite/loft/releases", "updates"],
  ]) {
    assert.equal(gate.isAllowed(url, scope), false, url);
    assert.throws(
      () => gate.assertAllowed(url, scope),
      (err) => {
        assert.equal(err.code, "NETWORK_BLOCKED");
        assert.match(err.message, /air-gapped lock/);
        assert(!err.message.includes("secret-key"));
        return true;
      },
    );
  }
});

test("NetworkGate requires explicit opt-ins per scope and prevents cross-scope bypasses", () => {
  const defaults = new NetworkGate({});
  assert.equal(
    defaults.isAllowed(
      "https://generativelanguage.googleapis.com/v1",
      "google",
    ),
    false,
  );
  assert.equal(
    defaults.isAllowed("https://api.openai.com/v1/responses", "cloud"),
    false,
  );
  assert.equal(defaults.isAllowed("http://192.168.1.50:8080/v1", "lan"), false);
  assert.equal(
    defaults.isAllowed("https://huggingface.co/model", "downloads"),
    false,
  );
  assert.equal(
    defaults.isAllowed(
      "https://api.github.com/repos/focusonyoursite/loft/releases",
      "updates",
    ),
    false,
  );
  assert.equal(defaults.isAllowed("file:///etc/passwd"), false);

  const googleOnly = new NetworkGate({
    provider: "google",
    profile: "google-ultra-auto",
  });
  assert.equal(
    googleOnly.isAllowed(
      "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
      "google",
    ),
    true,
  );
  assert.equal(
    googleOnly.isAllowed("https://api.openai.com/v1/responses", "cloud"),
    false,
  );
  // Cannot pass an unrelated host under the google scope.
  assert.equal(
    googleOnly.isAllowed("https://evil.example.com/v1", "google"),
    false,
  );

  const lanGate = new NetworkGate(
    { allowLanHosts: true },
    { allowedLanHosts: ["192.168.1.20"] },
  );
  assert.equal(lanGate.isAllowed("http://192.168.1.20:8080/v1", "lan"), true);
  assert.equal(lanGate.isAllowed("http://192.168.1.99:8080/v1", "lan"), false);
  assert.equal(lanGate.isAllowed("https://api.openai.com/v1", "lan"), false);

  // Policy false overrides config true.
  const policyOverride = new NetworkGate(
    {
      allowGoogle: true,
      allowCloudProviders: true,
      allowModelDownloads: true,
      allowUpdateChecks: true,
    },
    {
      allowGoogle: false,
      allowCloudProviders: false,
      allowModelDownloads: false,
      allowUpdateChecks: false,
    },
  );
  assert.equal(
    policyOverride.isAllowed(
      "https://generativelanguage.googleapis.com/v1",
      "google",
    ),
    false,
  );
  assert.equal(
    policyOverride.isAllowed("https://api.openai.com/v1", "cloud"),
    false,
  );
  assert.equal(
    policyOverride.isAllowed("https://huggingface.co/model", "downloads"),
    false,
  );
  assert.equal(
    policyOverride.isAllowed("https://api.github.com/releases", "updates"),
    false,
  );
});

test("createGatedFetch blocks disallowed requests before calling baseFetch", async () => {
  let called = 0;
  const baseFetch = async () => {
    called++;
    return new Response("ok");
  };
  let activeGate = new NetworkGate({ allowCloudProviders: false });
  const gated = createGatedFetch(() => activeGate, "cloud", baseFetch);

  await assert.rejects(
    () => gated("https://api.openai.com/v1/responses"),
    (err) => err.code === "NETWORK_BLOCKED",
  );
  assert.equal(called, 0);

  activeGate = new NetworkGate({ allowCloudProviders: true });
  const res = await gated("https://api.openai.com/v1/responses");
  assert.equal(res.status, 200);
  assert.equal(called, 1);
});

test("installSessionGate hooks webRequest.onBeforeRequest and cancels disallowed external URLs", () => {
  let handler;
  const session = {
    webRequest: {
      onBeforeRequest(fn) {
        handler = fn;
      },
    },
  };
  const gate = new NetworkGate({ provider: "google" });
  assert.equal(
    installSessionGate(session, () => gate),
    true,
  );
  assert.equal(typeof handler, "function");

  const check = (url) => {
    let result;
    handler({ url }, (res) => {
      result = res;
    });
    return result;
  };

  assert.deepEqual(check("file:///app/index.html"), { cancel: false });
  assert.deepEqual(check("devtools://devtools/bundled/inspector.html"), {
    cancel: false,
  });
  assert.deepEqual(check("http://127.0.0.1:8123/inference"), { cancel: false });
  assert.deepEqual(
    check("https://generativelanguage.googleapis.com/v1beta/models"),
    { cancel: false },
  );
  assert.deepEqual(check("https://api.openai.com/v1/responses"), {
    cancel: true,
  });

  gate.update({}, { airGapped: true });
  assert.deepEqual(
    check("https://generativelanguage.googleapis.com/v1beta/models"),
    { cancel: true },
  );
  assert.deepEqual(check("http://127.0.0.1:8123/inference"), { cancel: false });
});

test("networkStatus and normalizeNetworkPolicy reflect all modes and policy locks", () => {
  assert.deepEqual(networkStatus({}, { airGapped: true }), {
    mode: "air-gapped",
    label: "Air-gapped",
    locked: true,
  });
  assert.deepEqual(networkStatus({ airGapped: true }, {}), {
    mode: "air-gapped",
    label: "Air-gapped",
    locked: false,
  });
  assert.deepEqual(networkStatus({ provider: "ollama" }, {}), {
    mode: "local-only",
    label: "100% Local",
    locked: false,
  });
  assert.deepEqual(
    networkStatus(
      { provider: "custom", customBaseUrl: "http://192.168.1.20:8080/v1" },
      {},
    ),
    {
      mode: "lan",
      label: "LAN Server",
      locked: false,
    },
  );
  assert.deepEqual(
    networkStatus({ provider: "google", profile: "google-ultra-auto" }, {}),
    {
      mode: "google-ultra",
      label: "Google AI Ultra",
      locked: false,
    },
  );
  assert.deepEqual(networkStatus({ provider: "openai" }, {}), {
    mode: "external",
    label: "External Cloud",
    locked: false,
  });

  const normalized = normalizeNetworkPolicy(
    {
      provider: "google",
      allowCloudProviders: true,
      updateChecks: true,
      allowedLanHosts: ["192.168.1.10"],
    },
    { airGapped: true },
  );
  assert.deepEqual(normalized, {
    airGapped: true,
    locked: true,
    allowLanHosts: false,
    allowGoogle: false,
    allowCloudProviders: false,
    allowModelDownloads: false,
    allowUpdateChecks: false,
    allowedLanHosts: ["192.168.1.10"],
  });
});

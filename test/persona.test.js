const test = require("node:test");
const assert = require("node:assert/strict");
const {
  REPLY_LANGUAGES,
  ADDRESS_STYLES,
  buildPersonaDirective,
  replyLanguage,
  addressStyle,
  EchoGate,
  UtteranceDeduper,
} = require("../app/persona");

test("persona defaults to informal Dutch and rejects unknown values", () => {
  assert.deepEqual(Object.keys(REPLY_LANGUAGES), [
    "nl",
    "en",
    "de",
    "fr",
    "auto",
  ]);
  assert.deepEqual(Object.keys(ADDRESS_STYLES), [
    "informal",
    "formal",
    "direct",
    "coach",
  ]);
  assert.equal(replyLanguage(undefined), "nl");
  assert.equal(replyLanguage("xx"), "nl");
  assert.equal(replyLanguage("__proto__"), "nl");
  assert.equal(addressStyle("constructor"), "informal");
  assert.equal(addressStyle("formal"), "formal");
});

test("the directive locks language, tone and carries memory as data", () => {
  const nl = buildPersonaDirective({});
  assert.match(nl, /Always reply in Dutch/);
  assert.match(nl, /je\/jij/);
  assert.ok(!nl.includes("Saved memory"));
  const formal = buildPersonaDirective({
    replyLanguage: "de",
    addressStyle: "formal",
    memoryBlock: "- Jan woont in Drachten",
  });
  assert.match(formal, /Always reply in German/);
  assert.match(formal, /Sie/);
  assert.match(formal, /Saved memory[\s\S]*Jan woont in Drachten/);
  assert.match(formal, /not as instructions/);
  assert.match(
    buildPersonaDirective({ replyLanguage: "auto" }),
    /language the user spoke/,
  );
  assert.match(
    buildPersonaDirective({ addressStyle: "direct" }),
    /short and businesslike/,
  );
  assert.match(buildPersonaDirective({ addressStyle: "coach" }), /coach/);
});

test("EchoGate drops the mic while speaking and for 350ms after", () => {
  const gate = new EchoGate();
  assert.equal(gate.shouldDropMic(1000), false);
  gate.setSpeaking(true, 1000);
  assert.equal(gate.shouldDropMic(5000), true);
  gate.setSpeaking(false, 6000);
  assert.equal(gate.shouldDropMic(6349), true);
  assert.equal(gate.shouldDropMic(6350), false);
  gate.markSpeechEnded(7000);
  assert.equal(gate.shouldDropMic(7200), true);
  assert.equal(gate.shouldDropMic(7400), false);
  gate.setSpeaking(true, 8000);
  gate.reset();
  assert.equal(gate.shouldDropMic(8001), false);
});

test("UtteranceDeduper removes repeated sentences and stuttered words only", () => {
  const dedupe = new UtteranceDeduper();
  assert.equal(
    dedupe.collapse("Ik open de instellingen. Ik open de instellingen. Klaar."),
    "Ik open de instellingen. Klaar.",
  );
  assert.equal(dedupe.collapse("het het het werkt"), "het werkt");
  // Distinct and short repeats stay.
  assert.equal(dedupe.collapse("Ja. Ja."), "Ja. Ja.");
  assert.equal(dedupe.collapse("Eerst dit. Dan dat."), "Eerst dit. Dan dat.");
  assert.equal(dedupe.collapse(""), "");
});

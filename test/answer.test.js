const test = require("node:test");
const assert = require("node:assert/strict");
const { spokenAnswer } = require("../app/controls/answer");
const { question } = require("../app/controls/question");
const { local } = require("../app/commands");

const words = { yes: "Allow", no: "Cancel" };
const tr = (text, values = {}) =>
  Object.entries(values).reduce((s, [k, v]) => s.replaceAll(`{${k}}`, v), text);

test("spokenAnswer accepts NL and EN confirmations for normal actions", () => {
  for (const phrase of [
    "Allow",
    "Confirm",
    "Enter",
    "Toestaan",
    "Akkoord",
    "Bevestig!",
    "Ja, doe maar",
    "Doorgaan",
  ]) {
    assert.equal(spokenAnswer(phrase, words), true, phrase);
  }
  // Casual single words ("yes", "ja") and longer sentences never approve.
  assert.equal(spokenAnswer("yes", words), null);
  assert.equal(spokenAnswer("ja", words), null);
  assert.equal(spokenAnswer("Could you allow this please", words), null);
});

test("spokenAnswer refuses quickly in NL and EN", () => {
  for (const phrase of [
    "Cancel",
    "No",
    "Stop",
    "Nee",
    "Annuleer",
    "Niet doen",
    "Laat maar",
  ]) {
    assert.equal(spokenAnswer(phrase, words), false, phrase);
  }
});

test("high-risk steps block simple voice words unless a 2-word passphrase matches", () => {
  assert.equal(
    spokenAnswer("Bevestig", { ...words, hand: true, passphrase: "" }),
    null,
  );
  assert.equal(
    spokenAnswer("Enter", {
      ...words,
      hand: true,
      passphrase: "Loft bevestig",
    }),
    null,
  );
  assert.equal(
    spokenAnswer("Loft bevestig!", {
      ...words,
      hand: true,
      passphrase: "Loft bevestig",
    }),
    true,
  );
  // Single-word passphrases are ignored even if passed in directly.
  assert.equal(
    spokenAnswer("bevestig", {
      ...words,
      hand: true,
      passphrase: "bevestig",
    }),
    null,
  );
  // Refusals still cancel high-risk steps immediately.
  assert.equal(
    spokenAnswer("Nee", {
      ...words,
      hand: true,
      passphrase: "Loft bevestig",
    }),
    false,
  );
});

test("question enables spoken mode for high-risk only when passphrase is valid", () => {
  const proposal = {
    step: { action: "press", text: "enter" },
    kind: "pay",
    hand: true,
  };
  const strict = question(proposal, tr, {
    voice: true,
    keys: "Ctrl + Shift + Enter",
  });
  assert.equal(strict.spoken, false);
  assert.match(strict.how, /Voice can’t approve this/);

  const unlocked = question(proposal, tr, {
    voice: true,
    keys: "Ctrl + Shift + Enter",
    passphrase: "Loft bevestig",
  });
  assert.equal(unlocked.spoken, true);
  assert.match(unlocked.how, /Loft bevestig/);
});

test("local Tier-0 voice and text commands trigger Enter and Click immediately", () => {
  assert.deepEqual(local("enter", "nl"), { action: "press", text: "enter" });
  assert.deepEqual(local("Druk op enter", "nl"), {
    action: "press",
    text: "enter",
  });
  assert.deepEqual(local("muis enter", "nl"), {
    action: "press",
    text: "enter",
  });
  assert.deepEqual(local("klik", "nl"), { action: "click" });
  assert.deepEqual(local("klik hier", "nl"), { action: "click" });
  assert.deepEqual(local("dubbelklik", "nl"), { action: "double_click" });
});

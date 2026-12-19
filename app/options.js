const { languageCode } = require("./languages");
const { pointerMode } = require("./input-guard");
const { REPLY_LANGUAGES, ADDRESS_STYLES } = require("./persona");

// Settings apply one at a time, as soon as someone changes them. Each has its
// own check, so a window can't store anything else.
const flag = (value) => typeof value === "boolean";
const options = {
  voice: flag,
  autoListen: flag,
  localVoice: flag,
  slow: flag,
  shareControls: flag,
  automaticUpdates: flag,
  reviewMode: (value) => ["matters", "all", "never"].includes(value),
  speed: (value) => ["", "priority", "ultrafast"].includes(value),
  pointerMode: (value) => value === pointerMode(value),
  language: (value) =>
    typeof value === "string" && languageCode(value) === value,
  preferences: (value) => typeof value === "string" && value.length <= 3000,
  replyLanguage: (value) =>
    typeof value === "string" && Object.hasOwn(REPLY_LANGUAGES, value),
  addressStyle: (value) =>
    typeof value === "string" && Object.hasOwn(ADDRESS_STYLES, value),
  handsFree: flag,
  autoSwitch: flag,
  show: (value) => ["bar", "dock", "both"].includes(value),
  setupStep: (value) =>
    typeof value === "string" && /^[a-z]{1,20}$/.test(value),
  airGapped: flag,
  allowGoogle: flag,
  allowCloudProviders: flag,
  allowModelDownloads: flag,
  allowUpdateChecks: flag,
  allowLanHosts: flag,
  profile: (value) =>
    typeof value === "string" && /^[a-z0-9-]{1,40}$/.test(value),
  speechOutput: (value) =>
    ["auto", "gemini", "elevenlabs", "off"].includes(value),
  elevenLabsVoiceId: (value) =>
    typeof value === "string" &&
    (value === "" || /^[a-zA-Z0-9_-]{8,64}$/.test(value)),
  elevenLabsVoiceName: (value) =>
    typeof value === "string" && value.length <= 120,
  elevenLabsModel: (value) =>
    [
      "eleven_v4_turbo",
      "eleven_v4",
      "eleven_flash_v2_5",
      "eleven_multilingual_v2",
    ].includes(value),
  barScale: (value) =>
    typeof value === "number" &&
    Number.isFinite(value) &&
    value >= 0.75 &&
    value <= 1.6,
  allowTaskbarOverlay: flag,
  dualMode: flag,
  showProcessHud: flag,
  voicePassphrase: (value) => {
    if (typeof value !== "string") return false;
    const trimmed = value.trim();
    if (!trimmed) return true;
    return (
      trimmed.length >= 6 &&
      trimmed.length <= 40 &&
      trimmed.split(/\s+/).length >= 2
    );
  },
};
function setOption(config, name, value) {
  if (!Object.hasOwn(options, name) || !options[name](value))
    throw Error("That setting couldn’t be changed.");
  return { ...config, [name]: value };
}
module.exports = { setOption };

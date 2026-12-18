const { WhisperGateway } = require("./vercel");
const { events, readMessage } = require("./chat-stream");
const { tool } = require("./commands");
const { selectGoogleModel } = require("./profiles");

function extractLatestUserText(messages) {
  if (!Array.isArray(messages)) return "";
  for (let i = messages.length - 1; i >= 0; i--) {
    const msg = messages[i];
    if (msg?.role !== "user") continue;
    if (typeof msg.content === "string") return msg.content;
    if (Array.isArray(msg.content)) {
      const texts = msg.content
        .filter(
          (part) => part?.type === "text" && typeof part.text === "string",
        )
        .map((part) => part.text);
      if (texts.length) return texts.join(" ");
    }
  }
  return "";
}

function explicitMessageModel(messages) {
  if (!Array.isArray(messages)) return null;
  for (let i = messages.length - 1; i >= 0; i--) {
    if (typeof messages[i]?.model === "string" && messages[i].model)
      return messages[i].model;
  }
  return null;
}

function unpackAskArgs(textOrOptions, pending) {
  if (
    textOrOptions &&
    typeof textOrOptions === "object" &&
    "text" in textOrOptions
  ) {
    return {
      text: textOrOptions.text,
      model: textOrOptions.model || pending?.model || null,
    };
  }
  return {
    text: textOrOptions,
    model: pending?.model || null,
  };
}

// OpenAI's current models only call tools through the Responses API. The rest
// of a request is the same as for the other services, so translate both ways.
function input(messages) {
  return messages.flatMap((message) => {
    const { role, content } = message;
    if (role === "system") return [];
    if (role === "tool")
      return {
        type: "function_call_output",
        call_id: message.tool_call_id,
        output: content,
      };
    // Replay every item, including encrypted reasoning, in its original order.
    if (message.output) return message.output;
    if (role === "assistant") return { role, content };
    return {
      role,
      content:
        typeof content === "string"
          ? content
          : content.map((part) =>
              part.type === "image_url"
                ? { type: "input_image", image_url: part.image_url.url }
                : { type: "input_text", text: part.text },
            ),
    };
  });
}

async function readResponse(response, signal, onText) {
  let text = "";
  for await (const event of events(response.body, signal)) {
    if (event?.type === "response.output_text.delta") {
      if (typeof event.delta !== "string") break;
      text += event.delta;
      onText?.(text);
    }
    if (
      ["response.failed", "response.incomplete", "error"].includes(event?.type)
    )
      throw Error("The model stream failed.");
    if (event?.type !== "response.completed") continue;
    const output = event.response?.output;
    if (event.response?.status !== "completed" || !Array.isArray(output)) break;
    const calls = output.filter((item) => item?.type === "function_call");
    if (calls.some((call) => call.status && call.status !== "completed")) break;
    const parts = output
      .filter((item) => item?.type === "message")
      .flatMap((item) => (Array.isArray(item.content) ? item.content : []));
    const content = parts
      .filter((part) => part?.type === "output_text")
      .map((part) => part.text)
      .join("");
    const refusal = parts.find((part) => part?.type === "refusal")?.refusal;
    return {
      role: "assistant",
      content: content || refusal || null,
      output,
      ...(calls.length
        ? {
            tool_calls: calls.map((call) => ({
              id: call.call_id,
              type: "function",
              function: { name: call.name, arguments: call.arguments },
            })),
          }
        : {}),
    };
  }
  // The stream ended early. Never act on part of a reply.
  throw Error("The model sent an invalid response.");
}

class OpenAI extends WhisperGateway {
  static label = "OpenAI";
  static endpoint = "https://api.openai.com/v1/responses";
  async ask(textOrOptions, audio, pending) {
    const { text, model } = unpackAskArgs(textOrOptions, pending);
    this.turnModel = model;
    try {
      return await super.ask(text, audio, pending);
    } finally {
      this.turnModel = null;
    }
  }
  payload(messages, dialogue) {
    const { name, description, parameters } = tool;
    const model =
      this.turnModel || explicitMessageModel(messages) || this.model;
    return {
      model,
      stream: true,
      // Ask OpenAI not to keep the screenshots and replies.
      store: false,
      reasoning: { effort: "low" },
      parallel_tool_calls: false,
      instructions: messages.find(({ role }) => role === "system")?.content,
      input: input(messages),
      tools: dialogue
        ? undefined
        : [{ type: "function", name, description, parameters, strict: false }],
    };
  }
  read(response, signal, onText) {
    return readResponse(response, signal, onText);
  }
}

// Google's quick and deep models, without sending them your voice.
class Google extends WhisperGateway {
  static stream = true;
  static label = "Google";
  static endpoint =
    "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions";
  async ask(textOrOptions, audio, pending) {
    const { text, model } = unpackAskArgs(textOrOptions, pending);
    this.turnModel =
      model ||
      (this.profile === "google-ultra-auto" && typeof text === "string"
        ? selectGoogleModel(text, this.profile)
        : null);
    try {
      return await super.ask(text, audio, pending);
    } finally {
      this.turnModel = null;
    }
  }
  resolveModel(messages) {
    const explicit = this.turnModel || explicitMessageModel(messages);
    if (explicit) return explicit;
    if (this.profile === "google-ultra-auto") {
      return selectGoogleModel(
        extractLatestUserText(messages),
        "google-ultra-auto",
      );
    }
    return this.model;
  }
  options(model = this.model) {
    return { reasoning_effort: model?.includes("carbon") ? "medium" : "low" };
  }
  read(response, signal, onText, label) {
    return readMessage(response, signal, onText, label, {
      allowStopWithToolCall: true,
    });
  }
  payload(messages, dialogue) {
    const model = this.resolveModel(messages);
    const base = super.payload(messages, dialogue);
    return {
      ...base,
      model,
      ...this.options(model),
    };
  }
}
module.exports = { OpenAI, Google, input, readResponse };

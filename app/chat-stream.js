const { createLogger } = require("./logger");

const log = createLogger("chat-stream");
const maxBytes = 1024 * 1024;

class IncompleteResponseError extends Error {}

function invalid(reason, meta) {
  if (reason) log.warn("invalid stream/message payload", { reason, ...meta });
  throw Error("The model sent an invalid response.");
}

function parse(text) {
  try {
    return JSON.parse(text);
  } catch {
    // JSON parse errors can include private text from the model.
    invalid();
  }
}

const object = (value) =>
  !!value && typeof value === "object" && !Array.isArray(value);

// SSE events end on a blank line. A transport chunk can split a UTF-8
// character, a CRLF, a field, or the middle of a tool argument.
async function* events(body, signal) {
  if (!body?.getReader) invalid();
  const reader = body.getReader();
  const cancel = () => reader.cancel().catch(() => {});
  signal?.addEventListener("abort", cancel, { once: true });
  const decoder = new TextDecoder("utf-8", { fatal: true });
  let size = 0,
    partial = "",
    data = "",
    lastCR = false;
  try {
    while (true) {
      signal?.throwIfAborted();
      let chunk;
      try {
        chunk = await reader.read();
      } catch (error) {
        // A read can reject with AbortError even when the deadline fired.
        signal?.throwIfAborted();
        if (error?.name === "TimeoutError") throw error;
        // A dropped connection is an early end, just like EOF before a finish.
        break;
      }
      signal?.throwIfAborted();
      const { done, value } = chunk;
      if (done) break;
      size += value.byteLength;
      if (size > maxBytes) throw Error("The model response was too large.");
      let text = decoder.decode(value, { stream: true });
      if (!text) continue;
      if (lastCR && text[0] === "\n") text = text.slice(1);
      lastCR = text.endsWith("\r");
      let start = 0;
      for (const sep of text.matchAll(/\r\n?|\n/g)) {
        const line = partial + text.slice(start, sep.index);
        partial = "";
        start = sep.index + sep[0].length;
        if (line.startsWith("data:") || line === "data") {
          data += "\n" + line.slice(line[5] === " " ? 6 : 5);
        } else if (/^event:\s*error\s*$/i.test(line)) {
          throw Error("The model stream failed.");
        } else if (!line && data) {
          signal?.throwIfAborted();
          if (data.trim() === "[DONE]") return;
          yield parse(data);
          data = "";
        }
      }
      partial += text.slice(start);
    }
  } finally {
    signal?.removeEventListener("abort", cancel);
    // Do not wait for accounting frames, [DONE], or a remote disconnect.
    cancel();
    reader.releaseLock();
  }
}

function appendTool(call, part) {
  if (
    !object(part) ||
    (part.index !== undefined && part.index !== 0) ||
    (part.type != null && part.type !== "function")
  ) {
    log.warn("Unsupported tool request in delta chunk", {
      reason: "bad_tool_part",
      isObject: object(part),
      partIndex: part?.index,
      partType: part?.type,
      partId: part?.id,
      fnName: part?.function?.name,
    });
    throw Error("Unsupported tool request.");
  }
  if (part.id != null) {
    if (typeof part.id !== "string" || (call.id && call.id !== part.id)) {
      log.warn("Unsupported tool request in delta chunk", {
        reason: "mismatched_tool_id",
        partId: part.id,
        existingId: call.id,
      });
      throw Error("Unsupported tool request.");
    }
    call.id = part.id;
  }
  const fn = part.function ?? {};
  if (!object(fn)) invalid("bad_tool_function", { type: typeof part.function });
  for (const key of ["name", "arguments"]) {
    if (fn[key] == null) continue;
    if (typeof fn[key] !== "string")
      invalid("bad_tool_field_type", { field: key, type: typeof fn[key] });
    call.function[key] += fn[key];
  }
  // Some providers require a signature on the tool in the next turn.
  if (part.extra_content != null) call.extra_content = part.extra_content;
}

// The message in a reply that arrived in one piece, if the model finished it.
function wholeMessage(result, options = {}) {
  const choice = result?.choices?.[0];
  const message = choice?.message;
  if (!message) return message;
  // Some gateways omit finish_reason. When present, it must match the
  // reply before we save an answer in history or dispatch a tool.
  const hasTools = Boolean(message.tool_calls?.length);
  const expected = hasTools ? "tool_calls" : "stop";
  const finishOk =
    choice.finish_reason === undefined ||
    choice.finish_reason === expected ||
    (hasTools &&
      Boolean(options.allowStopWithToolCall) &&
      choice.finish_reason === "stop");
  if (
    !Array.isArray(result.choices) ||
    result.choices.length !== 1 ||
    result.error != null ||
    result.type === "error" ||
    choice.error != null ||
    (choice.index !== undefined && choice.index !== 0) ||
    !finishOk ||
    message.error != null ||
    message.refusal ||
    (message.role != null && message.role !== "assistant") ||
    message.function_call != null ||
    (message.tool_calls != null && !Array.isArray(message.tool_calls))
  ) {
    invalid("invalid_whole_message", {
      choicesLen: Array.isArray(result.choices) ? result.choices.length : null,
      finishReason: choice.finish_reason,
      expected,
      hasError: Boolean(result.error ?? choice.error ?? message.error),
      refusal: Boolean(message.refusal),
      role: message.role,
      hasFunctionCall: Boolean(message.function_call),
      toolCallsCount: Array.isArray(message.tool_calls)
        ? message.tool_calls.length
        : null,
    });
  }
  return message;
}

async function readMessage(
  response,
  signal,
  onText,
  label = "the model",
  options = {},
) {
  const type = response.headers?.get?.("content-type") ?? "";
  if (!/^\s*text\/event-stream\s*(?:;|$)/i.test(type)) {
    signal?.throwIfAborted();
    let result;
    try {
      result = await response.json();
    } catch {
      signal?.throwIfAborted();
      throw Error("Invalid response from " + label + ".");
    }
    signal?.throwIfAborted();
    return wholeMessage(result, options);
  }

  const message = { role: "assistant", content: null };
  let call,
    generation,
    chunks = 0;
  for await (const chunk of events(response.body, signal)) {
    chunks++;
    signal?.throwIfAborted();
    if (chunk?.error != null || chunk?.type === "error") {
      log.warn("Stream chunk reported error", {
        type: chunk?.type,
        error: chunk?.error,
        chunks,
      });
      throw Error("The model stream failed.");
    }
    if (!Array.isArray(chunk?.choices))
      invalid("missing_choices", {
        chunkKeys: chunk ? Object.keys(chunk) : [],
      });
    if (!chunk.choices.length) continue; // usage only
    if (chunk.id != null) {
      generation ??= chunk.id;
      if (typeof chunk.id !== "string" || generation !== chunk.id)
        invalid("mismatched_chunk_id", { generation, chunkId: chunk.id });
    }
    const [choice] = chunk.choices;
    if (
      chunk.choices.length !== 1 ||
      !object(choice) ||
      choice.error != null ||
      (choice.index !== undefined && choice.index !== 0)
    )
      invalid("bad_choice", {
        choicesLen: chunk.choices.length,
        choiceIndex: choice?.index,
        hasError: Boolean(choice?.error),
      });
    const delta = choice.delta ?? {};
    if (
      !object(delta) ||
      choice.message != null ||
      delta.error != null ||
      delta.function_call != null ||
      delta.refusal ||
      (delta.role != null && delta.role !== "assistant")
    )
      invalid("bad_delta", {
        role: delta?.role,
        refusal: delta?.refusal,
        hasFunctionCall: Boolean(delta?.function_call),
        hasMessage: choice.message != null,
      });

    for (const key of ["content", "reasoning", "reasoning_content"]) {
      if (delta[key] == null) continue;
      if (typeof delta[key] !== "string") invalid();
      message[key] = (message[key] ?? "") + delta[key];
    }
    if (delta.reasoning_details != null) {
      if (!Array.isArray(delta.reasoning_details)) invalid();
      message.reasoning_details ??= [];
      for (const detail of delta.reasoning_details)
        message.reasoning_details.push(detail);
    }
    if (delta.tool_calls != null) {
      if (!Array.isArray(delta.tool_calls) || delta.tool_calls.length > 1) {
        log.warn("Unsupported tool_calls array in delta", {
          reason: "multiple_or_non_array_tool_calls",
          isArray: Array.isArray(delta.tool_calls),
          length: delta.tool_calls?.length,
          toolCalls: delta.tool_calls,
        });
        throw Error("Unsupported tool request.");
      }
      if (delta.tool_calls.length) {
        call ??= {
          id: "",
          type: "function",
          function: { name: "", arguments: "" },
        };
        appendTool(call, delta.tool_calls[0]);
      }
    }
    if (delta.content) onText?.(message.content);
    signal?.throwIfAborted();

    // Even valid JSON may be followed by another tool, an error, or more
    // arguments. Only an explicit, matching finish reason commits the choice.
    if (choice.finish_reason == null) continue;
    if (call) {
      let parsedArgs = null;
      let validArgs = false;
      try {
        parsedArgs = parse(call.function.arguments);
        validArgs = object(parsedArgs);
      } catch {}
      const finishOk =
        choice.finish_reason === "tool_calls" ||
        (Boolean(options.allowStopWithToolCall) &&
          choice.finish_reason === "stop");
      if (
        !finishOk ||
        !call.id.trim() ||
        !call.function.name.trim() ||
        !validArgs
      ) {
        log.warn("Unsupported tool request on finish", {
          reason: "finish_validation_failed",
          finishReason: choice.finish_reason,
          toolId: call.id,
          toolName: call.function.name,
          validArgs,
          argsPreview: call.function.arguments.slice(0, 200),
          chunks,
        });
        throw Error("Unsupported tool request.");
      }
      message.tool_calls = [call];
    } else if (choice.finish_reason !== "stop") {
      invalid("unexpected_finish_reason", {
        finishReason: choice.finish_reason,
        chunks,
      });
    }
    log.debug("Stream message completed", {
      finishReason: choice.finish_reason,
      hasToolCall: Boolean(call),
      toolName: call?.function?.name || null,
      textChars: message.content?.length || 0,
      reasoningChars: (message.reasoning || message.reasoning_content || "")
        .length,
      chunks,
    });
    return message;
  }
  throw new IncompleteResponseError("The model response ended early.");
}

module.exports = {
  events,
  readMessage,
  wholeMessage,
  IncompleteResponseError,
};

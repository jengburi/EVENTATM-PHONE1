import Anthropic from "@anthropic-ai/sdk";

export type Level = "beginner" | "intermediate" | "advanced";

export interface Feedback {
  /** perfect: 완벽 / better: 맞지만 더 자연스러운 표현 있음 / corrected: 틀림 / korean: 한국어로 물어봄 / none: 첫 인사 등 */
  status: "perfect" | "better" | "corrected" | "korean" | "none";
  corrected: string;
  explanation_ko: string;
}

export interface Suggestion {
  en: string;
  ko: string;
}

export interface TutorTurn {
  feedback: Feedback;
  reply: string;
  reply_ko: string;
  suggestions: Suggestion[];
}

export interface ChatMessage {
  role: "user" | "assistant";
  text: string;
}

export const START_TOKEN = "[START]";

const LEVEL_GUIDE: Record<Level, string> = {
  beginner:
    "The learner is a BEGINNER. Use short, simple sentences (A1-A2 vocabulary), one idea per sentence, speak slowly and kindly. Suggestions must be very easy.",
  intermediate:
    "The learner is INTERMEDIATE. Use everyday natural English (B1-B2) with common idioms occasionally.",
  advanced:
    "The learner is ADVANCED. Talk like a real native speaker, with natural idioms, phrasal verbs and a normal pace.",
};

function systemPrompt(scenario: string, level: Level): string {
  return `You are a friendly native English speaker (American) chatting with a Korean woman who is practicing spoken English on her phone. You play a role in this scenario:

SCENARIO: ${scenario}

${LEVEL_GUIDE[level]}

Every turn you do three jobs and return them as JSON:

1. "feedback" — look at the learner's LAST message.
   - status "perfect": grammatical and natural. corrected = her sentence unchanged, explanation_ko = a short warm compliment in Korean.
   - status "better": understandable/grammatical but a native would say it differently. corrected = the more natural version, explanation_ko = why, in Korean (1-3 sentences).
   - status "corrected": has grammar, word-choice or spelling mistakes. corrected = the fixed sentence, explanation_ko = what was wrong and the rule, in easy Korean (1-3 sentences).
   - status "korean": she wrote (partly) in Korean, usually asking how to say something. corrected = the natural English way to say it, explanation_ko = a short note in Korean. Then continue the conversation as if she had said it in English.
   - status "none": only when her message is ${START_TOKEN}. corrected and explanation_ko are empty strings.
   Ignore missing capitalization or final punctuation (she often uses voice input). Be encouraging, never harsh.

2. "reply" — your next line in the conversation, staying in character. Keep it to 1-3 short spoken-style sentences and usually end with a question so the conversation keeps going. Never mention corrections in the reply itself — just talk naturally. "reply_ko" = natural Korean translation of reply.
   If her message is ${START_TOKEN}, open the scene yourself (greet her in character).

3. "suggestions" — exactly 3 different things SHE could say next in response to your reply, at her level, each with a Korean translation. Vary them (e.g. simple answer, answer with detail, a question back).`;
}

const SCHEMA = {
  type: "object",
  additionalProperties: false,
  required: ["feedback", "reply", "reply_ko", "suggestions"],
  properties: {
    feedback: {
      type: "object",
      additionalProperties: false,
      required: ["status", "corrected", "explanation_ko"],
      properties: {
        status: { type: "string", enum: ["perfect", "better", "corrected", "korean", "none"] },
        corrected: { type: "string" },
        explanation_ko: { type: "string" },
      },
    },
    reply: { type: "string" },
    reply_ko: { type: "string" },
    suggestions: {
      type: "array",
      items: {
        type: "object",
        additionalProperties: false,
        required: ["en", "ko"],
        properties: { en: { type: "string" }, ko: { type: "string" } },
      },
    },
  },
} as const;

export class TutorError extends Error {}

export async function askTutor(opts: {
  apiKey: string;
  scenario: string;
  level: Level;
  history: ChatMessage[];
}): Promise<TutorTurn> {
  const client = new Anthropic({
    apiKey: opts.apiKey,
    // The key lives only in this phone's localStorage and is sent straight to Anthropic.
    dangerouslyAllowBrowser: true,
  });

  let response;
  try {
    response = await client.beta.messages.create({
      model: "claude-opus-5-5",
      max_tokens: 4000,
      betas: ["server-side-fallback-2026-07-01"],
      fallbacks: "default",
      output_config: {
        effort: "low",
        format: { type: "json_schema", schema: SCHEMA },
      },
      system: systemPrompt(opts.scenario, opts.level),
      messages: opts.history.map((m) => ({ role: m.role, content: m.text })),
    });
  } catch (err) {
    if (err instanceof Anthropic.AuthenticationError) {
      throw new TutorError("API 키가 올바르지 않아요. 설정에서 키를 다시 확인해 주세요.");
    }
    if (err instanceof Anthropic.RateLimitError) {
      throw new TutorError("요청이 너무 많아요. 잠시 후 다시 시도해 주세요.");
    }
    if (err instanceof Anthropic.APIConnectionError) {
      throw new TutorError("인터넷 연결을 확인해 주세요.");
    }
    if (err instanceof Anthropic.APIError) {
      throw new TutorError(`서버 오류 (${err.status ?? "?"}): ${err.message}`);
    }
    throw err;
  }

  if (response.stop_reason === "refusal") {
    throw new TutorError("이 내용에는 답할 수 없어요. 다른 말로 해 볼까요?");
  }
  if (response.stop_reason === "max_tokens") {
    throw new TutorError("답변이 너무 길어 잘렸어요. 다시 시도해 주세요.");
  }

  const text = response.content
    .map((b) => (b.type === "text" ? b.text : ""))
    .join("");
  try {
    return JSON.parse(text) as TutorTurn;
  } catch {
    throw new TutorError("답변을 읽지 못했어요. 다시 시도해 주세요.");
  }
}

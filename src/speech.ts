// Voice input (Web Speech API) and reading aloud (speechSynthesis).
// Works in Chrome on Android and Safari on iPhone.

type Recognition = {
  lang: string;
  interimResults: boolean;
  continuous: boolean;
  start(): void;
  stop(): void;
  onresult: ((e: any) => void) | null;
  onend: (() => void) | null;
  onerror: ((e: any) => void) | null;
};

const RecognitionCtor: (new () => Recognition) | undefined =
  (window as any).SpeechRecognition || (window as any).webkitSpeechRecognition;

export const canListen = !!RecognitionCtor;

let current: Recognition | null = null;

export function listen(handlers: {
  onText: (text: string, final: boolean) => void;
  onEnd: () => void;
  onError: (msg: string) => void;
}): void {
  if (!RecognitionCtor) {
    handlers.onError("이 브라우저는 음성 입력을 지원하지 않아요. 크롬(안드로이드)이나 사파리(아이폰)를 써 주세요.");
    return;
  }
  stopListening();
  const rec = new RecognitionCtor();
  rec.lang = "en-US";
  rec.interimResults = true;
  rec.continuous = false;
  rec.onresult = (e: any) => {
    let text = "";
    let final = false;
    for (let i = 0; i < e.results.length; i++) {
      text += e.results[i][0].transcript;
      if (e.results[i].isFinal) final = true;
    }
    handlers.onText(text, final);
  };
  rec.onerror = (e: any) => {
    if (e.error === "no-speech" || e.error === "aborted") return;
    if (e.error === "not-allowed") handlers.onError("마이크 권한을 허용해 주세요.");
    else handlers.onError(`음성 인식 오류: ${e.error}`);
  };
  rec.onend = () => {
    current = null;
    handlers.onEnd();
  };
  current = rec;
  rec.start();
}

export function stopListening(): void {
  current?.stop();
  current = null;
}

let voice: SpeechSynthesisVoice | null = null;
function pickVoice(): void {
  const voices = speechSynthesis.getVoices().filter((v) => v.lang.startsWith("en"));
  voice =
    voices.find((v) => v.lang === "en-US" && /natural|samantha|google/i.test(v.name)) ||
    voices.find((v) => v.lang === "en-US") ||
    voices[0] ||
    null;
}
if ("speechSynthesis" in window) {
  pickVoice();
  speechSynthesis.onvoiceschanged = pickVoice;
}

export function speak(text: string, rate = 1): void {
  if (!("speechSynthesis" in window)) return;
  speechSynthesis.cancel();
  const u = new SpeechSynthesisUtterance(text);
  u.lang = "en-US";
  if (voice) u.voice = voice;
  u.rate = rate;
  speechSynthesis.speak(u);
}

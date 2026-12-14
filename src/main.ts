import "./style.css";
import { askTutor, START_TOKEN, TutorError, type ChatMessage, type Level, type TutorTurn } from "./tutor";
import { canListen, listen, speak, stopListening } from "./speech";

// ---------- data ----------

interface Scenario {
  id: string;
  emoji: string;
  title: string;
  desc: string;
  prompt: string;
}

const SCENARIOS: Scenario[] = [
  { id: "free", emoji: "💬", title: "자유 대화", desc: "새로 사귄 외국인 친구와 수다", prompt: "You are Emma, a friendly American woman in her 30s who just became friends with the learner. Chat casually about daily life, hobbies, family, food, weekend plans." },
  { id: "intro", emoji: "🙋‍♀️", title: "자기소개", desc: "처음 만난 사람과 인사하기", prompt: "You just met the learner at a community event. Get to know her: name, job, family, where she lives, hobbies." },
  { id: "cafe", emoji: "☕", title: "카페 주문", desc: "음료 주문하고 요청하기", prompt: "You are a barista at a busy coffee shop in New York. Take her order, ask about size, milk, for here or to go, and payment." },
  { id: "restaurant", emoji: "🍝", title: "레스토랑", desc: "예약, 주문, 계산", prompt: "You are a server at a casual American restaurant. Seat her, take her order, recommend dishes, check on the meal and bring the check." },
  { id: "airport", emoji: "✈️", title: "공항 / 입국심사", desc: "체크인, 입국심사 질문", prompt: "First you are an airline check-in agent, then (if the conversation moves on) a US immigration officer. Ask typical questions: passport, baggage, seat, purpose of visit, length of stay, where she will stay." },
  { id: "hotel", emoji: "🏨", title: "호텔", desc: "체크인과 요청사항", prompt: "You are a hotel front desk clerk. Handle check-in, answer questions about breakfast, Wi-Fi, late checkout, and handle a small problem with her room." },
  { id: "shopping", emoji: "🛍️", title: "쇼핑", desc: "사이즈, 가격, 환불", prompt: "You are a sales assistant in a clothing store. Help her find items, sizes and colors, talk about prices and discounts, and handle an exchange or refund." },
  { id: "doctor", emoji: "🏥", title: "병원 / 약국", desc: "증상 설명하기", prompt: "You are a doctor (or pharmacist) at a clinic. Ask about her symptoms, how long she has had them, allergies, and give simple advice." },
  { id: "school", emoji: "🏫", title: "학부모 상담", desc: "아이 선생님과 대화", prompt: "You are her child's elementary school teacher at an international school. Talk about how her child is doing in class, friends, homework and upcoming events." },
  { id: "neighbor", emoji: "🏡", title: "이웃과 스몰토크", desc: "날씨, 동네 이야기", prompt: "You are her friendly neighbor. Make small talk about the weather, the neighborhood, kids, pets and weekend plans." },
];

const LEVELS: { id: Level; label: string }[] = [
  { id: "beginner", label: "초급" },
  { id: "intermediate", label: "중급" },
  { id: "advanced", label: "고급" },
];

interface Entry {
  role: "user" | "assistant";
  text: string;
  turn?: TutorTurn; // on assistant entries: the full tutor result for the user line before it
}

interface Note {
  original: string;
  corrected: string;
  explanation: string;
  date: string;
}

interface Settings {
  apiKey: string;
  level: Level;
  autoSpeak: boolean;
  showKo: boolean;
  rate: number;
}

// ---------- storage ----------

const store = {
  get<T>(key: string, fallback: T): T {
    try {
      const v = localStorage.getItem(key);
      return v ? (JSON.parse(v) as T) : fallback;
    } catch {
      return fallback;
    }
  },
  set(key: string, value: unknown): void {
    localStorage.setItem(key, JSON.stringify(value));
  },
};

const settings: Settings = store.get("settings", {
  apiKey: "",
  level: "beginner",
  autoSpeak: true,
  showKo: false,
  rate: 0.9,
});
const saveSettings = () => store.set("settings", settings);

let notes: Note[] = store.get("notes", []);
const saveNotes = () => store.set("notes", notes);

// ---------- state ----------

let scenario: Scenario | null = null;
let entries: Entry[] = [];
let busy = false;
let lastError = "";

function saveChat(): void {
  if (scenario) store.set("chat", { scenarioId: scenario.id, entries });
}

function history(): ChatMessage[] {
  return entries.map((e) => ({ role: e.role, text: e.text }));
}

// ---------- helpers ----------

const app = document.getElementById("app")!;

function esc(s: string): string {
  return s.replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]!);
}

function speakBtn(text: string, cls = ""): string {
  return `<button class="icon-btn ${cls}" data-speak="${esc(text)}" aria-label="듣기">🔊</button>`;
}

// ---------- screens ----------

function renderHome(): void {
  scenario = null;
  stopListening();
  const saved = store.get<{ scenarioId: string; entries: Entry[] } | null>("chat", null);
  const resume = saved && saved.entries.length > 1 ? SCENARIOS.find((s) => s.id === saved.scenarioId) : undefined;

  app.innerHTML = `
    <header class="top">
      <h1>🗣️ 영어 회화 친구</h1>
      <div class="top-actions">
        <button class="icon-btn" id="notesBtn" aria-label="오답노트">📒</button>
        <button class="icon-btn" id="settingsBtn" aria-label="설정">⚙️</button>
      </div>
    </header>
    <main class="home">
      ${settings.apiKey ? "" : `<div class="banner">먼저 ⚙️ 설정에서 Claude API 키를 넣어 주세요.</div>`}
      <section>
        <h2>내 수준</h2>
        <div class="seg">
          ${LEVELS.map((l) => `<button class="${l.id === settings.level ? "on" : ""}" data-level="${l.id}">${l.label}</button>`).join("")}
        </div>
      </section>
      ${resume ? `<button class="resume" id="resumeBtn">↩️ 이어서 하기: ${resume.emoji} ${esc(resume.title)}</button>` : ""}
      <section>
        <h2>어떤 상황에서 대화할까요?</h2>
        <div class="grid">
          ${SCENARIOS.map(
            (s) => `<button class="card" data-scenario="${s.id}">
              <span class="emoji">${s.emoji}</span>
              <b>${esc(s.title)}</b>
              <small>${esc(s.desc)}</small>
            </button>`,
          ).join("")}
        </div>
      </section>
    </main>`;

  app.querySelectorAll<HTMLButtonElement>("[data-level]").forEach((b) =>
    b.addEventListener("click", () => {
      settings.level = b.dataset.level as Level;
      saveSettings();
      renderHome();
    }),
  );
  app.querySelectorAll<HTMLButtonElement>("[data-scenario]").forEach((b) =>
    b.addEventListener("click", () => startChat(SCENARIOS.find((s) => s.id === b.dataset.scenario)!)),
  );
  document.getElementById("resumeBtn")?.addEventListener("click", () => {
    scenario = resume!;
    entries = saved!.entries;
    renderChat();
  });
  document.getElementById("notesBtn")!.addEventListener("click", renderNotes);
  document.getElementById("settingsBtn")!.addEventListener("click", openSettings);
}

function startChat(s: Scenario): void {
  if (!settings.apiKey) {
    openSettings();
    return;
  }
  scenario = s;
  entries = [{ role: "user", text: START_TOKEN }];
  renderChat();
  void requestTurn();
}

function feedbackHtml(turn: TutorTurn | undefined): string {
  if (!turn) return "";
  const f = turn.feedback;
  if (f.status === "none") return "";
  const label =
    f.status === "perfect" ? "👍 완벽해요!" : f.status === "better" ? "💡 이렇게 말하면 더 자연스러워요" : f.status === "korean" ? "🇺🇸 영어로는 이렇게" : "✏️ 이렇게 고쳐 볼까요?";
  const showSentence = f.status !== "perfect";
  return `<div class="fb fb-${f.status}">
    <div class="fb-label">${label}</div>
    ${showSentence ? `<div class="fb-sentence">${esc(f.corrected)} ${speakBtn(f.corrected, "sm")}</div>` : ""}
    ${f.explanation_ko ? `<div class="fb-exp">${esc(f.explanation_ko)}</div>` : ""}
  </div>`;
}

function renderChat(): void {
  if (!scenario) return renderHome();
  const items: string[] = [];
  entries.forEach((e, i) => {
    if (e.role === "user") {
      if (e.text === START_TOKEN) return;
      const next = entries[i + 1];
      items.push(`<div class="row me"><div class="bubble me">${esc(e.text)}</div></div>`);
      items.push(feedbackHtml(next?.turn));
    } else {
      const ko = e.turn?.reply_ko ?? "";
      items.push(`<div class="row ai"><div class="bubble ai">
        <div class="txt">${esc(e.text)}</div>
        ${ko ? `<div class="ko ${settings.showKo ? "" : "hidden"}">${esc(ko)}</div>` : ""}
        <div class="bubble-actions">${speakBtn(e.text, "sm")}${ko ? `<button class="mini" data-toggle-ko>한글</button>` : ""}</div>
      </div></div>`);
    }
  });
  if (busy) items.push(`<div class="row ai"><div class="bubble ai typing"><span></span><span></span><span></span></div></div>`);
  if (lastError) items.push(`<div class="error">${esc(lastError)} <button class="mini" id="retryBtn">다시 시도</button></div>`);

  const last = entries[entries.length - 1];
  const suggestions = !busy && last?.role === "assistant" ? (last.turn?.suggestions ?? []) : [];

  app.innerHTML = `
    <header class="top chat-top">
      <button class="icon-btn" id="backBtn" aria-label="뒤로">←</button>
      <div class="title">${scenario.emoji} ${esc(scenario.title)}</div>
      <button class="mini ${settings.showKo ? "on" : ""}" id="koBtn">한글 ${settings.showKo ? "ON" : "OFF"}</button>
    </header>
    <main class="chat" id="chat">${items.join("")}</main>
    <footer class="composer">
      ${
        suggestions.length
          ? `<div class="sugs">
              <div class="sugs-label">💡 이렇게 대답해 보세요 (누르면 입력돼요)</div>
              ${suggestions
                .map(
                  (s, i) => `<div class="sug">
                    <button class="sug-text" data-sug="${i}"><span>${esc(s.en)}</span><small>${esc(s.ko)}</small></button>
                    ${speakBtn(s.en, "sm")}
                  </div>`,
                )
                .join("")}
            </div>`
          : ""
      }
      <div class="input-row">
        <button class="mic ${canListen ? "" : "disabled"}" id="micBtn" aria-label="말하기">🎤</button>
        <textarea id="input" rows="1" placeholder="영어로 말하거나 입력하세요"></textarea>
        <button class="send" id="sendBtn" aria-label="보내기">➤</button>
      </div>
    </footer>`;

  const chat = document.getElementById("chat")!;
  chat.scrollTop = chat.scrollHeight;

  const input = document.getElementById("input") as HTMLTextAreaElement;
  const autoGrow = () => {
    input.style.height = "auto";
    input.style.height = Math.min(input.scrollHeight, 120) + "px";
  };
  input.addEventListener("input", autoGrow);
  input.addEventListener("keydown", (e) => {
    if (e.key === "Enter" && !e.shiftKey && !e.isComposing) {
      e.preventDefault();
      send(input.value);
    }
  });

  document.getElementById("sendBtn")!.addEventListener("click", () => send(input.value));
  document.getElementById("backBtn")!.addEventListener("click", renderHome);
  document.getElementById("koBtn")!.addEventListener("click", () => {
    settings.showKo = !settings.showKo;
    saveSettings();
    renderChat();
  });
  document.getElementById("retryBtn")?.addEventListener("click", () => void requestTurn());
  app.querySelectorAll<HTMLButtonElement>("[data-toggle-ko]").forEach((b) =>
    b.addEventListener("click", () => b.closest(".bubble")!.querySelector(".ko")!.classList.toggle("hidden")),
  );
  app.querySelectorAll<HTMLButtonElement>("[data-sug]").forEach((b) =>
    b.addEventListener("click", () => {
      input.value = suggestions[Number(b.dataset.sug)].en;
      autoGrow();
      input.focus();
    }),
  );

  const mic = document.getElementById("micBtn")!;
  mic.addEventListener("click", () => {
    if (mic.classList.contains("listening")) {
      stopListening();
      return;
    }
    speechSynthesis?.cancel();
    mic.classList.add("listening");
    const before = input.value ? input.value.trimEnd() + " " : "";
    listen({
      onText: (text) => {
        input.value = before + text;
        autoGrow();
      },
      onEnd: () => mic.classList.remove("listening"),
      onError: (msg) => {
        mic.classList.remove("listening");
        alert(msg);
      },
    });
  });
}

function send(raw: string): void {
  const text = raw.trim();
  if (!text || busy) return;
  stopListening();
  entries.push({ role: "user", text });
  void requestTurn();
}

async function requestTurn(): Promise<void> {
  if (!scenario) return;
  busy = true;
  lastError = "";
  renderChat();
  try {
    const turn = await askTutor({
      apiKey: settings.apiKey,
      scenario: scenario.prompt,
      level: settings.level,
      history: history(),
    });
    entries.push({ role: "assistant", text: turn.reply, turn });

    const f = turn.feedback;
    const userLine = entries[entries.length - 2]?.text;
    if ((f.status === "corrected" || f.status === "better" || f.status === "korean") && userLine && f.corrected) {
      notes.unshift({ original: userLine, corrected: f.corrected, explanation: f.explanation_ko, date: new Date().toLocaleDateString("ko-KR") });
      notes = notes.slice(0, 300);
      saveNotes();
    }
    saveChat();
    if (settings.autoSpeak) speak(turn.reply, settings.rate);
  } catch (err) {
    lastError = err instanceof TutorError ? err.message : `알 수 없는 오류: ${String(err)}`;
  } finally {
    busy = false;
    renderChat();
  }
}

function renderNotes(): void {
  app.innerHTML = `
    <header class="top chat-top">
      <button class="icon-btn" id="backBtn" aria-label="뒤로">←</button>
      <div class="title">📒 내 표현 노트</div>
      <span></span>
    </header>
    <main class="notes">
      ${
        notes.length
          ? notes
              .map(
                (n, i) => `<div class="note">
                  <div class="note-orig">${esc(n.original)}</div>
                  <div class="note-fix">→ ${esc(n.corrected)} ${speakBtn(n.corrected, "sm")}</div>
                  <div class="note-exp">${esc(n.explanation)}</div>
                  <div class="note-foot"><small>${esc(n.date)}</small><button class="mini" data-del="${i}">삭제</button></div>
                </div>`,
              )
              .join("")
          : `<p class="empty">아직 저장된 표현이 없어요.<br/>대화하면서 고친 문장이 여기에 자동으로 모여요.</p>`
      }
    </main>`;
  document.getElementById("backBtn")!.addEventListener("click", renderHome);
  app.querySelectorAll<HTMLButtonElement>("[data-del]").forEach((b) =>
    b.addEventListener("click", () => {
      notes.splice(Number(b.dataset.del), 1);
      saveNotes();
      renderNotes();
    }),
  );
}

function openSettings(): void {
  const dlg = document.createElement("div");
  dlg.className = "modal";
  dlg.innerHTML = `
    <div class="sheet">
      <h2>설정</h2>
      <label>Claude API 키
        <input id="keyIn" type="password" placeholder="sk-ant-..." value="${esc(settings.apiKey)}" autocomplete="off" />
      </label>
      <p class="hint">키는 이 휴대폰에만 저장되고 Anthropic 서버로만 전송돼요.<br/>키 발급: platform.claude.com → API Keys</p>
      <label class="check"><input id="autoIn" type="checkbox" ${settings.autoSpeak ? "checked" : ""}/> AI 답변 자동으로 읽어주기</label>
      <label>읽기 속도 <span id="rateVal">${settings.rate.toFixed(1)}</span>x
        <input id="rateIn" type="range" min="0.6" max="1.2" step="0.1" value="${settings.rate}" />
      </label>
      <button class="mini" id="testVoice">🔊 목소리 들어보기</button>
      <hr/>
      <button class="danger" id="clearChat">현재 대화 기록 지우기</button>
      <div class="sheet-actions">
        <button class="primary" id="saveBtn">저장</button>
      </div>
    </div>`;
  document.body.appendChild(dlg);
  const rateIn = dlg.querySelector<HTMLInputElement>("#rateIn")!;
  rateIn.addEventListener("input", () => (dlg.querySelector("#rateVal")!.textContent = Number(rateIn.value).toFixed(1)));
  dlg.querySelector("#testVoice")!.addEventListener("click", () => speak("Hi! Nice to meet you. How are you doing today?", Number(rateIn.value)));
  dlg.querySelector("#clearChat")!.addEventListener("click", () => {
    localStorage.removeItem("chat");
    alert("대화 기록을 지웠어요.");
  });
  dlg.addEventListener("click", (e) => {
    if (e.target === dlg) dlg.remove();
  });
  dlg.querySelector("#saveBtn")!.addEventListener("click", () => {
    settings.apiKey = dlg.querySelector<HTMLInputElement>("#keyIn")!.value.trim();
    settings.autoSpeak = dlg.querySelector<HTMLInputElement>("#autoIn")!.checked;
    settings.rate = Number(rateIn.value);
    saveSettings();
    dlg.remove();
    if (!scenario) renderHome();
  });
}

// One delegated handler for every 🔊 button.
document.addEventListener("click", (e) => {
  const btn = (e.target as HTMLElement).closest<HTMLElement>("[data-speak]");
  if (btn) speak(btn.dataset.speak!, settings.rate);
});

renderHome();

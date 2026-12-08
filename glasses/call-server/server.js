// 쟁부리 AI 전화 중계 서버
// 앱 → POST /call → Twilio가 상대에게 전화 → 상대가 받으면 Twilio 소리를 /media 웹소켓으로 → Gemini 라이브와 주고받음
// 키는 모두 서버 환경변수에만 둡니다 (앱·코드에 넣지 않음).
//   TWILIO_ACCOUNT_SID, TWILIO_AUTH_TOKEN, TWILIO_FROM (+1로 시작하는 Twilio 번호)
//   GEMINI_API_KEY, APP_TOKEN (앱에서 넣는 비밀번호, 아무 긴 글자)
//   선택: GEMINI_MODEL, GEMINI_VOICE(기본 Kore), DAILY_LIMIT(기본 10)
const http = require('http');
const crypto = require('crypto');
const { WebSocketServer, WebSocket } = require('ws');

const E = process.env;
const PORT = E.PORT || 8080;
const DAILY_LIMIT = parseInt(E.DAILY_LIMIT || '10', 10);
const MAX_SEC = 180;
const calls = new Map(); // id -> { status, transcript[], callSid, to, created, ended, reason }
let day = '', dayCount = 0;

function log(...a) { console.log(new Date().toISOString(), ...a); }
function mask(n) { return String(n).replace(/\d(?=\d{4})/g, '*'); }

// ── μ-law <-> PCM16 ──
const MU_DEC = new Int16Array(256);
for (let i = 0; i < 256; i++) {
  const u = ~i & 0xff, sign = u & 0x80, exp = (u >> 4) & 7, man = u & 0x0f;
  let s = ((man << 3) + 0x84) << exp; s -= 0x84;
  MU_DEC[i] = sign ? -s : s;
}
function muEnc(s) {
  const BIAS = 0x84, CLIP = 32635;
  let sign = (s >> 8) & 0x80; if (sign) s = -s; if (s > CLIP) s = CLIP; s += BIAS;
  let exp = 7; for (let m = 0x4000; (s & m) === 0 && exp > 0; m >>= 1) exp--;
  const man = (s >> (exp + 3)) & 0x0f;
  return ~(sign | (exp << 4) | man) & 0xff;
}
// Twilio 8kHz μ-law → 16kHz PCM16 (선형 보간)
function mulawToPcm16k(buf) {
  const out = Buffer.alloc(buf.length * 4);
  for (let i = 0; i < buf.length; i++) {
    const a = MU_DEC[buf[i]], b = i + 1 < buf.length ? MU_DEC[buf[i + 1]] : a;
    out.writeInt16LE(a, i * 4); out.writeInt16LE((a + b) >> 1, i * 4 + 2);
  }
  return out;
}
// Gemini 24kHz PCM16 → 8kHz μ-law (3개 평균)
function pcm24kToMulaw(buf) {
  const n = Math.floor(buf.length / 6), out = Buffer.alloc(n);
  for (let i = 0; i < n; i++) {
    const s = (buf.readInt16LE(i * 6) + buf.readInt16LE(i * 6 + 2) + buf.readInt16LE(i * 6 + 4)) / 3;
    out[i] = muEnc(Math.round(s));
  }
  return out;
}

// ── 전화번호: 010-1234-5678 → +821012345678 ──
function toE164(p) {
  p = String(p || '').replace(/[^0-9+]/g, '');
  if (p.startsWith('+')) return p;
  if (p.startsWith('00')) return '+' + p.slice(2);
  if (p.startsWith('0')) return '+82' + p.slice(1);
  return p ? '+' + p : '';
}

// ── Twilio REST ──
async function twilio(path, params) {
  const url = `https://api.twilio.com/2010-04-01/Accounts/${E.TWILIO_ACCOUNT_SID}${path}`;
  const r = await fetch(url, {
    method: params ? 'POST' : 'GET',
    headers: { Authorization: 'Basic ' + Buffer.from(`${E.TWILIO_ACCOUNT_SID}:${E.TWILIO_AUTH_TOKEN}`).toString('base64'),
      'Content-Type': 'application/x-www-form-urlencoded' },
    body: params ? new URLSearchParams(params).toString() : undefined,
  });
  const j = await r.json().catch(() => ({}));
  if (!r.ok) throw new Error(`Twilio ${r.status}${j.code ? ' (' + j.code + ')' : ''}: ${j.message || ''}`);
  return j;
}
function hangup(c, why) {
  if (!c || c.ended) return;
  c.ended = true; c.reason = c.reason || why;
  log('끊기', c.id, why);
  if (c.callSid) twilio(`/Calls/${c.callSid}.json`, { Status: 'completed' }).catch(e => log('끊기 실패', e.message));
}

// ── Gemini 모델 고르기 ──
let modelCache = null;
async function pickModel() {
  if (E.GEMINI_MODEL) return E.GEMINI_MODEL.replace(/^models\//, '');
  if (modelCache) return modelCache;
  const r = await fetch('https://generativelanguage.googleapis.com/v1beta/models?pageSize=200', { headers: { 'x-goog-api-key': E.GEMINI_API_KEY } });
  const j = await r.json();
  const ms = (j.models || []).filter(m => (m.supportedGenerationMethods || []).includes('bidiGenerateContent')).map(m => m.name.replace(/^models\//, ''));
  const score = n => (n.includes('native-audio') ? 100 : 0) + (/preview|exp/.test(n) ? 0 : 10) + (n.includes('2.5') ? 5 : 0);
  ms.sort((a, b) => score(b) - score(a));
  if (!ms.length) throw new Error('라이브 모델을 못 찾았어요');
  modelCache = ms[0]; log('모델', modelCache);
  return modelCache;
}

const RULES = '\n\n[꼭 지킬 규칙] 첫마디에 반드시 자신이 AI 비서라고 밝혀. 결제·카드·계좌·주민번호는 묻지도 말하지도 마. 상대가 AI 통화를 원하지 않으면 바로 사과하고 끝내. 전화라서 짧고 또렷하게 말해.';

function esc(t) { return String(t).replace(/[<>&"']/g, ch => ({ '<': '&lt;', '>': '&gt;', '&': '&amp;', '"': '&quot;', "'": '&apos;' }[ch])); }
function xml(inner) { return `<?xml version="1.0" encoding="UTF-8"?><Response>${inner}</Response>`; }

// 주고받기 방식의 글자 대답 (빠르고 싼 모델)
async function geminiText(c) {
  const model = (E.GEMINI_TEXT_MODEL || 'gemini-flash-lite-latest').replace(/^models\//, '');
  const contents = [{ role: 'user', parts: [{ text: c.greet }] }];
  for (const t of c.transcript) contents.push({ role: t.who === 'ai' ? 'model' : 'user', parts: [{ text: t.text }] });
  if (contents.length > 1 && contents[contents.length - 1].role === 'model') contents.push({ role: 'user', parts: [{ text: '(상대가 아무 말도 안 했어)' }] });
  const r = await fetch(`https://generativelanguage.googleapis.com/v1beta/models/${model}:generateContent`, {
    method: 'POST', headers: { 'x-goog-api-key': E.GEMINI_API_KEY, 'Content-Type': 'application/json' },
    body: JSON.stringify({ systemInstruction: { parts: [{ text: c.sys + '\n지금은 전화 통화야. 한 번에 1~2문장으로 아주 짧게, 소리 내어 읽기 좋은 말로만 대답해. 괄호·기호·이모지는 쓰지 마.' }] },
      contents, generationConfig: { maxOutputTokens: 200, temperature: 0.6 } }),
  });
  const j = await r.json();
  if (!r.ok) throw new Error((j.error && j.error.message) || ('Gemini ' + r.status));
  const t = ((((j.candidates || [])[0] || {}).content || {}).parts || []).map(p => p.text || '').join('').trim();
  return t.replace(/[*#_`]/g, '') || '네.';
}

// ── HTTP ──
function json(res, code, o) { res.writeHead(code, { 'Content-Type': 'application/json; charset=utf-8' }); res.end(JSON.stringify(o)); }
function authed(req) {
  const t = req.headers['x-app-token'] || '';
  return E.APP_TOKEN && t.length === E.APP_TOKEN.length && crypto.timingSafeEqual(Buffer.from(t), Buffer.from(E.APP_TOKEN));
}

const server = http.createServer(async (req, res) => {
  try {
    const u = new URL(req.url, 'http://x');
    if (u.pathname === '/') return json(res, 200, { ok: true, name: '쟁부리 AI 전화 서버', ver: 7, ready: !!(E.TWILIO_ACCOUNT_SID && E.TWILIO_AUTH_TOKEN && E.TWILIO_FROM && E.GEMINI_API_KEY && E.APP_TOKEN) });
    if (u.pathname === '/twiml') { // Twilio가 읽어 가는 주소 (통화 id 자체가 비밀번호 역할)
      const c = calls.get(u.searchParams.get('id'));
      log('Twilio가 대본 읽어 감', req.method, c ? c.id : '없는 통화');
      res.writeHead(200, { 'Content-Type': 'text/xml' });
      if (!c) return res.end('<Response><Hangup/></Response>');
      if (E.CALL_MODE === 'turn') return res.end(xml(`<Redirect method="POST">https://${c.host}/turn?id=${c.id}</Redirect>`));
      // 실시간 연결이 막히면(체험판 등) Connect 다음 줄로 넘어가서 '주고받기' 방식으로 이어감
      return res.end(xml(`<Connect><Stream url="wss://${c.host}/media"><Parameter name="id" value="${c.id}"/></Stream></Connect><Redirect method="POST">https://${c.host}/turn?id=${c.id}</Redirect>`));
    }

    // ── 주고받기 방식: Twilio가 상대 말을 글자로 → Gemini 글자 대답 → Twilio 한국어 목소리 ──
    if (u.pathname === '/turn' || u.pathname === '/heard') {
      const c = calls.get(u.searchParams.get('id'));
      res.writeHead(200, { 'Content-Type': 'text/xml' });
      if (!c || c.ended) return res.end(xml('<Hangup/>'));
      let body = ''; for await (const ch of req) { body += ch; if (body.length > 20000) break; }
      const f = new URLSearchParams(body);
      c.status = 'talking'; c.turnMode = true;
      if (!c.turnStarted) { c.turnStarted = Date.now(); log('주고받기 방식 시작', c.id); setTimeout(() => hangup(c, '3분 넘음'), MAX_SEC * 1000); }
      let reply = '';
      try {
        if (u.pathname === '/heard') {
          const said = (f.get('SpeechResult') || '').trim();
          if (said) { c.transcript.push({ who: 'them', text: said }); c.silent = 0; log('상대', c.id, said.length + '자'); }
          else c.silent = (c.silent || 0) + 1;
          if (!said && c.silent >= 3) { c.reason = '상대가 말이 없음'; c.ended = true; return res.end(xml('<Say language="ko-KR" voice="Polly.Seoyeon">다음에 다시 연락드릴게요. 감사합니다.</Say><Hangup/>')); }
          reply = said ? await geminiText(c) : '여보세요? 잘 안 들려요.';
        } else if (!c.transcript.length) {
          reply = await geminiText(c); // 첫마디
        } else reply = '여보세요?';
      } catch (e) { log('주고받기 AI 오류', e.message); reply = '죄송해요, 잠시 문제가 생겼어요. 다시 연락드릴게요.'; c.reason = 'AI 오류 ' + e.message; c.ended = true;
        return res.end(xml(`<Say language="ko-KR" voice="Polly.Seoyeon">${esc(reply)}</Say><Hangup/>`)); }
      if (reply && !/^여보세요/.test(reply)) c.transcript.push({ who: 'ai', text: reply });
      const bye = /끊겠습니다|좋은 하루|다시 연락드리겠습니다|안녕히 계세요|마칠게요/.test(reply);
      if (bye) { c.ended = true; c.reason = '마무리 인사'; return res.end(xml(`<Say language="ko-KR" voice="Polly.Seoyeon">${esc(reply)}</Say><Hangup/>`)); }
      return res.end(xml(`<Gather input="speech" language="ko-KR" speechTimeout="auto" actionOnEmptyResult="true" action="https://${c.host}/heard?id=${c.id}" method="POST">`
        + `<Say language="ko-KR" voice="Polly.Seoyeon">${esc(reply)}</Say></Gather>`
        + `<Redirect method="POST">https://${c.host}/heard?id=${c.id}</Redirect>`));
    }
    if (!authed(req)) return json(res, 401, { error: '서버 비밀번호(APP_TOKEN)가 맞지 않아요' });

    if (req.method === 'POST' && u.pathname === '/call') {
      let body = ''; for await (const ch of req) { body += ch; if (body.length > 20000) break; }
      const b = JSON.parse(body || '{}');
      const to = toE164(b.to);
      if (!/^\+\d{8,15}$/.test(to)) return json(res, 400, { error: '전화번호가 이상해요' });
      const today = new Date(Date.now() + 9 * 3600e3).toISOString().slice(0, 10);
      if (today !== day) { day = today; dayCount = 0; }
      if (dayCount >= DAILY_LIMIT) return json(res, 429, { error: `오늘 서버 전화를 ${DAILY_LIMIT}통 다 썼어요` });
      dayCount++;
      const id = crypto.randomBytes(8).toString('hex');
      const c = { id, status: 'calling', transcript: [], to, created: Date.now(), sys: String(b.sys || '').slice(0, 6000) + RULES,
        greet: String(b.greet || '(전화가 연결됐어. 규칙대로 첫마디를 말해.)').slice(0, 500), voice: b.voice || E.GEMINI_VOICE || 'Kore' };
      calls.set(id, c);
      const host = req.headers['x-forwarded-host'] || req.headers.host;
      c.host = host;
      try {
        // 체험판은 Twiml·TimeLimit 같은 옵션을 막아서, 상대가 받으면 Twilio가 /twiml 주소를 읽어 가게 함 (3분 제한은 서버가 직접 끊음)
        const twimlUrl = `https://${host}/twiml?id=${id}`;
        const inline = `<Response><Connect><Stream url="wss://${host}/media"><Parameter name="id" value="${id}"/></Stream></Connect></Response>`;
        const tries = [{ Url: twimlUrl }, { Url: twimlUrl, Method: 'GET' }, { Twiml: inline }];
        let r = null, lastErr = null;
        for (const t of tries) {
          try { r = await twilio('/Calls.json', Object.assign({ To: to, From: E.TWILIO_FROM }, t)); log('전화 요청 방식', Object.keys(t).join('+')); break; }
          catch (e) { lastErr = e; log('전화 요청 거절', Object.keys(t).join('+'), e.message); if (!/^Twilio 400/.test(e.message)) break; }
        }
        if (!r) throw lastErr;
        c.callSid = r.sid; log('전화 걸기', id, mask(to));
        return json(res, 200, { id });
      } catch (e) { c.status = 'failed'; c.reason = e.message; return json(res, 502, { error: e.message }); }
    }

    if (req.method === 'GET' && u.pathname === '/result') {
      const c = calls.get(u.searchParams.get('id'));
      if (!c) return json(res, 404, { error: '없는 통화예요' });
      if (c.callSid && c.status !== 'done' && !c.ws) { // 아직 안 받음: Twilio 상태 확인
        try { const s = await twilio(`/Calls/${c.callSid}.json`); c.twStatus = s.status;
          if (['busy', 'no-answer', 'failed', 'canceled', 'completed'].includes(s.status)) {
            c.status = 'done'; c.reason = c.reason || s.status;
            // 끊긴 이유: Twilio가 통화마다 남기는 오류 기록을 꺼내 옴 (체험판도 됨)
            try {
              const nt = await twilio(`/Calls/${c.callSid}/Notifications.json`);
              const msgs = (nt.notifications || []).map(x => `오류 ${x.error_code}: ${decodeURIComponent(String(x.message_text || '').replace(/\+/g, ' ')).slice(0, 200)}`);
              if (msgs.length) { c.reason += ' / ' + msgs.join(' / '); log('Twilio 오류 기록', c.id, msgs.join(' | ')); }
              else {
                log('Twilio 오류 기록 없음(아직)', c.id, s.status, '통화 ' + (s.duration || 0) + '초');
                const sid = c.callSid, cid = c.id;
                for (const wait of [10000, 40000]) setTimeout(async () => { // 오류 기록은 조금 늦게 생길 때가 있음
                  try { const n2 = await twilio(`/Calls/${sid}/Notifications.json`);
                    const m2 = (n2.notifications || []).map(x => `오류 ${x.error_code}: ${decodeURIComponent(String(x.message_text || '').replace(/\+/g, ' ')).slice(0, 300)}`);
                    log('Twilio 오류 기록 (' + wait / 1000 + '초 뒤)', cid, m2.length ? m2.join(' | ') : '없음');
                  } catch (e) { log('오류 기록 못 읽음', e.message); }
                }, wait);
              }
            } catch (e) { log('오류 기록 못 읽음', e.message); }
          }
        } catch (e) { }
      }
      return json(res, 200, { status: c.status, twStatus: c.twStatus || '', reason: c.reason || '', transcript: c.transcript });
    }

    if (req.method === 'POST' && u.pathname === '/hangup') {
      const c = calls.get(u.searchParams.get('id')); hangup(c, '사용자가 끊음');
      return json(res, 200, { ok: true });
    }
    json(res, 404, { error: 'not found' });
  } catch (e) { log('오류', e.message); json(res, 500, { error: e.message }); }
});

// ── Twilio 미디어 ↔ Gemini 라이브 ──
const wss = new WebSocketServer({ server, path: '/media' });
wss.on('connection', tw => {
  log('Twilio 소리 연결 들어옴');
  let c = null, streamSid = null, gem = null, ready = false;
  const add = (who, t) => {
    if (!c || !t) return;
    const last = c.transcript[c.transcript.length - 1];
    if (last && last.who === who) last.text += t; else c.transcript.push({ who, text: t });
    if (who === 'ai' && /끊겠습니다|좋은 하루|다시 연락드리겠습니다|안녕히 계세요/.test(last && last.who === who ? last.text : t))
      setTimeout(() => hangup(c, '마무리 인사'), 3000);
  };
  const startGemini = async () => {
    const model = await pickModel();
    gem = new WebSocket(`wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=${E.GEMINI_API_KEY}`);
    gem.on('open', () => gem.send(JSON.stringify({ setup: {
      model: 'models/' + model,
      generationConfig: { responseModalities: ['AUDIO'], speechConfig: { voiceConfig: { prebuiltVoiceConfig: { voiceName: c.voice } } } },
      systemInstruction: { parts: [{ text: c.sys }] },
      inputAudioTranscription: {}, outputAudioTranscription: {},
      realtimeInputConfig: { automaticActivityDetection: { startOfSpeechSensitivity: 'START_SENSITIVITY_HIGH', endOfSpeechSensitivity: 'END_SENSITIVITY_HIGH', prefixPaddingMs: 200, silenceDurationMs: 400 } },
    } })));
    gem.on('message', data => {
      let m; try { m = JSON.parse(data.toString()); } catch { return; }
      if (m.setupComplete) {
        ready = true; log('Gemini 준비', c.id);
        gem.send(JSON.stringify({ clientContent: { turns: [{ role: 'user', parts: [{ text: c.greet }] }], turnComplete: true } }));
        return;
      }
      const sc = m.serverContent; if (!sc) return;
      if (sc.interrupted && streamSid) tw.send(JSON.stringify({ event: 'clear', streamSid }));
      if (sc.inputTranscription) add('them', sc.inputTranscription.text);
      if (sc.outputTranscription) add('ai', sc.outputTranscription.text);
      for (const p of (sc.modelTurn && sc.modelTurn.parts) || []) {
        if (p.inlineData && p.inlineData.data && streamSid && tw.readyState === 1) {
          const mu = pcm24kToMulaw(Buffer.from(p.inlineData.data, 'base64'));
          tw.send(JSON.stringify({ event: 'media', streamSid, media: { payload: mu.toString('base64') } }));
        }
      }
    });
    gem.on('close', (code, why) => { log('Gemini 닫힘', code, String(why)); if (c && !c.ended) { c.reason = c.reason || ('AI 연결 끊김 ' + code + ' ' + why); hangup(c, 'AI 연결 끊김'); } });
    gem.on('error', e => log('Gemini 오류', e.message));
  };
  tw.on('message', async data => {
    let m; try { m = JSON.parse(data.toString()); } catch { return; }
    if (m.event === 'start') {
      streamSid = m.start.streamSid;
      c = calls.get((m.start.customParameters || {}).id);
      if (!c) { tw.close(); return; }
      c.ws = true; c.status = 'talking'; log('받음', c.id);
      setTimeout(() => hangup(c, '3분 넘음'), MAX_SEC * 1000);
      startGemini().catch(e => { c.reason = e.message; hangup(c, 'AI 시작 실패'); });
    } else if (m.event === 'media' && ready && gem && gem.readyState === 1) {
      const pcm = mulawToPcm16k(Buffer.from(m.media.payload, 'base64'));
      gem.send(JSON.stringify({ realtimeInput: { audio: { data: pcm.toString('base64'), mimeType: 'audio/pcm;rate=16000' } } }));
    } else if (m.event === 'stop') {
      tw.close();
    }
  });
  tw.on('close', () => {
    if (gem) try { gem.close(); } catch { }
    if (c) { c.status = 'done'; c.ended = true; c.reason = c.reason || '통화 끝'; log('통화 끝', c.id); }
  });
});

// 오래된 통화 기록은 1시간 뒤 지움 (녹취는 앱 기기에만 남김)
setInterval(() => { const t = Date.now(); for (const [k, c] of calls) if (t - c.created > 3600e3) calls.delete(k); }, 600e3);

server.listen(PORT, () => log('쟁부리 AI 전화 서버 시작', PORT));

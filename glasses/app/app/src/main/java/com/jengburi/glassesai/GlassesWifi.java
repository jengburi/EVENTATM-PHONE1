package com.jengburi.glassesai;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiNetworkSpecifier;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** 안경 핫스팟(비밀번호 12345678, 주소 192.168.169.1) 접속과 사진 다운로드. */
public class GlassesWifi {
    static final String PASSWORD = "12345678";
    static final String BASE0 = "http://192.168.169.1/";
    /** wifiOn() 이 이 접두어를 붙여 돌려주면 와이파이 다이렉트(AG66)로 연결 */
    static final String P2P = "P2P:";
    private volatile String BASE = BASE0;
    private android.net.wifi.p2p.WifiP2pManager p2pMgr;
    private android.net.wifi.p2p.WifiP2pManager.Channel p2pCh;
    private boolean p2pOn;
    private android.os.HandlerThread p2pThread;

    private final Context ctx;
    private final GlassesBle.Log log;
    private final ConnectivityManager cm;
    private ConnectivityManager.NetworkCallback cb;
    private Network network;

    public GlassesWifi(Context ctx, GlassesBle.Log log) {
        this.ctx = ctx; this.log = log;
        cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
    }

    /** 휴대폰이 이미 이 와이파이에 붙어 있으면 그 네트워크를 돌려줌 */
    @SuppressWarnings("deprecation")
    private Network findConnected(String ssid) {
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            android.net.wifi.WifiInfo wi = wm.getConnectionInfo();
            String cur = wi == null ? null : wi.getSSID();
            if (cur == null || !cur.replace("\"", "").equals(ssid)) return null;
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return n;
            }
        } catch (Exception ignored) { }
        return null;
    }

    public void connect(String ssid) throws Exception {
        if (ssid.startsWith(P2P)) { connectP2p(ssid.substring(P2P.length())); return; }
        BASE = BASE0;
        Network already = findConnected(ssid);
        if (already != null) { network = already; log.log("이미 " + ssid + " 에 연결돼 있어요"); return; }
        WifiNetworkSpecifier spec = new WifiNetworkSpecifier.Builder()
                .setSsid(ssid).setWpa2Passphrase(PASSWORD).build();
        NetworkRequest req = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(spec).build();
        CountDownLatch ok = new CountDownLatch(1);
        final String[] err = {null};
        cb = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network n) { network = n; ok.countDown(); }
            @Override public void onUnavailable() { err[0] = "안경 와이파이 연결을 거절했거나 찾지 못했어요"; ok.countDown(); }
        };
        log.log("안경 와이파이 연결 중… (처음엔 '연결 허용' 창이 떠요)");
        log.log("연결 창이 뜨면 목록에 " + ssid + " 가 나타날 때까지 기다렸다가 '연결'을 눌러 주세요");
        long t0 = System.currentTimeMillis();
        cm.requestNetwork(req, cb, 90000);
        ok.await(95, TimeUnit.SECONDS);
        if (network != null) { log.log("안경 와이파이 연결 완료"); return; }
        log.log("연결 창 방식 실패 (" + ((System.currentTimeMillis() - t0) / 1000) + "초): " + (err[0] == null ? "시간 초과" : err[0]));
        try { cm.unregisterNetworkCallback(cb); } catch (Exception ignored) { }
        cb = null;
        // 대신: 사용자가 설정에서 직접 연결하면 그 네트워크를 사용
        log.log("👉 설정 → Wi-Fi 에서 " + ssid + " 를 눌러 직접 연결해 주세요 (비밀번호 " + PASSWORD + "). 45초 기다릴게요");
        long end = System.currentTimeMillis() + 45000;
        while (System.currentTimeMillis() < end) {
            Network n = findConnected(ssid);
            if (n != null) { network = n; log.log("직접 연결 확인됨: " + ssid); return; }
            Thread.sleep(1000);
        }
        throw new Exception(err[0] != null ? err[0] : "안경 와이파이 연결 시간 초과");
    }

    public boolean usingOwnRequest() { return cb != null; }

    private byte[] get(String path, int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) open(BASE + path);
        c.setConnectTimeout(timeoutMs); c.setReadTimeout(timeoutMs);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[32768]; int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toByteArray();
        } finally { c.disconnect(); }
    }

    /** 가장 최근 사진의 파일 이름(예: EVENT/2026...jpg). 없으면 null. */
    public String latestPhoto() throws Exception {
        String best = null, bestTime = "";
        for (String[] f : listAll()) {
            if (!f[0].toLowerCase().endsWith(".jpg") && !f[0].toLowerCase().endsWith(".jpeg")) continue;
            String t = f[2].isEmpty() ? f[0] : f[2];
            if (t.compareTo(bestTime) >= 0) { bestTime = t; best = f[0]; }
        }
        log.log(best != null ? "최근 사진: " + best : "안경에 사진이 없어요");
        return best;
    }
    /** AG66 처럼 목록 주소가 다른 안경: 찾아낸 방식 기억 (null=S1Pro JSON) */
    private String listPath = null;

    public java.util.List<String[]> listAll() throws Exception {
        if (listPath == null) {
            try { return listJson(get("app/getfilelist", 8000)); }
            catch (Exception e) {
                if (!p2pOn) throw e;
                log.log("S1Pro 목록 주소가 없어요 (" + shortErr(e) + ") → 안경 서버 살펴보는 중…");
                listPath = probe();
                if (listPath == null) throw new Exception("안경 사진 목록 주소를 못 찾았어요. 이 화면을 캡처해 보내 주세요");
            }
        }
        byte[] body = get(listPath, 8000);
        java.util.List<String[]> out = listGeneric(body);
        if (out.isEmpty()) try { out = listJson(body); } catch (Exception ignored) { }
        log.log("안경 파일 " + out.size() + "개 (" + (listPath.isEmpty() ? "/" : listPath) + ")");
        return out;
    }

    private static String shortErr(Exception e) {
        String m = e.getClass().getSimpleName();
        if (e instanceof java.io.FileNotFoundException) m = "404";
        return m;
    }

    /** 흔한 카메라 서버 주소들을 짧게 두드려 보고 결과를 기록. 파일이 보이는 주소를 돌려줌 */
    private String probe() {
        String[] cands = {"", "app/getfilelist?type=photo", "getfilelist", "app/filelist", "filelist", "files", "file/list", "list",
                "api/filelist", "api/files", "DCIM/", "DCIM/Photo/", "DCIM/PHOTO/", "photo/", "Photo/", "media/", "sd/", "SD/", "mnt/sdcard/",
                "?custom=1&cmd=3015", "cgi-bin/filelist", "index.html"};
        String found = null;
        for (String c : cands) {
            try {
                HttpURLConnection h = (HttpURLConnection) open(BASE + c);
                h.setConnectTimeout(2500); h.setReadTimeout(3000);
                int code = h.getResponseCode();
                String type = h.getContentType();
                byte[] b = new byte[0];
                try (InputStream in = code < 400 ? h.getInputStream() : h.getErrorStream()) {
                    if (in != null) {
                        ByteArrayOutputStream bo = new ByteArrayOutputStream();
                        byte[] buf = new byte[8192]; int n;
                        while ((n = in.read(buf)) > 0 && bo.size() < 200000) bo.write(buf, 0, n);
                        b = bo.toByteArray();
                    }
                } catch (Exception ignored) { }
                h.disconnect();
                String txt = new String(b, 0, Math.min(b.length, 90), "UTF-8").replaceAll("\\s+", " ");
                log.log("/" + c + " → " + code + " " + (type == null ? "" : type) + " " + b.length + "B " + txt);
                if (found == null && code == 200 && (!listGeneric(b).isEmpty() || looksJsonList(b))) found = c;
            } catch (Exception e) {
                log.log("/" + c + " → " + shortErr(e));
                if (c.isEmpty() && (e instanceof java.net.ConnectException || e instanceof java.net.SocketTimeoutException)) {
                    log.log("안경 80번 포트가 닫혀 있어요");
                    break;
                }
            }
        }
        return found;
    }

    private static boolean looksJsonList(byte[] b) {
        try { return !listJson(b).isEmpty(); } catch (Exception e) { return false; }
    }

    /** HTML 목록(href) / 노바텍 XML(NAME, FPATH) 에서 jpg·mp4 파일 이름 뽑기 */
    private static java.util.List<String[]> listGeneric(byte[] body) {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        String t;
        try { t = new String(body, "UTF-8"); } catch (Exception e) { return out; }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)(?:href=\"|<FPATH>|\"(?:path|url|name|file)\"\\s*:\\s*\")([^\"<]+?\\.(?:jpe?g|mp4|mov|avi))").matcher(t);
        while (m.find()) {
            String n = m.group(1).replace('\\', '/');
            if (n.matches("(?i)^[A-Z]:/.*")) n = n.substring(3);
            if (n.startsWith("/")) n = n.substring(1);
            if (seen.add(n)) out.add(new String[]{n, "0", ""});
        }
        return out;
    }

    private static java.util.List<String[]> listJson(byte[] raw) throws Exception {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        JSONObject root = new JSONObject(new String(raw, "UTF-8"));
        JSONArray info = root.optJSONArray("info");
        if (info != null) for (int i = 0; i < info.length(); i++) {
            JSONArray files = info.getJSONObject(i).optJSONArray("files");
            if (files == null) continue;
            for (int j = 0; j < files.length(); j++) {
                JSONObject f = files.getJSONObject(j);
                out.add(new String[]{f.optString("name"), String.valueOf(f.optLong("size")), f.optString("createtimestr")});
            }
        }
        return out;
    }

    /** S1Pro: 가장 최근 동영상 이름 */
    public String latestVideo() throws Exception {
        String best = null, bestTime = "";
        for (String[] f : listAll()) {
            String l = f[0].toLowerCase();
            if (!(l.endsWith(".mp4") || l.endsWith(".mov") || l.endsWith(".avi"))) continue;
            String t = f[2].isEmpty() ? f[0] : f[2];
            if (t.compareTo(bestTime) >= 0) { bestTime = t; best = f[0]; }
        }
        log.log(best != null ? "최근 영상: " + best : "안경에 영상이 없어요");
        return best;
    }

    /** 큰 파일은 메모리 대신 파일로 저장 */
    public void downloadTo(String name, java.io.File dst) throws Exception {
        HttpURLConnection c = (HttpURLConnection) open(BASE + name);
        c.setConnectTimeout(15000); c.setReadTimeout(60000);
        try (InputStream in = c.getInputStream(); java.io.FileOutputStream o = new java.io.FileOutputStream(dst)) {
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
        } finally { c.disconnect(); }
    }

    // ---- M88 (FTP) ----
    /** 와이파이에 붙은 직후엔 안경 FTP 서버가 아직 안 떠 있을 수 있어서 1초 간격으로 다시 시도 */
    private Ftp openFtp() throws Exception {
        Exception last = null;
        for (int i = 1; i <= 15; i++) {
            try {
                Ftp f = new Ftp(network);
                if (i > 1) log.log("안경 파일 서버 접속 성공 (" + i + "번째)");
                return f;
            } catch (Exception e) {
                last = e;
                if (i == 1) log.log("안경 파일 서버 준비 기다리는 중…");
                Thread.sleep(1000);
            }
        }
        throw new Exception("안경 파일 서버에 접속하지 못했어요: " + (last == null ? "" : last.getMessage()));
    }
    public String latestPhotoFtp() throws Exception {
        try (Ftp f = openFtp()) {
            String best = null;
            for (String n : f.list()) {
                String l = n.toLowerCase();
                if (!(l.endsWith(".jpg") || l.endsWith(".jpeg"))) continue;
                if (best == null || n.compareTo(best) > 0) best = n;
            }
            log.log(best != null ? "최근 사진: " + best : "안경에 사진이 없어요");
            return best;
        }
    }
    /** 안경에 있는 가장 최근 동영상 (.mp4) */
    public String latestVideoFtp() throws Exception {
        try (Ftp f = openFtp()) {
            String best = null;
            for (String n : f.list()) {
                if (!n.toLowerCase().endsWith(".mp4")) continue;
                if (best == null || n.compareTo(best) > 0) best = n;
            }
            log.log(best != null ? "최근 영상: " + best : "안경에 영상이 없어요");
            return best;
        }
    }

    public byte[] downloadFtp(String name) throws Exception {
        try (Ftp f = openFtp()) {
            byte[] b = f.retr(name);
            log.log("사진 받음 (" + (b.length / 1024) + "KB)");
            return b;
        }
    }
    public java.util.List<String> listFtp() throws Exception { try (Ftp f = openFtp()) { return f.list(); } }
    public void downloadFtpTo(String name, java.io.File dst) throws Exception { try (Ftp f = openFtp()) { f.retrTo(name, dst); } }

    public byte[] download(String name) throws Exception {
        byte[] b = get(name, 20000);
        log.log("사진 받음 (" + (b.length / 1024) + "KB)");
        return b;
    }

    private java.net.URLConnection open(String u) throws Exception {
        // 와이파이 다이렉트는 따로 Network 객체가 없어서 기본 경로(192.168.49.x → p2p 인터페이스)로 보낸다
        return network != null ? network.openConnection(new URL(u)) : new URL(u).openConnection();
    }

    /** AG66: 와이파이 다이렉트로 안경(그룹 주인)에 붙고, 안경 주소를 BASE 로 쓴다. */
    @android.annotation.SuppressLint("MissingPermission")
    private void connectP2p(String devName) throws Exception {
        String p2pDev = "";
        int bar = devName.indexOf('|');
        if (bar >= 0) { p2pDev = devName.substring(bar + 1); devName = devName.substring(0, bar); }
        final android.net.wifi.p2p.WifiP2pManager m = (android.net.wifi.p2p.WifiP2pManager) ctx.getApplicationContext().getSystemService(Context.WIFI_P2P_SERVICE);
        if (m == null) throw new Exception("이 휴대폰은 와이파이 다이렉트를 지원하지 않아요");
        if (android.os.Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(android.Manifest.permission.NEARBY_WIFI_DEVICES) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            throw new Exception("'근처 기기' 권한이 꺼져 있어요. 설정 → 애플리케이션 → 쟁부리AI안경 → 권한 → 근처 기기 → 허용 해 주세요");
        if (ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED && android.os.Build.VERSION.SDK_INT < 33)
            throw new Exception("위치 권한이 필요해요 (와이파이 다이렉트 찾기)");
        p2pMgr = m;
        if (p2pThread == null) { p2pThread = new android.os.HandlerThread("p2p"); p2pThread.start(); }
        p2pCh = m.initialize(ctx.getApplicationContext(), p2pThread.getLooper(), null);
        String ip = p2pGroupOwnerIp(2);
        if (ip == null) {
            log.log("와이파이 다이렉트로 " + (p2pDev.isEmpty() ? devName : p2pDev) + " 찾는 중… (최대 40초)");
            m.stopPeerDiscovery(p2pCh, null);
            Thread.sleep(300);
            android.net.wifi.p2p.WifiP2pDevice target = null;
            long end = System.currentTimeMillis() + 40000, nextDisc = 0;
            java.util.Set<String> seen = new java.util.LinkedHashSet<>();
            while (target == null && System.currentTimeMillis() < end) {
                if (System.currentTimeMillis() >= nextDisc) {
                    final int[] res = {-9};
                    final CountDownLatch dl = new CountDownLatch(1);
                    m.discoverPeers(p2pCh, new android.net.wifi.p2p.WifiP2pManager.ActionListener() {
                        public void onSuccess() { res[0] = -1; dl.countDown(); }
                        public void onFailure(int r) { res[0] = r; dl.countDown(); }
                    });
                    dl.await(3, TimeUnit.SECONDS);
                    if (res[0] >= 0) log.log("와이파이 다이렉트 찾기 실패 (" + (res[0] == 2 ? "휴대폰이 바빠요" : res[0] == 1 ? "지원 안 함" : "오류 " + res[0]) + ") · 다시 시도");
                    nextDisc = System.currentTimeMillis() + (res[0] == -1 ? 10000 : 3000);
                }
                final android.net.wifi.p2p.WifiP2pDeviceList[] got = {null};
                final CountDownLatch l = new CountDownLatch(1);
                m.requestPeers(p2pCh, pl -> { got[0] = pl; l.countDown(); });
                l.await(3, TimeUnit.SECONDS);
                if (got[0] != null) for (android.net.wifi.p2p.WifiP2pDevice d : got[0].getDeviceList()) {
                    String n = d.deviceName == null ? "" : d.deviceName;
                    if (seen.add(n)) log.log("주변 와이파이 다이렉트 기기: " + (n.isEmpty() ? "(이름 없음)" : n));
                    if (n.equalsIgnoreCase(devName) || (!p2pDev.isEmpty() && n.equalsIgnoreCase(p2pDev))) target = d;
                    else if (target == null && n.toUpperCase().startsWith("DH-WI-")) target = d;
                    else if (target == null && n.toUpperCase().startsWith("AG66")) target = d;
                }
                if (target == null) Thread.sleep(1000);
            }
            if (target == null) throw new Exception("와이파이 다이렉트에서 안경(" + devName + ")이 안 보여요"
                    + (seen.isEmpty() ? ". 휴대폰 와이파이와 위치를 켜고, EYEVUE 앱을 완전히 끈 뒤 다시 해 보세요" : " (보인 기기 " + seen.size() + "개)"));
            android.net.wifi.p2p.WifiP2pConfig cfg = new android.net.wifi.p2p.WifiP2pConfig();
            cfg.deviceAddress = target.deviceAddress;
            cfg.wps.setup = android.net.wifi.WpsInfo.PBC;
            // EYEVUE 와 똑같이: 그룹 주인 선호값은 기본(-1), 찾기 도중에 바로 연결 요청
            log.log("안경 상태: " + p2pStatus(target.status) + " · 연결 방식 PBC=" + target.wpsPbcSupported() + " · 그룹주인=" + target.isGroupOwner());
            for (int attempt = 1; attempt <= 3 && ip == null; attempt++) {
                final int[] res = {-9};
                final CountDownLatch cl = new CountDownLatch(1);
                m.connect(p2pCh, cfg, new android.net.wifi.p2p.WifiP2pManager.ActionListener() {
                    public void onSuccess() { res[0] = -1; cl.countDown(); }
                    public void onFailure(int r) { res[0] = r; cl.countDown(); }
                });
                cl.await(5, TimeUnit.SECONDS);
                log.log("연결 요청 " + attempt + "회: " + (res[0] == -1 ? "접수됨" : res[0] == 2 ? "거절(휴대폰이 바빠요)" : res[0] == -9 ? "응답 없음" : "거절(오류 " + res[0] + ")"));
                if (res[0] == -1) ip = p2pGroupOwnerIp(25);
                if (ip != null) break;
                // 실패: 안경 상태를 보고 취소 후 다시 찾기
                android.net.wifi.p2p.WifiP2pDevice now = findPeer(m, target.deviceAddress);
                log.log("연결 안 됨 · 안경 상태: " + (now == null ? "목록에서 사라짐" : p2pStatus(now.status)));
                m.cancelConnect(p2pCh, null);
                Thread.sleep(1500);
                m.discoverPeers(p2pCh, null);
                Thread.sleep(3500);
            }
            if (ip == null) throw new Exception("와이파이 다이렉트 연결이 안 됐어요");
        }
        p2pOn = true; network = null;
        BASE = "http://" + ip + "/";
        log.log("와이파이 다이렉트 연결됨 (안경 주소 " + ip + ")");
        Thread.sleep(800);
    }

    static String p2pStatus(int st) {
        switch (st) { case 0: return "연결됨"; case 1: return "초대됨"; case 2: return "실패"; case 3: return "연결 가능"; case 4: return "사용 불가"; default: return "알 수 없음(" + st + ")"; }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private android.net.wifi.p2p.WifiP2pDevice findPeer(android.net.wifi.p2p.WifiP2pManager m, String addr) throws InterruptedException {
        final android.net.wifi.p2p.WifiP2pDevice[] f = {null};
        final CountDownLatch l = new CountDownLatch(1);
        m.requestPeers(p2pCh, pl -> {
            if (pl != null) for (android.net.wifi.p2p.WifiP2pDevice d : pl.getDeviceList()) if (addr.equalsIgnoreCase(d.deviceAddress)) f[0] = d;
            l.countDown();
        });
        l.await(3, TimeUnit.SECONDS);
        return f[0];
    }

    private String lastSt;
    private String p2pGroupOwnerIp(int sec) throws InterruptedException {
        long end = System.currentTimeMillis() + sec * 1000L;
        do {
            final String[] ip = {null};
            final CountDownLatch l = new CountDownLatch(1);
            final String[] st = {null};
            p2pMgr.requestConnectionInfo(p2pCh, info -> {
                if (info != null && info.groupFormed && !info.isGroupOwner && info.groupOwnerAddress != null)
                    ip[0] = info.groupOwnerAddress.getHostAddress();
                if (info != null && info.groupFormed && info.isGroupOwner) st[0] = "휴대폰이 그룹 주인이 됨 (안경 주소를 모름)";
                l.countDown();
            });
            l.await(3, TimeUnit.SECONDS);
            if (ip[0] != null) return ip[0];
            if (st[0] != null && !st[0].equals(lastSt)) { lastSt = st[0]; log.log(st[0]); }
            Thread.sleep(700);
        } while (System.currentTimeMillis() < end);
        return null;
    }

    public void disconnect() {
        if (p2pOn && p2pMgr != null) { try { p2pMgr.removeGroup(p2pCh, null); } catch (Exception ignored) { } }
        p2pOn = false; BASE = BASE0; listPath = null;
        if (cb != null) { try { cm.unregisterNetworkCallback(cb); } catch (Exception ignored) { } }
        cb = null; network = null;
    }

    /** 집 와이파이 등 인터넷 되는 네트워크로 돌아올 때까지 대기. */
    public boolean waitForInternet(int sec) throws InterruptedException {
        long end = System.currentTimeMillis() + sec * 1000L;
        while (System.currentTimeMillis() < end) {
            Network n = cm.getActiveNetwork();
            NetworkCapabilities nc = n == null ? null : cm.getNetworkCapabilities(n);
            if (nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return true;
            Thread.sleep(500);
        }
        return false;
    }
}

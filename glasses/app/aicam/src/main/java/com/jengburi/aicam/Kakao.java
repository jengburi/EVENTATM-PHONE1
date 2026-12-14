package com.jengburi.aicam;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/** 카카오 로컬 키워드 검색 (가게 이름·종류로 근처 가게 찾기). 키는 사용자가 설정에 넣은 REST API 키만 씀. */
public class Kakao {
    public static class Place { public String name, phone, address, distance; }

    public static List<Place> search(String restKey, String query, Double lat, Double lng) throws Exception {
        String u = "https://dapi.kakao.com/v2/local/search/keyword.json?size=10&query=" + URLEncoder.encode(query, "UTF-8");
        if (lat != null && lng != null) u += "&x=" + lng + "&y=" + lat + "&radius=5000&sort=distance";
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(10000); c.setReadTimeout(10000);
        c.setRequestProperty("Authorization", "KakaoAK " + restKey.trim());
        int code = c.getResponseCode();
        InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[8192]; int n;
        while (in != null && (n = in.read(b)) > 0) bo.write(b, 0, n);
        String body = bo.toString("UTF-8");
        if (code == 401) throw new Exception("카카오 키가 맞지 않아요 (401)");
        if (code == 403) throw new Exception("카카오맵 사용이 꺼져 있어요. 카카오 개발자 사이트에서 '카카오맵'을 켜 주세요 (403)");
        if (code >= 400) throw new Exception("카카오 검색 오류 " + code);
        JSONArray docs = new JSONObject(body).getJSONArray("documents");
        List<Place> out = new ArrayList<>();
        for (int i = 0; i < docs.length(); i++) {
            JSONObject d = docs.getJSONObject(i);
            Place p = new Place();
            p.name = d.optString("place_name");
            p.phone = d.optString("phone");
            p.address = d.optString("road_address_name", d.optString("address_name"));
            String dist = d.optString("distance");
            if (!dist.isEmpty()) { int m = Integer.parseInt(dist); p.distance = m >= 1000 ? String.format(java.util.Locale.US, "%.1fkm", m / 1000.0) : m + "m"; }
            else p.distance = "";
            out.add(p);
        }
        return out;
    }
}

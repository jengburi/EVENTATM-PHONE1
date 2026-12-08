package com.jengburi.glassesai;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;

/**
 * 쟁부리 AI 과외 앱이 이 앱에 저장된 Gemini 키를 가져갈 수 있게 해 주는 통로.
 * 같은 서명(쟁부리가 만든 앱)만 읽을 수 있음 (signature 권한).
 */
public class KeyProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }

    @Override public Cursor query(Uri uri, String[] p, String s, String[] a, String o) {
        android.content.SharedPreferences prefs = getContext().getSharedPreferences("glassesai", android.content.Context.MODE_PRIVATE);
        MatrixCursor c = new MatrixCursor(new String[]{"key", "model", "paid", "uploadUrl", "uploadKey", "claudeKey", "claudeModel", "claudeOn"});
        c.addRow(new Object[]{prefs.getString("key", ""), prefs.getString("model", ""), prefs.getBoolean("paidKey", false) ? 1 : 0,
                prefs.getString("uploadUrl", ""), prefs.getString("uploadKey", ""),
                prefs.getString("claudeKey", ""), prefs.getString("claudeModel", ""), prefs.getBoolean("claudeOn", false) ? 1 : 0});
        return c;
    }

    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues v) { return null; }
    @Override public int delete(Uri uri, String s, String[] a) { return 0; }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) { return 0; }
}

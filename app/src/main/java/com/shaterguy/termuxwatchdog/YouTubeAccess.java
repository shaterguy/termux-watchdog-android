package com.shaterguy.termuxwatchdog;

import android.accounts.Account;
import android.content.Context;
import android.content.SharedPreferences;
import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.common.api.Scope;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONObject;

final class YouTubeAccess {
    static final String UPLOAD="https://www.googleapis.com/auth/youtube.upload";
    static final String MANAGE="https://www.googleapis.com/auth/youtube.force-ssl";
    private static final String CHANNEL="b4496366228c352386dce67c8c2c7c077038f170fd5b0b98b09c59692788c8f8";

    private static volatile boolean saveFailed;
    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("youtube_link",Context.MODE_PRIVATE);
    }
    static boolean save(Context c,String name,String title) {
        synchronized(NativeAuthBridge.deliveryLock()) {
            NativeAuthBridge.deliveryLock().revoke();
            saveFailed=!prefs(c).edit().putString("account",name).putString("title",title).commit();
            return !saveFailed;
        }
    }
    static AuthorizationRequest scopes(String name) {
        return AuthorizationRequest.builder().setAccount(new Account(name,"com.google"))
                .setOptOutIncludingGrantedScopes(true)
                .setRequestedScopes(Arrays.asList(new Scope(UPLOAD),new Scope(MANAGE))).build();
    }
    static String credential(AuthorizationResult r) {
        if(r==null || r.hasResolution() || r.getGrantedScopes()==null
                || !r.getGrantedScopes().containsAll(Arrays.asList(UPLOAD,MANAGE))
                || !AuthProtocol.validToken(r.getAccessToken())) return null;
        for(String scope:r.getGrantedScopes()) if(!UPLOAD.equals(scope) && !MANAGE.equals(scope)) return null;
        return r.getAccessToken();
    }
    static boolean matches(String id) throws Exception {
        byte[] digest=MessageDigest.getInstance("SHA-256").digest(id.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex=new StringBuilder();
        for(byte b:digest) hex.append(Integer.toHexString(256+(b&255)).substring(1));
        return CHANNEL.equals(hex.toString());
    }
    static final class Check {
        final String title,error;
        Check(String title,String error){this.title=title; this.error=error;}
    }
    static Check verify(String token) {
        try {
            URL endpoint=new URL("https://www.googleapis.com/youtube/v3/channels?part=id,snippet&mine=true&maxResults=2&fields=nextPageToken,items(id,snippet(title))");
            HttpsURLConnection con=(HttpsURLConnection)endpoint.openConnection();
            try {
                con.setUseCaches(false);
                con.setInstanceFollowRedirects(false);
                con.setConnectTimeout(5000);
                con.setReadTimeout(5000);
                con.setRequestProperty("Authorization","Bearer "+token);
                int status=con.getResponseCode();
                if(status!=200) return new Check(null,"채널 조회 실패 (HTTP "+status+") · YouTube Data API 설정과 권한을 확인하세요.");
                try(InputStream in=con.getInputStream()) {
                    ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                    byte[] buf=new byte[2048];
                    for(int n;(n=in.read(buf))!=-1;) {
                        if(bytes.size()+n>65536) throw new java.io.IOException();
                        bytes.write(buf,0,n);
                    }
                    JSONObject json=new JSONObject(bytes.toString("UTF-8"));
                    JSONArray list=json.optJSONArray("items");
                    if(list==null || list.length()!=1 || json.has("nextPageToken") ||
                            !matches(list.getJSONObject(0).getString("id")))
                        return new Check(null,"대상 채널을 확인하지 못했습니다. 채널 소유 계정을 선택하세요.");
                    return new Check(list.getJSONObject(0).getJSONObject("snippet").getString("title"),null);
                }
            } finally { con.disconnect(); }
        } catch(Exception ignored) { return new Check(null,"채널 조회에 실패했습니다. 네트워크를 확인한 뒤 다시 시도하세요."); }
    }
    // No resolution UI, persistence or Drive fallback on binder requests.
    static CompletableFuture<AuthCoordinator.Result> silent(Context c) {
        CompletableFuture<AuthCoordinator.Result> out=new CompletableFuture<>();
        AuthCoordinator.Result denied=AuthCoordinator.Result.error("AUTH_REAUTH_REQUIRED");
        String name=prefs(c).getString("account","");
        if(saveFailed || name.isEmpty()) return CompletableFuture.completedFuture(denied);
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(()->out.complete(AuthCoordinator.Result.error("AUTH_TIMEOUT")),7500);
        try {
            Identity.getAuthorizationClient(c.getApplicationContext()).authorize(scopes(name)).addOnCompleteListener(t->{
                if(out.isDone()) return;
                String token=t.isSuccessful()?credential(t.getResult()):null;
                if(token==null) { out.complete(denied); return; }
                CompletableFuture.supplyAsync(()->verify(token)).whenComplete((check,e)->
                    out.complete(e==null && check.error==null?AuthCoordinator.Result.token(token):denied));
            });
        } catch(RuntimeException ignored) { out.complete(denied); }
        return out;
    }
}

package com.shaterguy.termuxwatchdog;

import android.accounts.AccountManager;
import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.common.api.ApiException;
import java.util.concurrent.CompletableFuture;

final class YouTubePanel {
    private static final int PICK=4812, GRANT=4813;
    private final Activity activity;
    private final TextView status;
    private final Button connect,unlink,reportButton; private boolean reports;
    private String account;
    private int pending;
    YouTubePanel(Activity a,WatchdogUi ui,LinearLayout parent) {
        activity=a;
        LinearLayout card=ui.card(parent,"YouTube 채널 연결","업로드와 채널 관리 권한을 요청합니다. 채널 확인 후 Termux 연결이 켜져 있을 때만 인증을 전달합니다.");
        status=ui.value(card,"연결 상태");
        connect=ui.button(card,"계정 선택 및 채널 확인",true,this::pick);
        reportButton=ui.button(card,"YouTube 분석 읽기 권한 연결",false,()->{
            account=YouTubeAccess.prefs(activity).getString("account","");
            if(account.isEmpty()) { finish("채널을 먼저 연결하세요."); return; }
            reports=true; busy();
            try {
                Identity.getAuthorizationClient(activity).authorize(YouTubeAccess.scopes(account,true))
                    .addOnCompleteListener(t->{if(!gone()){if(t.isSuccessful()) accept(t.getResult(),true);else failed(t.getException());}});
            } catch(RuntimeException e) { failed(e); }
        });
        unlink=ui.button(card,"이 기기에서 연결 해제",false,()->{
            if(YouTubeAccess.save(activity,null,null)) finish("이 기기에서 연결을 해제했습니다. Google에서 부여한 권한은 유지됩니다.");
            else finish("설정을 저장하지 못했습니다.");
        });
        finish("");
    }
    void restore(Bundle state) {
        if(state==null) return;
        reports=state.getBoolean("yt_reports",false); pending=state.getInt("yt_pending",0);
        account=state.getString("yt_account");
        if(pending!=0) busy();
    }
    void save(Bundle state) {
        state.putBoolean("yt_reports",reports); state.putInt("yt_pending",pending);
        if(pending==GRANT) state.putString("yt_account",account);
    }
    private boolean gone(){return activity.isFinishing() || activity.isDestroyed();}
    private void busy(){
        reportButton.setEnabled(false); connect.setEnabled(false); unlink.setEnabled(false);
        status.setText("계정과 채널을 확인하고 있습니다.");
    }
    private void finish(String message) {
        account=null; pending=0; reports=false;
        String title=YouTubeAccess.prefs(activity).getString("title",null);
        status.setText((title==null?"연결된 채널 없음":"저장된 채널 · "+title)+(message.isEmpty()?"":"\n"+message));
        reportButton.setEnabled(title!=null); reportButton.setText(YouTubeAccess.analyticsAllowed(activity)?"분석 읽기 권한 다시 확인":"YouTube 분석 읽기 권한 연결"); connect.setEnabled(true); unlink.setEnabled(title!=null);
    }
    private void pick(){
        busy(); pending=PICK;
        try {
            activity.startActivityForResult(AccountManager.newChooseAccountIntent(null,null,
                    new String[]{"com.google"},null,null,null,null),PICK);
        } catch(RuntimeException e) { finish("Google 계정 선택 화면을 열 수 없습니다."); }
    }
    boolean result(int code,int result,Intent data) {
        if(code!=PICK && code!=GRANT) return false;
        if(pending!=code) return true;
        pending=0;
        if(result!=Activity.RESULT_OK || data==null) { finish("연결을 취소했습니다."); return true; }
        try {
            if(code==PICK) {
                account=data.getStringExtra(AccountManager.KEY_ACCOUNT_NAME);
                if(account==null || account.isEmpty()) { finish("계정을 선택하세요."); return true; }
                Identity.getAuthorizationClient(activity).authorize(YouTubeAccess.scopes(account,false))
                    .addOnCompleteListener(t->{
                        if(gone()) return;
                        if(t.isSuccessful()) accept(t.getResult(),true);
                        else failed(t.getException());
                    });
            } else if(account!=null) accept(Identity.getAuthorizationClient(activity).getAuthorizationResultFromIntent(data),false);
            else finish("계정을 다시 선택하세요.");
        } catch(Exception e){ failed(e); }
        return true;
    }
    private void failed(Exception e) {
        finish("Google 승인 실패"+(e instanceof ApiException?" · 코드 "+((ApiException)e).getStatusCode():""));
    }
    private void accept(AuthorizationResult r,boolean interactive) {
        if(r!=null && r.hasResolution() && interactive && r.getPendingIntent()!=null) {
            pending=GRANT;
            try { activity.startIntentSenderForResult(r.getPendingIntent().getIntentSender(),GRANT,null,0,0,0); }
            catch(Exception e) { failed(e); }
            return;
        }
        String token=YouTubeAccess.credential(r,reports);
        if(token==null) { finish("YouTube 권한 범위를 확인하지 못했습니다."); return; }
        CompletableFuture.supplyAsync(()->YouTubeAccess.verify(token)).whenComplete((check,e)->activity.runOnUiThread(()->{
            if(gone()) return;
            if(e!=null) finish("채널을 확인하지 못했습니다.");
            else if(check.error!=null) finish(check.error);
            else if(reports) finish(YouTubeAccess.allowReports(activity,account)?"분석 읽기 권한 연결 완료":"분석 설정 저장 실패"); else finish(YouTubeAccess.save(activity,account,check.title)?"채널 확인 완료":"설정을 저장하지 못했습니다.");
        }));
    }
}

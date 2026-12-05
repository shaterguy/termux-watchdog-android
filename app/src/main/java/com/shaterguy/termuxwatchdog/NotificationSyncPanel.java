package com.shaterguy.termuxwatchdog;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.provider.DocumentsContract;
import android.widget.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

final class NotificationSyncPanel {
    static final int PICK=41314;
    private static final ExecutorService io=Executors.newSingleThreadExecutor();
    private final MainActivity a;private final NotificationSources s;private final TextView status;private final Switch toggle;
    private final Button pick,dest,now;
    private boolean changing,validating,visible,connected;
    private ConnectivityManager.NetworkCallback callback;
    NotificationSyncPanel(MainActivity a,WatchdogUi ui,LinearLayout page){
        this.a=a;s=new NotificationSources(a);LinearLayout card=ui.card(page,"알림 파일 동기화","선택한 폴더의 날짜별 알림 기록을 내 비공개 Google Drive 폴더에 백업합니다.");
        ui.note(card,"원본은 보통 내장 저장공간 → Documents → NotificationLog에 있습니다. 다른 파일은 보내지 않습니다. 자동복구를 중지해도 이 설정은 유지됩니다.");
        toggle=new Switch(a);toggle.setText("알림 파일 동기화");toggle.setTextColor(ui.ink);toggle.setMinHeight((int)(48*a.getResources().getDisplayMetrics().density));card.addView(toggle);
        status=ui.value(card,"동기화 상태");
        pick=ui.button(card,"원본 폴더 선택",false,this::pick);
        ui.button(card,"동기화용 Google 인증 확인",false,()->new AlertDialog.Builder(a).setTitle("알림 기록 동기화 인증").setMessage("이 앱의 기존 Google Drive 권한을 확인합니다. 승인이 필요한 경우에만 Google 화면을 엽니다. Termux 인증 전달이나 자동복구 설정은 바뀌지 않습니다.").setNegativeButton("취소",null).setPositiveButton("확인",(dialog,which)->a.authorizeNotificationSyncFromUi()).show());
        dest=ui.button(card,"Drive 폴더 연결",false,this::dest);
        now=ui.button(card,"지금 동기화",false,()->{NotificationSyncJob.request(a,this);refresh();});
        toggle.setOnCheckedChangeListener((v,yes)->{if(changing)return;
            if(yes&&(!s.grant()||!NotificationDrive.legalId(s.dest()))){s.status("먼저 원본 폴더와 비공개 Drive 폴더를 연결해 주세요.");refresh();return;}
            NotificationSyncJob.setEnabled(a,this,yes);refresh();
        });refresh();
    }
    void foregroundEntered(){
        if(!visible){
            visible=true;connected=false;
            ConnectivityManager m=NotificationSyncJob.connectivity(a);
            if(m!=null){
                callback=new ConnectivityManager.NetworkCallback(){
                    @Override public void onCapabilitiesChanged(Network n,NetworkCapabilities caps){
                        boolean next=NotificationSyncJob.verifiedNetwork(caps);
                        a.runOnUiThread(()->{
                            if(callback!=this||!visible)return;
                            boolean recovered=next&&!connected;connected=next;
                            if(recovered)NotificationSyncJob.foregroundEntered(a,NotificationSyncPanel.this);
                            refresh();
                        });
                    }
                    @Override public void onLost(Network n){
                        a.runOnUiThread(()->{if(callback==this&&visible){connected=false;refresh();}});
                    }
                };
                try{m.registerDefaultNetworkCallback(callback);}catch(RuntimeException ex){callback=null;}
            }
        }
        NotificationSyncJob.foregroundEntered(a,this);refresh();
    }
    void foregroundExited(){
        visible=false;
        ConnectivityManager.NetworkCallback old=callback;callback=null;
        ConnectivityManager m=NotificationSyncJob.connectivity(a);
        if(old!=null&&m!=null)try{m.unregisterNetworkCallback(old);}catch(RuntimeException ignored){}
        NotificationSyncJob.foregroundExited(a,this);
    }
    void authorizationSucceeded(){
        if(!s.enabled())return;
        if(visible)NotificationSyncJob.request(a,this);
        else s.pref.edit().putBoolean("launch_pending",true).apply();
    }
    void refresh(){changing=true;toggle.setChecked(s.enabled());changing=false;toggle.setEnabled(!validating);pick.setEnabled(!s.enabled()&&!validating);dest.setEnabled(!s.enabled()&&!validating);now.setEnabled(s.enabled());
        status.setText((s.grant()?"원본 연결됨":"원본 미연결")+" · "+(s.dest().isEmpty()?"Drive 미연결":"Drive 연결됨")+"\n"+NotificationSyncJob.status(a,s));}
    private void pick(){Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        i.putExtra(DocumentsContract.EXTRA_INITIAL_URI,DocumentsContract.buildDocumentUri("com.android.externalstorage.documents","primary:Documents/NotificationLog"));
        a.startActivityForResult(i,PICK);}
    void picked(Intent i){if(s.enabled()||i==null)return;try{s.grant(i.getData(),i.getFlags());s.status("원본 폴더를 연결했습니다.");}catch(Exception ex){s.status("내장 저장공간의 알림 기록 하위 폴더를 선택해 주세요.");}refresh();}
    private static String parse(String in){String x=in.trim();if(NotificationDrive.legalId(x))return x;Uri u=Uri.parse(x);if(!"https".equals(u.getScheme())||!"drive.google.com".equals(u.getHost()))return "";java.util.List<String> seg=u.getPathSegments();int at=seg.indexOf("folders");if(at<0||at!=seg.size()-2)return "";String id=seg.get(at+1);return NotificationDrive.legalId(id)?id:"";}
    private void dest(){EditText et=new EditText(a);et.setSingleLine(true);et.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_URI);et.setHint("Drive 폴더 링크 또는 ID");
        new AlertDialog.Builder(a).setTitle("내 비공개 Drive 폴더 연결").setMessage("기존 ‘휴대폰 알림’ 폴더의 링크 또는 ID를 입력하세요. 내가 소유하고 공유하지 않은 폴더만 사용할 수 있습니다.").setView(et).setNegativeButton("취소",null).setPositiveButton("폴더 확인",(di,w)->{
            String id=parse(et.getText().toString());if(id.isEmpty()){s.status("Google Drive 폴더 링크 또는 ID를 확인해 주세요.");refresh();return;}
            validating=true;s.status("Drive 폴더를 확인하고 있습니다.");refresh();io.execute(()->{
                String msg;try{new NotificationDrive(a,()->{}).checkFolder(id);
                    if(!s.enabled()&&s.pref.edit().putString("dest",id).commit())msg="비공개 Drive 폴더를 연결했습니다.";else msg="폴더 연결을 저장하지 못했습니다.";
                }catch(NotificationDrive.AuthNeeded e){msg="Google 인증이 필요합니다. 동기화용 Google 인증 확인을 눌러 주세요.";}catch(Exception e){msg="Drive 폴더의 소유권·공유 상태 또는 네트워크를 확인해 주세요.";}
                s.status(msg);a.runOnUiThread(()->{validating=false;if(!a.isDestroyed()&&!a.isFinishing())refresh();});
            });
        }).show();}
}
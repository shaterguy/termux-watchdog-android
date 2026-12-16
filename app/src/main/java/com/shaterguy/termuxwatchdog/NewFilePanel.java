package com.shaterguy.termuxwatchdog;

import android.app.AlertDialog;
import android.content.*;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.widget.*;
import java.text.SimpleDateFormat;
import java.util.*;

final class NewFilePanel {
    static final int PICK=41315;
    private final MainActivity activity;
    private final SharedPreferences p;
    private final Switch toggle;
    private final TextView status;
    private final Button source,dest,now;
    private boolean changing;

    NewFilePanel(MainActivity a,WatchdogUi ui,LinearLayout page){
        activity=a;
        p=NewFileJob.settings(a);
        LinearLayout card=ui.card(page,"새 파일 자동 업로드",
                "처음 켜면 기존 파일은 건너뜁니다. 이후 15분마다 선택한 폴더에 새로 들어온 파일을 모두 올립니다.");
        ui.note(card,"하위 폴더는 제외합니다. 같은 폴더 조합으로 다시 켜면 중지한 동안 추가된 파일도 올립니다.");
        toggle=new Switch(a);
        toggle.setText("새 파일 자동 업로드");
        toggle.setTextColor(ui.ink);
        toggle.setMinHeight((int)(48*a.getResources().getDisplayMetrics().density));
        card.addView(toggle);
        status=ui.value(card,"업로드 상태");
        source=ui.button(card,"기기 폴더 선택",false,()->{
            Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            a.startActivityForResult(i,PICK);
        });
        dest=ui.button(card,"Drive 폴더 지정",false,this::destination);
        now=ui.button(card,"지금 동기화",false,()->NewFileJob.now(a));
        toggle.setOnCheckedChangeListener((button,on)->{
            if(changing)return;
            if(on&&(value("tree").isEmpty()||value("dest").isEmpty())){
                p.edit().putString("status","기기 폴더와 Drive 폴더를 먼저 지정해 주세요.").apply();
            }else NewFileJob.enable(a,on);
            refresh();
        });
        refresh();
    }

    private String value(String key){return p.getString(key,"");}
    private void save(String key,String v){
        if(!value(key).equals(v)){
            p.edit().putString(key,v).remove("first").remove("last").remove("status").apply();
        }
        refresh();
    }
    void picked(Intent data){
        if(data==null||p.getBoolean("on",false))return;
        try {
            Uri uri=data.getData();
            DocumentsContract.getTreeDocumentId(uri);
            ContentResolver resolver=activity.getContentResolver();
            resolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);
            String old=value("tree");
            save("tree",uri.toString());
            if(!old.isEmpty()&&!old.equals(value("tree"))&&!old.equals(new NotificationSources(activity).tree())){
                try{resolver.releasePersistableUriPermission(Uri.parse(old),Intent.FLAG_GRANT_READ_URI_PERMISSION);}
                catch(SecurityException ignored){}
            }
        } catch(RuntimeException error){
            p.edit().putString("status","선택한 폴더의 읽기 권한을 확인해 주세요.").apply();
            refresh();
        }
    }
    private void destination(){
        EditText input=new EditText(activity);
        input.setSingleLine(true);
        input.setHint("Drive 폴더 링크 또는 ID");
        input.setText(value("dest"));
        input.selectAll();
        new AlertDialog.Builder(activity).setTitle("업로드할 Drive 폴더")
                .setMessage("파일을 저장할 폴더의 링크나 ID를 입력하세요. 공유 폴더의 파일은 공유한 사람도 볼 수 있습니다.")
                .setView(input).setNegativeButton("취소",null).setPositiveButton("저장",(dialog,which)->{
                    if(p.getBoolean("on",false))return;
                    String id=NotificationSyncPanel.parse(input.getText().toString());
                    if(id.isEmpty()){
                        p.edit().putString("status","Drive 폴더 링크 또는 ID를 확인해 주세요.").apply();
                        refresh();
                    }else save("dest",id);
                }).show();
    }
    void refresh(){
        boolean enabled=p.getBoolean("on",false);
        changing=true;
        toggle.setChecked(enabled);
        changing=false;
        source.setEnabled(!enabled);
        dest.setEnabled(!enabled);
        now.setEnabled(enabled);
        String tree=value("tree");
        String message="기기  "+(tree.isEmpty()?"미지정":DocumentsContract.getTreeDocumentId(Uri.parse(tree)))
                +"\nDrive  "+(value("dest").isEmpty()?"미지정":value("dest"));
        SimpleDateFormat fmt=new SimpleDateFormat("yyyy.MM.dd HH:mm:ss",Locale.KOREA);
        if(p.contains("first"))message+="\n첫 동기화  "+fmt.format(new Date(p.getLong("first",0)));
        if(p.contains("last"))message+="\n최근 확인  "+fmt.format(new Date(p.getLong("last",0)));
        status.setText(message+"\n"+p.getString("status","설정 후 스위치를 켜 주세요."));
    }
}

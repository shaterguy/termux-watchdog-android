package com.shaterguy.termuxwatchdog;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class NotificationSyncReasons {
    enum Code {
        SOURCE("원본을 읽거나 검증할 수 없음"),
        BUSY("기록 중 · 다시 시도"),
        DUPLICATE("같은 날짜 파일 중복"),
        UNSAFE("Drive 파일의 위치·권한·ID 불일치"),
        REMOVED("전에 동기화한 Drive 파일이 없음"),
        CHANGED("읽는 동안 Drive 파일이 변경됨"),
        CONDITIONAL("Drive의 조건부 갱신 검증값 부족"),
        AUTH("Google 인증 필요"),
        HTTP_401("인증 응답 · 다시 확인"),
        HTTP_403("Drive 접근 권한 없음"),
        HTTP_404("Drive 파일을 찾을 수 없음"),
        HTTP_412("Drive 변경 감지 · 기존 파일 보존"),
        HTTP_429("Drive 요청 한도 · 다시 시도"),
        IO("응답을 확인하지 못함 · 다시 시도");
        final String label;
        Code(String label){this.label=label;}
    }
    static Code hold(String key){
        if(key==null)return Code.SOURCE;
        switch(key){
            case "duplicate":return Code.DUPLICATE;
            case "folder":case "ID":case "unsafe":return Code.UNSAFE;
            case "removed":return Code.REMOVED;
            case "changed":return Code.CHANGED;
            case "conditional":return Code.CONDITIONAL;
            default:return Code.SOURCE;
        }
    }
    static Code http(int status){
        switch(status){
            case 401:return Code.HTTP_401;
            case 403:return Code.HTTP_403;
            case 404:return Code.HTTP_404;
            case 412:return Code.HTTP_412;
            case 429:return Code.HTTP_429;
            default:return Code.IO;
        }
    }
    private final Map<String,Code> values=new HashMap<>();
    void add(String name,Code code){if(code!=null&&NotificationSyncLogic.eligible(name))values.put(name,code);}
    String screen(){
        List<String> dates=new ArrayList<>(values.keySet());
        dates.sort((a,b)->NotificationSyncLogic.day(b).compareTo(NotificationSyncLogic.day(a)));
        StringBuilder out=new StringBuilder();
        int limit=Math.min(8,dates.size());
        for(int i=0;i<limit;i++){
            String name=dates.get(i);Code code=values.get(name);
            out.append('\n').append(name).append(" · ").append(code.label).append(" [").append(code.name()).append(']');
        }
        if(dates.size()>limit)out.append("\n그 외 ").append(dates.size()-limit).append("개");
        return out.toString();
    }
}
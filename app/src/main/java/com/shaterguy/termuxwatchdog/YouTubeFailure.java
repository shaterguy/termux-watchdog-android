package com.shaterguy.termuxwatchdog;

import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import org.json.JSONObject;
import org.json.JSONArray;

final class YouTubeFailure {
    static String explain(int status,String detail,String legacy,String consumer) {
        String project=consumer!=null && consumer.matches("projects/[0-9]{1,20}") ?
                " · 프로젝트 "+consumer.substring(9) : "";
        String reason=detail.isEmpty()?legacy:detail;
        String tip;
        switch(reason) {
            case "SERVICE_DISABLED":
                tip="해당 프로젝트에서 YouTube Data API v3를 사용 설정한 뒤 잠시 후 다시 시도하세요."; break;
            case "accessNotConfigured":
                tip="YouTube Data API v3 사용 설정과 프로젝트 접근 제한을 확인하세요."; break;
            case "ACCESS_TOKEN_SCOPE_INSUFFICIENT": case "insufficientPermissions":
                tip="YouTube 권한이 부족합니다. 요청한 권한을 확인하세요."; break;
            case "quotaExceeded": case "dailyLimitExceeded": case "QUOTA_EXCEEDED":
                tip="프로젝트의 YouTube API 할당량을 확인하세요."; break;
            case "rateLimitExceeded": case "userRateLimitExceeded": case "RATE_LIMIT_EXCEEDED":
                tip="요청이 너무 많습니다. 잠시 후 다시 시도하세요."; break;
            case "youtubeSignupRequired": case "authenticatedUserNotChannel":
                tip="채널을 소유한 Google 계정을 선택하세요."; break;
            case "forbidden": case "accountDelegationForbidden": case "channelForbidden":
            case "youtubeAccountSuspended": case "youtubeAccountClosed": case "SERVICE_BLOCKED":
            case "API_KEY_SERVICE_BLOCKED": case "CONSUMER_INVALID": case "PERMISSION_DENIED":
                tip="채널 접근 권한과 프로젝트 제한을 확인하세요."; break;
            default:
                reason=""; tip=status==401?"다시 인증하세요.":"Google에서 구체적인 원인을 확인하지 못했습니다.";
        }
        return "채널 조회 실패 (HTTP "+status+")"+(reason.isEmpty()?"":" · "+reason)+project+"\n"+tip;
    }

    static String describe(int status,InputStream stream) {
        String detail="",legacy="",consumer="";
        try(InputStream in=stream) {
            if(in!=null) {
                ByteArrayOutputStream buf=new ByteArrayOutputStream();
                byte[] block=new byte[2048];
                for(int n;(n=in.read(block))!=-1;) {
                    if(buf.size()+n>65536) return explain(status,"","","");
                    buf.write(block,0,n);
                }
                JSONObject error=new JSONObject(buf.toString("UTF-8")).getJSONObject("error");
                JSONArray errors=error.optJSONArray("errors");
                if(errors!=null && errors.optJSONObject(0)!=null) legacy=errors.optJSONObject(0).optString("reason","");
                JSONArray details=error.optJSONArray("details");
                for(int i=0; details!=null && i<details.length(); i++) {
                    JSONObject d=details.optJSONObject(i);
                    if(d==null || !"type.googleapis.com/google.rpc.ErrorInfo".equals(d.optString("@type"))) continue;
                    detail=d.optString("reason","");
                    JSONObject meta=d.optJSONObject("metadata");
                    if(meta!=null) consumer=meta.optString("consumer","");
                    break;
                }
                if(detail.isEmpty() && legacy.isEmpty()) legacy=error.optString("status","");
            }
        } catch(Exception ignored) { /* No raw server response or credentials in diagnostics. */ }
        return explain(status,detail,legacy,consumer);
    }
}

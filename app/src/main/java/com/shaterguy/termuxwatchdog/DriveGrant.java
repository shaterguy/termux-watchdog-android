package com.shaterguy.termuxwatchdog;
import java.util.Collection;
final class DriveGrant {
    static String issue(Collection<String> scopes) {
        if (scopes == null || !scopes.contains(GoogleAuthorization.DRIVE_SCOPE))
            return "Google에서 Drive 파일 접근 권한을 반환하지 않았습니다. Drive 메인 계정의 권한을 확인해 주세요.";
        if (scopes.contains(YouTubeAccess.UPLOAD) || scopes.contains(YouTubeAccess.MANAGE)
                || scopes.contains(YouTubeAccess.READ) || scopes.contains(YouTubeAccess.ANALYTICS))
            return "Drive 인증에 YouTube 권한이 함께 반환되어 전달을 중단했습니다. 채널 계정과 구분해 Drive 메인 계정을 선택해 주세요.";
        return null;
    }
}

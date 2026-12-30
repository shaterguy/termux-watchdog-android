package com.shaterguy.termuxwatchdog;

import android.content.Context;
import android.content.Intent;
import com.google.android.gms.auth.api.identity.AuthorizationClient;
import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.ClearTokenRequest;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.common.api.CommonStatusCodes;
import com.google.android.gms.common.api.Scope;
import java.util.Collections;
import java.util.concurrent.CompletableFuture;

/** Google Play services owns grant/cache renewal; this app never owns a refresh token. */
final class GoogleAuthorization implements AuthCoordinator.Provider {
    static final String DRIVE_SCOPE = "https://www.googleapis.com/auth/drive";
    private final AuthorizationClient client;
    private final android.content.SharedPreferences drive;
    private volatile boolean failedSave;
    String account() { return failedSave ? "" : drive.getString("account",""); }
    boolean bindDrive(String name) {
        if(name==null || name.trim().isEmpty()) return false;
        failedSave=!drive.edit().putString("account",name).commit();
        return !failedSave;
    }
    GoogleAuthorization(Context context) {
        client = Identity.getAuthorizationClient(context.getApplicationContext());
        drive=context.getApplicationContext().getSharedPreferences("drive_identity",Context.MODE_PRIVATE);
    }
    private AuthorizationRequest request(String name) {
        return AuthorizationRequest.builder().setAccount(new android.accounts.Account(name,"com.google")).setOptOutIncludingGrantedScopes(true).setRequestedScopes(
                Collections.singletonList(new Scope(DRIVE_SCOPE))).build();
    }
    @Override public CompletableFuture<AuthCoordinator.Result> authorize() {
        return attempt(account(), true);
    }
    private CompletableFuture<AuthCoordinator.Result> attempt(String selected, boolean first) {
        if(selected.isEmpty())
            return CompletableFuture.completedFuture(AuthCoordinator.Result.reauth("Drive 메인 계정을 선택해 주세요."));
        if (!selected.equals(account()))
            return CompletableFuture.completedFuture(AuthCoordinator.Result.reauth("Drive 메인 계정을 선택해 주세요."));
        CompletableFuture<AuthCoordinator.Result> future = new CompletableFuture<>();
        client.authorize(request(selected)).addOnCompleteListener(task -> {
            if (!selected.equals(account())) {
                future.complete(AuthCoordinator.Result.reauth("Drive 계정이 변경되어 이전 요청을 중단했습니다."));
                return;
            }
            if (task.isCanceled()) {
                future.complete(AuthCoordinator.Result.reauth("Google에서 Drive 인증을 취소했습니다."));
                return;
            }
            if (!task.isSuccessful()) {
                Exception failure = task.getException();
                if (failure instanceof ApiException && ((ApiException) failure).getStatusCode() == CommonStatusCodes.SIGN_IN_REQUIRED)
                    future.complete(AuthCoordinator.Result.reauth("선택한 Drive 계정에 다시 로그인해야 합니다. 기기의 Google 계정 상태를 확인해 주세요."));
                else if ("AUTH_REAUTH_REQUIRED".equals(code(failure)))
                    future.complete(AuthCoordinator.Result.reauth("Google에서 Drive 인증 요청을 취소했습니다."));
                else future.complete(AuthCoordinator.Result.error(code(failure)));
                return;
            }
            AuthorizationResult raw = task.getResult();
            AuthCoordinator.Result checked = convert(raw);
            if (first && raw != null && !raw.hasResolution() && checked.detail != null
                    && AuthProtocol.validToken(raw.getAccessToken())) {
                clear(raw.getAccessToken()).thenCompose(v -> attempt(selected, false))
                    .whenComplete((retry, error) -> future.complete(error == null ? retry : checked));
            } else future.complete(checked);
        });
        return future;
    }
    @Override public CompletableFuture<Void> clear(String rejectedToken) {
        CompletableFuture<Void> future = new CompletableFuture<>();
        client.clearToken(ClearTokenRequest.builder().setToken(rejectedToken).build())
                .addOnCompleteListener(task -> {
                    if (task.isSuccessful()) future.complete(null);
                    else future.completeExceptionally(new IllegalStateException("AUTH_UNAVAILABLE"));
                });
        return future;
    }
    AuthCoordinator.Result resolutionResult(Intent data) {
        try { return convert(client.getAuthorizationResultFromIntent(data)); }
        catch (ApiException | RuntimeException ignored) { return AuthCoordinator.Result.error("AUTH_REAUTH_REQUIRED"); }
    }
    private AuthCoordinator.Result convert(AuthorizationResult result) {
        if (result == null) return AuthCoordinator.Result.error("AUTH_UNAVAILABLE");
        if (result.hasResolution()) return AuthCoordinator.Result.resolution(result.getPendingIntent());
        String issue = DriveGrant.issue(result.getGrantedScopes());
        if (issue != null) return AuthCoordinator.Result.reauth(issue);
        return AuthCoordinator.Result.token(result.getAccessToken());
    }
    private String code(Exception failure) {
        if (failure instanceof ApiException) {
            int code = ((ApiException) failure).getStatusCode();
            if (code == CommonStatusCodes.DEVELOPER_ERROR) return "AUTH_NOT_CONFIGURED";
            if (code == CommonStatusCodes.SIGN_IN_REQUIRED || code == CommonStatusCodes.CANCELED) return "AUTH_REAUTH_REQUIRED";
        }
        return "AUTH_UNAVAILABLE";
    }
}

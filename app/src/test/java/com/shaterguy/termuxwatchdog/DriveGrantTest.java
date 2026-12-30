package com.shaterguy.termuxwatchdog;
import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;
import static org.junit.Assert.*;
public class DriveGrantTest {
    @Test public void onlyDrive() {
        assertNull(DriveGrant.issue(Collections.singletonList(GoogleAuthorization.DRIVE_SCOPE)));
    }
    @Test public void missingDrive() {
        assertNotNull(DriveGrant.issue(null));
        assertNotNull(DriveGrant.issue(Collections.emptyList()));
        assertNotNull(DriveGrant.issue(Collections.singletonList(YouTubeAccess.READ)));
    }
    @Test public void rejectMixedGrant() {
        for (String scope : Arrays.asList(YouTubeAccess.UPLOAD, YouTubeAccess.MANAGE, YouTubeAccess.READ, YouTubeAccess.ANALYTICS))
            assertNotNull(DriveGrant.issue(Arrays.asList(GoogleAuthorization.DRIVE_SCOPE, scope)));
    }
    @Test public void noCredentialOnFailure() {
        AuthCoordinator.Result r = AuthCoordinator.Result.reauth("local");
        assertFalse(r.ok());
        assertEquals("AUTH_REAUTH_REQUIRED", r.code);
        assertNull(r.token);
        assertNull(r.resolution);
        assertEquals("local",r.detail);
    }
}

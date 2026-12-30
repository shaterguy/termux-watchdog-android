package com.shaterguy.termuxwatchdog;
import org.junit.Test;
import static org.junit.Assert.*;
public class YouTubeFailureTest {
    @Test public void project() {
        String text=YouTubeFailure.explain(403,"SERVICE_DISABLED","forbidden","projects/12345");
        assertTrue(text.contains("SERVICE_DISABLED") && text.contains("12345"));
    }
    @Test public void legacy() {
        assertTrue(YouTubeFailure.explain(403,"","quotaExceeded","").contains("할당량"));
        assertTrue(YouTubeFailure.explain(403,"","insufficientPermissions","").contains("권한"));
    }
    @Test public void redact() {
        assertFalse(YouTubeFailure.explain(403,"private","private","projects/private").contains("private"));
        assertTrue(YouTubeFailure.describe(403,null).contains("403"));
    }
}

package com.shaterguy.termuxwatchdog;
import org.junit.Test;
import static org.junit.Assert.*;
public class YouTubeProtocolTest {
    @Test public void separateRoute() {
        assertEquals("youtube_access", AuthProtocol.parse("{\"version\":1,\"op\":\"youtube_access\"}").operation);
        assertEquals("youtube_analytics", AuthProtocol.parse("{\"version\":1,\"op\":\"youtube_analytics\"}").operation);
        assertEquals("access", AuthProtocol.parse("{\"version\":1,\"op\":\"access\"}").operation);
    }
    @Test(expected=IllegalArgumentException.class) public void noRejectedToken() {
        AuthProtocol.parse("{\"version\":1,\"op\":\"youtube_access\",\"rejectedAccessToken\":\"x\"}");
    }
    @Test public void rejectOtherChannel() throws Exception {
        assertFalse(YouTubeAccess.matches("UC0000000000000000000000"));
    }
}

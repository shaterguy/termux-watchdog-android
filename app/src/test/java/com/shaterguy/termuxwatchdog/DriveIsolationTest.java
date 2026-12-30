package com.shaterguy.termuxwatchdog;
import org.junit.Test;
import static org.junit.Assert.*;
import java.nio.file.*;
public class DriveIsolationTest {
    @Test public void providersRequireSeparateAccounts() throws Exception {
        Path root=Paths.get("src/main/java/com/shaterguy/termuxwatchdog");
        if(!Files.exists(root)) root=Paths.get("app").resolve(root);
        String d=new String(Files.readAllBytes(root.resolve("GoogleAuthorization.java")),java.nio.charset.StandardCharsets.UTF_8);
        String y=new String(Files.readAllBytes(root.resolve("YouTubeAccess.java")),java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(d.contains("drive_identity") && !d.contains("youtube_link"));
        assertTrue(y.contains("youtube_link") && !y.contains("drive_identity"));
        assertTrue(d.contains(".setAccount(") && y.contains(".setAccount("));
        assertTrue(d.indexOf("if(selected.isEmpty())")>=0 && d.indexOf("if(selected.isEmpty())")<d.indexOf("client.authorize("));
    }
}

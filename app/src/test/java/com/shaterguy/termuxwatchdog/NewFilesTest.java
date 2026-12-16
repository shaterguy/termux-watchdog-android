package com.shaterguy.termuxwatchdog;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.*;

public class NewFilesTest {
    static class Fake implements NewFiles.Store {
        final Set<String> known=new HashSet<>();
        final List<String> calls=new ArrayList<>();
        boolean first=true;
        String bad;
        public boolean initialized(){return !first;}
        public boolean known(String id){return known.contains(id);}
        public void baseline(Set<String> ids){known.addAll(ids);first=false;}
        public void upload(String id) throws Exception{
            calls.add(id);
            if(id.equals(bad))throw new java.io.IOException();
            known.add(id);
        }
    }

    @Test public void baselineThenAllNewAndOnlyFailedRetry() throws Exception {
        Fake f=new Fake();
        Set<String> files=new LinkedHashSet<>();
        for(int i=0;i<50000;i++)files.add("old"+i);
        NewFiles.sync(files,f);
        assertTrue(f.calls.isEmpty());
        files.add("통화.m4a");
        files.add("no_extension");
        files.add(".hidden");
        f.bad="통화.m4a";
        assertEquals(1,NewFiles.sync(files,f));
        assertEquals(Arrays.asList("통화.m4a","no_extension",".hidden"),f.calls);
        f.bad=null;
        f.calls.clear();
        NewFiles.sync(files,f);
        NewFiles.sync(files,f);
        assertEquals(Collections.singletonList("통화.m4a"),f.calls);
    }

    @Test public void emptyFirstPassIsStillBaseline() throws Exception {
        Fake f=new Fake();
        NewFiles.sync(Collections.emptySet(),f);
        NewFiles.sync(Collections.singleton("new"),f);
        assertEquals(Collections.singletonList("new"),f.calls);
    }
}

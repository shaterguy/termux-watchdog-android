package com.shaterguy.termuxwatchdog;

import java.util.*;

final class NewFiles {
    interface Store {
        boolean initialized();
        void baseline(Set<String> ids) throws Exception;
        boolean known(String id);
        void upload(String id) throws Exception;
    }

    static int sync(Set<String> ids,Store store) throws Exception {
        if(!store.initialized()){
            store.baseline(ids);
            return 0;
        }
        int failed=0;
        for(String id:ids){
            if(store.known(id))continue;
            try { store.upload(id); }
            catch(InterruptedException stop){throw stop;}
            catch(Exception error){failed++;}
        }
        return failed;
    }
}

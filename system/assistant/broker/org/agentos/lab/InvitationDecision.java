package org.agentos.lab;

import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.json.JSONObject;

/** Only opaque reservations enter the live queue. Memory owns lifetime, budget,
 * matching and delivery. An event never becomes a user turn or an event binding. */
final class InvitationDecision {
    private static final ThreadPoolExecutor live = new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(32), job -> {
                Thread thread = new Thread(job,"personal-invitation");
                thread.setDaemon(true);
                return thread;
            });

    static void submit(String token) throws Exception {
        JSONObject request=new JSONObject().put("token",token);
        try { live.execute(() -> decide(request)); }
        catch(RejectedExecutionException full) {
            deliver(request,new JSONObject().put("reason","queue_full"));
        }
    }

    static JSONObject selection(String text)throws Exception {
        org.json.JSONTokener decoder=new org.json.JSONTokener(text);
        if(!(decoder.nextValue() instanceof JSONObject parsed) || decoder.nextClean()!=0)
            throw new org.json.JSONException("Expected one invitation result");
        String intent=parsed.getString("intent");
        if(!Set.of("invite_self","invite_start","cancelled","unrelated","ambiguous","other_person").contains(intent))
            throw new org.json.JSONException("Unknown invitation intent");
        JSONObject result=new JSONObject().put("intent",intent);
        if("invite_self".equals(intent) || "invite_start".equals(intent)){
            if("invite_start".equals(intent) && !parsed.getString("end").isEmpty())
                throw new org.json.JSONException("Unexpected end for start-only invitation");
            for(String field:new String[]{"start","end","zone"})result.put(field,parsed.getString(field));
        }
        return result;
    }

    private static void requireRoute(String runtime,String version,boolean probe)throws Exception{
        if(!runtime.equals(RuntimeManager.activeRuntimeId()))throw new RuntimeChanged();
        if(version==null)return; // Original invitation-source control predates personal presets.
        JSONObject current=probe?RuntimeManager.awaitDecisionRoute():RuntimeManager.decisionRoute(false);
        if("ai_paused".equals(current.optString("state")))throw new SecurityException("AI_PAUSED");
        if("isolation_unavailable".equals(current.optString("state")))throw new IsolationUnavailable();
        if(!"ready".equals(current.optString("state")) || !version.equals(current.optString("routeVersion")))
            throw new RuntimeChanged();
    }

    private static void decide(JSONObject request) {
        JSONObject reply=new JSONObject();
        try {
            JSONObject route=MemoryProviderClient.call("invitationModel",request.toString());
            if(!route.has("model"))return;
            String runtime=route.optString("runtime","codex");
            String choice=route.getString("model");
            String version=route.optString("routeVersion",null);
            String reservation=new JSONObject(request.toString()).put("model",choice).put("routeVersion",version).toString();
            Callable<String> claim=()->{
                requireRoute(runtime,version,false);
                JSONObject in=MemoryProviderClient.call("invitationInput",reservation);
                if(!in.has("input"))throw new CancellationException("Invitation withdrawn");
                requireRoute(runtime,version,false);
                return in.getString("input");
            };
            requireRoute(runtime,version,true);
            JSONObject out="codex".equals(runtime)?MemoryGen.run("invitation",claim,choice):acp(runtime,claim,choice);
            requireRoute(runtime,version,false);
            JSONObject usage=out.optJSONObject("usage");
            if(usage!=null){
                JSONObject total=usage.optJSONObject("total");
                long tokens=(total!=null?total:usage).optLong("totalTokens",-1);
                if(tokens>=0)reply.put("tokens",tokens);
            }
            reply.put("selection",selection(out.getString("final"))).put("model",out.getString("model"));
        }catch(CancellationException withdrawn){return;}
        catch(Exception failure){
            String reason=failure instanceof IsolationUnavailable?"isolation_unavailable":
                    failure instanceof RuntimeChanged?"runtime_changed":
                    failure instanceof SecurityException?"ai_paused":
                    failure instanceof org.json.JSONException?"invalid_result":
                    failure instanceof TimeoutException || failure.getCause() instanceof TimeoutException
                            ?"timeout":"model_unavailable";
            try{reply.put("reason",reason);}catch(org.json.JSONException impossible){throw new AssertionError(impossible);}
        }
        deliver(request,reply);
    }

    static final class IsolationUnavailable extends java.io.IOException {
        IsolationUnavailable(){super("DECISION_ISOLATION_UNSUPPORTED");}
    }
    static final class RuntimeChanged extends java.io.IOException {}

    private static JSONObject acp(String runtime,Callable<String> claim,String choice)throws Exception{
        // An explicitly selected Codex/Magpie organizer model must never be silently rerouted.
        if(!choice.isEmpty())throw new java.io.IOException("INCOMPATIBLE_MODEL");
        JSONObject config=SystemAi.config();
        AiPolicy.allowed(config,"memory");
        long revision=config.getLong("revision"),began=android.os.SystemClock.elapsedRealtime();
        try{
            JSONObject response=RuntimeManager.invitation(runtime,()->{
                SystemAi.current("memory",revision);
                return claim.call();
            });
            SystemAi.current("memory",revision);
            SystemAi.record("memory",runtime,began,"completed");
            return response;
        }catch(CancellationException withdrawn){throw withdrawn;}
        catch(Exception error){
            SystemAi.record("memory",runtime,began,"failed",SystemAi.errorCode(error));
            throw error;
        }
    }

    private static void deliver(JSONObject request,JSONObject reply){
        try{MemoryProviderClient.call("invitationResult",request.put("result",reply).toString());}
        catch(Exception gone){System.err.println("Memory invitation reservation no longer available");}
    }
}

package org.agentos.memory;

import android.content.SharedPreferences;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * A purpose-specific grant for incoming invitations. Uses the existing source
 * and Home controls, never creates a subscription or grants general recall.
 * Lock order for changes, claims and projections: store, then invitations.
 */
final class PersonalDecisions {
    private final MemoryStore store;
    private final SharedPreferences prefs;
    static final int DEFAULT_CALLS=12;
    static final android.net.Uri URI=android.net.Uri.parse("content://org.agentos.memory.open-access/decisions");

    PersonalDecisions(MemoryStore store){
        this.store=store;
        prefs=store.prefs;
    }

    long revision(){return prefs.getLong("personalRevision",0);}
    String preset(){return prefs.getString("personalPreset","legacy");}
    boolean managed(){return Set.of("review","home").contains(preset());}
    String runtime(){return prefs.getString("personalRuntime","codex");}
    int limit(){return prefs.getInt("personalLimit",DEFAULT_CALLS);}

    String today(){
        return Instant.ofEpochMilli(store.now()).atZone(ZoneId.systemDefault()).toLocalDate().toString();
    }

    boolean exhausted(){return used(today())>=limit();}
    String approvedRoute(){return prefs.getString("personalRoute","");}

    // A day is the local calendar date at claim. Keep the most recent 31 charged dates,
    // including on timezone rollback. Read the previous single-day ledger until migrated.
    private boolean legacy(String day){return day.equals(prefs.getString("personalDay",""));}
    private int used(String day){
        return prefs.getInt("personalCalls."+day,legacy(day)?prefs.getInt("personalCalls",0):0);
    }
    private int metered(String day){
        return prefs.getInt("personalMetered."+day,legacy(day)?prefs.getInt("personalMetered",0):0);
    }
    private long tokens(String day){
        return prefs.getLong("personalTokens."+day,legacy(day)?prefs.getLong("personalTokens",0):0);
    }

    String reserve(String day){
        int count=used(day);
        if(count>=limit())return "quota";
        var change=prefs.edit();
        var days=new java.util.LinkedHashSet<String>();
        String previous=prefs.getString("personalDay","");
        if(!previous.isEmpty()){
            days.add(previous);
            change.putInt("personalCalls."+previous,used(previous))
                  .putInt("personalMetered."+previous,metered(previous))
                  .putLong("personalTokens."+previous,tokens(previous))
                  .remove("personalDay").remove("personalCalls").remove("personalMetered").remove("personalTokens");
        }
        String saved=prefs.getString("personalDates","");
        if(!saved.isEmpty())java.util.Collections.addAll(days,saved.split(","));
        days.remove(day);
        days.add(day);
        while(days.size()>31){
            String stale=days.iterator().next();
            days.remove(stale);
            change.remove("personalCalls."+stale).remove("personalMetered."+stale).remove("personalTokens."+stale);
        }
        return change.putString("personalDates",String.join(",",days))
                .putInt("personalCalls."+day,count+1).commit()?"":"unavailable";
    }

    void usage(String day,JSONObject result){
        long amount=result.optLong("tokens",-1);
        if(amount<0 || used(day)==0)return;
        prefs.edit().putLong("personalTokens."+day,tokens(day)+amount)
                .putInt("personalMetered."+day,metered(day)+1).apply();
    }

    // Cheap admission only. A clock on a delivery receipt is not by itself an invitation.
    // Never guess a date, recipient or interval here. Those belong to classification.
    private static final Pattern SPOKEN_TIME=Pattern.compile(
            "[零〇一二三四五六七八九十两兩]{1,3}\\s*[点點时時]|[0-9]{1,2}\\s*[點时時]|正午|午夜|"
            + "(?i)\\b(?:at|from|until|around)\\s+(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)\\b");
    private static final Pattern INVITING=Pattern.compile(
            "[?吗嗎]|一起|有空|方便|邀[约約请請]|见面|見面|参加|參加|開會|开会|聚餐|约个|改到|改成|"
            + "要不要|咱们|咱們|请到|請到|碰头|碰頭|来我|來我|吃饭|吃飯|打球|"
            + "(?i)\\b(?:invit(?:e[ds]?|ation)|join|meet(?:ing)?|let['’]?s|available|free|dinner|lunch|coffee|"
            + "catch up|hang out|come over|how about|can you|wanna|reschedul\\w*|see you|please attend)\\b");
    static boolean candidate(String message){
        String text=java.text.Normalizer.normalize(message,java.text.Normalizer.Form.NFKC);
        var numeric=Proactive.CLOCK.matcher(text);
        var english=Proactive.CLOCK_EN.matcher(text);
        var spoken=SPOKEN_TIME.matcher(text);
        boolean n=numeric.find(), en=english.find(), word=spoken.find();
        if(!n && !en && !word)return false;
        return INVITING.matcher(text).find() || (n && numeric.find()) || (en && english.find())
                || (word && spoken.find());
    }

    boolean enabled(String source){
        try{return store.context.getPackageManager().getApplicationInfo(source,0).enabled;}
        catch(android.content.pm.PackageManager.NameNotFoundException missing){return false;}
    }

    // Binder may call back into Memory. Obtain the broker snapshot before taking either monitor.
    JSONObject route(boolean probe)throws Exception{
        try{return BrokerClient.call("decisionRuntime",new JSONObject().put("probe",probe));}
        catch(Exception unavailable){return new JSONObject().put("state","model_unavailable");}
    }

    private String routeState(JSONObject live,String id){
        if(live.has("runtime") && !id.equals(live.optString("runtime")))return "runtime_changed";
        if(!"ready".equals(live.optString("state")))return live.optString("state","model_unavailable");
        if(live.optString("routeVersion").isEmpty())return "model_unavailable";
        if(!store.organizeModel().isEmpty() && !id.equals("codex"))return "model_route";
        if("system".equals(store.organizeModel()) && !"magpie".equals(live.optString("provider")))return "model_route";
        return "ready";
    }

    JSONObject status()throws Exception{return status(managed()?route(false):new JSONObject());}
    private JSONObject status(JSONObject live)throws Exception{
        synchronized(store){
            var input=store.invitations;
            synchronized(input){
                String source=input.source(),day=today();
                int calls=used(day);
                boolean access=input.access(),home=store.conflictCards.supportedHome();
                String ready;
                String route=routeState(live,runtime());
                if(!managed())ready=preset();
                else if(!enabled(source))ready="source_unavailable";
                else if(!"ready".equals(route))ready=route;
                else if(!approvedRoute().equals(live.optString("routeVersion")))ready="runtime_changed";
                else if(!access)ready="notification_access";
                else if(!ScheduleMemory.hasActive(store))ready="no_plan";
                else if(calls>=limit())ready="quota";
                else if("home".equals(preset()) && !home)ready="home_unavailable";
                else ready="ready";
                return new JSONObject().put("revision",revision()).put("preset",preset())
                        .put("source",source).put("notificationAccess",access).put("homeSupported",home)
                        .put("runtime",runtime()).put("dailyLimit",limit()).put("day",day)
                        .put("provider",prefs.getString("personalProvider","")).put("organizeModel",store.organizeModel())
                        .put("used",calls).put("remaining",Math.max(0,limit()-calls))
                        .put("meteredCalls",metered(day))
                        .put("reportedTokens",tokens(day))
                        .put("accountBalance",JSONObject.NULL).put("state",ready);
            }
        }
    }

    JSONObject update(JSONObject p)throws Exception{
        String next=p.getString("preset");
        if(!Set.of("off","review","home").contains(next))throw new IllegalArgumentException("INVALID_PRESET");
        boolean on=!next.equals("off"),cards=next.equals("home");
        if(on && !p.getBoolean("allowModel"))throw new SecurityException("MODEL_CONSENT_REQUIRED");
        JSONObject live=on?route(false):new JSONObject();
        String version=live.optString("routeVersion");
        synchronized(store){
            var input=store.invitations;
            synchronized(input){
                if(p.getLong("revision")!=revision())throw new IllegalStateException("POLICY_CHANGED");
                String source=on?p.getString("source"):"";
                int calls=on?p.getInt("dailyLimit"):limit();
                String route=on?p.getString("runtime"):runtime();
                if(on){
                    if(!InvitationConflicts.supported(source) || !input.access())
                        throw new SecurityException("NOTIFICATION_ACCESS_REQUIRED");
                    if(!enabled(source))throw new IllegalArgumentException("SOURCE_UNAVAILABLE");
                    String state=routeState(live,route);
                    if(!"ready".equals(state))throw new IllegalStateException(state);
                    if(!version.equals(p.optString("routeVersion")))throw new IllegalStateException("RUNTIME_CHANGED");
                    if(calls<1 || calls>100)throw new IllegalArgumentException("INVALID_DAILY_LIMIT");
                }
                boolean same=next.equals(preset()) && source.equals(input.source()) && route.equals(runtime())
                        && version.equals(approvedRoute());
                if(same && calls==limit())return status(live);
                var change=prefs.edit().putLong("personalRevision",revision()+1).putInt("personalLimit",calls);
                if(!same)change.putString("invitationSource",source).putBoolean("invitationCards",cards)
                        .putLong("invitationCardGeneration",prefs.getLong("invitationCardGeneration",0)+1)
                        .putString("personalPreset",next).putString("personalRoute",version)
                        .putString("personalProvider",live.optString("provider")).putString("personalRuntime",route);
                if(!change.commit())throw new IllegalStateException("POLICY_WRITE_FAILED");
                if(!same){
                    input.invalidateComparison();
                    store.conflictCards.changed();
                }
                store.decisions.signal();
                store.changed();
                return status(live);
            }
        }
    }

    // Project only live versions. No copied messages, schedule bodies or chat excerpts.
    JSONObject list(JSONObject requested)throws Exception{
        JSONObject live=requested==null && managed()?route(false):new JSONObject();
        synchronized(store){
            synchronized(store.invitations){
                var snapshot=store.invitationStatus();
                JSONArray entries=snapshot.getJSONArray("decisions"),hits=snapshot.getJSONArray("conflicts");
                JSONArray rows=new JSONArray();
                for(int i=entries.length()-1;i>=0;i--){
                    var row=entries.getJSONObject(i);
                    if(!"NOTIFICATION".equals(row.getString("origin")) || !row.has("policyRevision"))continue;
                    JSONArray evidence=new JSONArray();
                    for(int j=0;j<hits.length();j++){
                        var hit=hits.getJSONObject(j);
                        if(!row.getString("invitationId").equals(hit.getString("invitationId")))continue;
                        var ref=new JSONObject().put("decisionId",hit.getString("decisionId"))
                                .put("decisionRevision",hit.getLong("decisionRevision"));
                        if(hit.optBoolean("startOnly"))ref.put("startOnly",true);
                        else ref.put("overlapMinutes",hit.getLong("overlapMinutes"));
                        evidence.put(ref);
                    }
                    row.put("matchCount",evidence.length());
                    if(requested!=null){
                        if(row.getString("invitationId").equals(requested.getString("invitationId"))
                                && row.getLong("revision")==requested.getLong("revision")){
                            int offset=Math.max(0,requested.optInt("offset"));
                            JSONArray page=new JSONArray();
                            for(int k=offset;k<Math.min((long)offset+20,evidence.length());k++)page.put(evidence.get(k));
                            return row.put("evidence",page);
                        }
                    }else rows.put(row);
                }
                if(requested!=null)throw new IllegalStateException("DECISION_UNAVAILABLE");
                return new JSONObject().put("items",rows).put("policy",status(live));
            }
        }
    }

    // A fixed local walkthrough uses the production interval rule without changing
    // the schedule, acquiring a grant, claiming a model call or publishing a card.
    static JSONObject preview()throws Exception{
        var utc=java.time.ZoneOffset.UTC;
        long minute=60_000L;
        var invite=new InvitationConflicts.Invitation(InvitationConflicts.Origin.NOTIFICATION,"demo",1,0,
                Long.MAX_VALUE,"invite_self",new ScheduleMemory.Slot(1170*minute,1230*minute,utc));
        var plan=new ScheduleMemory.Plan("demo",1,new ScheduleMemory.Slot(1140*minute,1200*minute,utc),Long.MAX_VALUE);
        var hit=InvitationConflicts.overlap(invite,plan,0);
        return new JSONObject().put("example",true).put("overlapMinutes",(hit.to()-hit.from())/minute);
    }

    JSONObject call(String method,JSONObject p)throws Exception{
        return switch(method){
            case "decisions/route" -> route(p.optBoolean("probe",true));
            case "decisions/status" -> status();
            case "decisions/preview" -> preview();
            case "decisions/subscriptions" -> BrokerClient.call("decisionSubscriptions",
                    new JSONObject().put("source",p.getString("source")));
            case "decisions/policy" -> update(p);
            case "decisions/list" -> list(null);
            case "decisions/explain" -> list(p);
            case "decisions/action" -> {
                synchronized(store){
                    synchronized(store.invitations){
                        if(!managed())throw new IllegalStateException("DECISION_UNAVAILABLE");
                        yield store.conflictCards.action(p);
                    }
                }
            }
            default -> throw new IllegalArgumentException("INVALID_DECISION_METHOD");
        };
    }
}

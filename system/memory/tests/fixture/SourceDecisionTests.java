package org.agentos.memory;

import java.time.ZoneId;
import java.util.HashSet;
import java.util.Map;
import org.agentos.notebook.NotebookStore;
import org.json.JSONArray;
import org.json.JSONObject;

/** Real store, controlled provider responses and an observable notification sink. */
final class SourceDecisionTests implements SourceDecisions.Port {
    private final MemoryStore store;
    private final StoreTests tests;
    private final SourceDecisions sources;
    private final JSONObject calendar=new JSONObject();
    private final JSONArray tasks=new JSONArray();
    private final HashSet<String> posted=new HashSet<>();
    private int calls, alerts;
    private long alarm;
    private boolean installed;
    private String availability="ready";

    SourceDecisionTests(StoreTests tests,MemoryStore store){
        this.store=store;
        this.tests=tests;
        sources=new SourceDecisions(store,this);
    }
    public JSONObject read(String method,JSONObject request)throws Exception{
        calls++;
        if(method.equals("personalTasks"))return new JSONObject().put("items",tasks);
        return new JSONObject().put("state",availability).put("items",calendar.toJSONArray(calendar.names()));
    }
    public void changed(){}
    public boolean pluginAvailable(){return installed;}
    public void alarm(long at){alarm=at;}
    public String remind(String id,long remaining){alerts++;posted.add(id);return "posted";}
    public void cancel(String id){posted.remove(id);}
    private JSONObject update(String action)throws Exception{
        return new JSONObject().put("action",action).put("revision",store.prefs.getLong("sourceRevision",0));
    }
    private void toggle(String kind,boolean enabled)throws Exception{
        sources.update(update("toggle").put("source",kind).put("enabled",enabled));
    }
    private JSONObject select(JSONObject event)throws Exception{
        return new JSONObject(event.toString()).put("action","select").put("notify",true)
                .put("revision",store.prefs.getLong("sourceRevision",0));
    }
    private JSONObject event(int id,long begin)throws Exception{
        JSONObject row=new JSONObject().put("eventId",id).put("begin",begin).put("end",begin+3600000)
                .put("title","Synthetic appointment").put("calendarId",99).put("hasAlarm",false);
        calendar.put(id+":"+begin,row);
        return row;
    }
    private JSONObject row(String key)throws Exception{
        JSONArray items=sources.snapshot().getJSONArray("items");
        for(int i=0;i<items.length();i++)if(key.equals(items.getJSONObject(i).getString("occurrenceId")))return items.getJSONObject(i);
        return null;
    }
    private void check(boolean b,String message){tests.check(b,message);}
    void run()throws Exception{
        var first=sources.snapshot();
        check(first.getJSONArray("items").length()==0 && calls==0 && !first.getBoolean("pluginAvailable"),"off by default");
        long start=store.now()/60000*60000+600000;
        var one=event(7,start);
        var another=event(8,start);
        var later=event(7,start+86400000);
        String key="cal:7:"+start;
        var selection=select(one);
        sources.update(selection);
        check(alerts==1 && posted.contains(key) && alarm==start,"selected occurrence in lead window");
        tests.fails(()->sources.update(selection),"stale policy");
        sources.refresh();
        new SourceDecisions(store,this).refresh();
        check(alerts==1 && sources.snapshot().getJSONArray("items").length()==1,"restart does not repeat or follow a series");
        sources.update(select(another));
        check(alerts==2 && posted.size()==2,"same title and interval keep distinct identities");
        sources.update(select(later));
        check(alerts==2 && row("cal:7:"+(start+86400000)).getString("state").equals("scheduled"),"recurrence independent");
        sources.update(update("remove").put("occurrenceId",key));
        check(!posted.contains(key) && posted.size()==1,"one withdrawal keeps the other event");
        sources.update(select(one));
        check(alerts==2,"regrant does not replay a notification");
        another.put("hasAlarm",true);
        sources.refresh();
        check(posted.isEmpty() && row("cal:8:"+start).getString("owner").equals("calendar"),"system alarm owns delivery");
        var future=event(9,start+3600000);
        sources.update(select(future));
        calendar.remove("8:"+start);
        sources.refresh();
        check(row("cal:8:"+start)==null && alerts==2,"deletion invalidates");
        tests.fails(()->sources.update(select(another)),"deleted event cannot be followed");
        var data=store.prefs.getString("calendarWatches","");
        check(!data.contains("Synthetic appointment"),"no titles in grant storage");
        var plans=new ScheduleMemory.Slot(start,start+3600000,ZoneId.of("UTC"));
        String noteId="a".repeat(64);
        NotebookStore.change(Map.of(noteId,1));
        JSONObject plan,excerpt,hidden;
        synchronized(store){
            plan=store.explicit.manual("source-plan","A project meeting",true,plans);
            hidden=store.explicit.manual("private-plan","Private meeting",false,plans);
            excerpt=store.explicit.excerpt("source-note","Bring the draft",true,new ExplicitMemory.Note(noteId,1),true);
        }
        check(!row(key).has("plan"),"matching times alone never merge");
        check(sources.references(one).getJSONArray("plans").length()==1,"only active grants");
        tests.fails(()->sources.update(select(one).put("plan",hidden)),"ignore unshared plan");
        tests.fails(()->sources.update(select(later).put("plan",plan)),"same series, different time");
        sources.update(select(one).put("plan",plan).put("note",excerpt));
        check(row(key).getJSONObject("plan").getString("id").equals(plan.getString("id"))
                && row(key).getJSONObject("note").getString("noteId").equals(noteId),"explicit reference provenance");
        check(!store.prefs.getString("calendarWatches","").contains("Bring the draft"),"reference only");
        NotebookStore.change(Map.of(noteId,2));
        check(!row(key).has("note") && row(key).has("plan"),"note edit drops only that reference");
        store.explicitAction("explicitManage",plan.put("action","use").put("allowUse",false),true);
        check(!row(key).has("plan") && alerts==2,"withdrawn plan gone, independent calendar retained");
        availability="unavailable";
        check(!row(key).has("title") && row(key).getString("state").equals("unavailable"),"hide stale content during outage");
        availability="ready";
        one.put("end",start+7200000);
        check(row(key)==null,"changed interval needs new selection");
        availability="permission";
        sources.refresh();
        check(sources.snapshot().getJSONArray("items").length()==0 && alarm==0,"permission loss clears grants and alarm");
        availability="ready";
        long nudge=store.saveNudge("evening","fixture","body","",store.now());
        String taskId="1771234567000";
        store.nudgeTask(nudge,taskId);
        var done=new JSONObject().put("kind","task").put("taskId",taskId).put("state","completed")
                .put("memoryNudge",nudge).put("at",store.now()).put("prompt","never deliver this");
        check(!sources.signal(done),"handoff opt-in required");
        toggle("task",true);
        done.put("at",store.now());
        tasks.put(done);
        check(sources.signal(done) && row("task:"+taskId).getString("owner").equals("task_notification"),"finish uses task slot");
        check(!row("task:"+taskId).has("prompt") && alerts==2,"no raw result or second notification");
        done.put("memoryNudge",nudge+1);
        check(!sources.signal(done) && row("task:"+taskId)==null,"forged lineage");
        done.put("memoryNudge",nudge).put("state","running");
        check(!sources.signal(done),"nonterminal task");
        done.put("state","failed");
        check(row("task:"+taskId).getString("state").equals("failed"),"failed terminal");
        store.discardNudge(nudge);
        check(row("task:"+taskId)==null,"source removed");
        toggle("task",false);
        toggle("arrival",true);
        JSONObject arrival=new JSONObject().put("kind","arrival").put("eventId","trip-9").put("at",store.now())
                .put("latitude",5).put("longitude",10);
        check(sources.signal(arrival) && !sources.signal(arrival),"arrival single receipt");
        check(!row("arrival:trip-9").has("latitude") && !row("arrival:trip-9").has("longitude"),"no coordinates");
        installed=true;
        toggle("plugin",true);
        var offer=new JSONObject().put("kind","plugin").put("candidateId","candidate").put("observerId","list")
                .put("policyRevision",3).put("state","presented").put("at",store.now()).put("records",new JSONArray().put("secret"));
        check(sources.signal(offer) && !sources.signal(offer),"optional host can submit only one presentation");
        check(!sources.signal(offer.put("state","accepted").put("policyRevision",4)),"wrong version cannot take ownership");
        check(sources.signal(offer.put("policyRevision",3)) && !sources.signal(offer),"accept once");
        check(row("hint:candidate").getString("state").equals("accepted") && !row("hint:candidate").has("records")
                && alerts==2,"upgrade in place without payload or second alert");
        toggle("arrival",false);
        toggle("plugin",false);
        check(sources.snapshot().getJSONArray("items").length()==0,"scoped revocation");
        check(!sources.signal(offer) && !sources.signal(arrival),"late callbacks cannot restore disabled sources");
    }
}

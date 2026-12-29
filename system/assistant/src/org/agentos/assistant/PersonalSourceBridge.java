package org.agentos.assistant;

import android.content.ContentUris;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Binder;
import android.provider.CalendarContract;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/** Purpose-specific projections for the Memory APK, independent of conversation subscriptions. */
final class PersonalSourceBridge {
    private static final String MEMORY = "org.agentos.memory";
    private static final long WEEK = 7L * 86400000L;
    private static final ThreadPoolExecutor SIGNALS = new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64), r -> new Thread(r, "memory-source-signals"));
    private PersonalSourceBridge() {}

    static JSONObject read(Context context, String method, JSONObject params) throws Exception {
        var pm = context.getPackageManager();
        int caller = Binder.getCallingUid();
        if (caller != pm.getPackageUid(MEMORY, 0) || pm.checkSignatures(caller, android.os.Process.myUid())
                != PackageManager.SIGNATURE_MATCH) throw new SecurityException("MEMORY_ONLY");
        long identity = Binder.clearCallingIdentity();
        try {
            if (method.equals("personalCalendar")) return calendar(context, params);
            return NativeClient.exchange(new JSONObject().put("op","memory").put("action","personalTasks")
                    .put("ids",params.getJSONArray("ids")),5000);
        } finally { Binder.restoreCallingIdentity(identity); }
    }

    // Times identify an instance of a recurring event. Revalidation only queries the
    // selected event IDs. Titles are for display and never become Memory records.
    private static JSONObject calendar(Context context, JSONObject params) throws Exception {
        if (!CalendarEventSource.canRead(context))
            return new JSONObject().put("state","permission");
        long now=System.currentTimeMillis(), until=now+WEEK;
        var range=CalendarContract.Instances.CONTENT_URI.buildUpon();
        ContentUris.appendId(range, now);
        ContentUris.appendId(range, until);
        String where=CalendarContract.Instances.VISIBLE+"=1";
        JSONArray ids=params.optJSONArray("ids");
        String[] args=null;
        if (ids!=null) {
            if (ids.length()<1 || ids.length()>32) throw new IllegalArgumentException("INVALID_SELECTION");
            args=new String[ids.length()];
            for(int i=0;i<args.length;i++)args[i]=Long.toString(ids.getLong(i));
            where+=" AND event_id IN ("+String.join(",",java.util.Collections.nCopies(args.length,"?"))+")";
        }
        int offset=ids==null?Math.max(0,params.optInt("offset")):0;
        JSONArray items=new JSONArray();
        boolean more=false;
        String[] columns={CalendarContract.Instances.CALENDAR_ID, CalendarContract.Instances.EVENT_ID,
                CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.TITLE,
                CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.SELF_ATTENDEE_STATUS,
                CalendarContract.Instances.STATUS, CalendarContract.Instances.HAS_ALARM};
        try(var rows=context.getContentResolver().query(range.build(),columns,where,args,"begin ASC,event_id ASC")){
            if(rows==null)return new JSONObject().put("state","unavailable");
            while(rows.moveToNext()){
                long begin=rows.getLong(2),end=rows.getLong(3);
                var instance=new CalendarEventWindow.Instance(rows.getLong(1),begin,rows.getInt(5)!=0,
                        rows.getInt(6)==CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED);
                if(!CalendarEventWindow.eligible(instance) || rows.getInt(7)==CalendarContract.Events.STATUS_CANCELED
                        || begin<=now || begin>until || end<=begin)continue;
                if (ids!=null && !params.getJSONObject("starts").has(instance.eventId()+":"+begin))continue;
                if(offset-->0)continue;
                if(items.length()==40){more=true;break;}
                String title=rows.isNull(4)?"":rows.getString(4);
                items.put(new JSONObject().put("calendarId",rows.getLong(0)).put("eventId",instance.eventId())
                        .put("begin",begin).put("end",end).put("hasAlarm",rows.getInt(8)!=0)
                        .put("title",title.substring(0,Math.min(160,title.length()))));
            }
        }
        if (!CalendarEventSource.canRead(context))return new JSONObject().put("state","permission");
        return new JSONObject().put("state","ready").put("items",items).put("more",more);
    }

    // Never wait for Memory on the task notification queue or a subscriber delivery.
    static void signal(Context context, JSONObject signal) {
        try {
            SIGNALS.execute(()->{
                try {
                    var reply=context.getContentResolver().call(Uri.parse("content://org.agentos.memory"),
                            "sourceSignal",signal.toString(),null);
                    if(reply==null || !new JSONObject(reply.getString("result","{}")).optBoolean("ok"))
                        android.util.Log.w("TakuEvents","Personal source unavailable");
                } catch(Exception unavailable){ android.util.Log.w("TakuEvents","Personal source unavailable"); }
            });
        } catch(java.util.concurrent.RejectedExecutionException busy){
            android.util.Log.w("TakuEvents","Personal source queue full");
        }
    }

    static JSONObject optional(String producer,String kind,JSONObject input) throws Exception {
        if ("location_arrival".equals(kind) && "org.agentos.environment.arrival".equals(producer))
            return new JSONObject().put("kind","arrival").put("eventId",input.getString("eventId"))
                    .put("at",input.getLong("arrivedAtMs"));
        if (Set.of("offer","memory_nudge").contains(kind) && "org.agentos.proactivity".equals(producer))
            return new JSONObject().put("kind","plugin").put("candidateId",input.getString("candidateId"))
                    .put("observerId",input.getString("observerId")).put("policyRevision",input.getLong("policyRevision"))
                    .put("at",input.getLong(kind.equals("offer")?"publishedAt":"acceptedAt"))
                    .put("state",kind.equals("offer")?"presented":"accepted");
        return null;
    }
}

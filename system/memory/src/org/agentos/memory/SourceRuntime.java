package org.agentos.memory;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import org.json.JSONObject;

/** The calendar owns the data. Re-read the selected instances at wake-up, never the alarm extras. */
public final class SourceRuntime extends BroadcastReceiver {
    static final String CHANNEL="calendar_selected";
    // CalendarProvider runs under a different UID. A change is only a wake-up:
    // no record ID, time, user content or action is accepted from the broadcast.
    public static final class CalendarChanged extends BroadcastReceiver {
        @Override public void onReceive(Context context,Intent intent){
            if(!Intent.ACTION_PROVIDER_CHANGED.equals(intent.getAction())
                    || !android.provider.CalendarContract.CONTENT_URI.equals(intent.getData()))return;
            if(!SourceDecisions.hasWatches(context))return;
            var pending=goAsync();
            new Thread(()->{
                try{refresh(MemoryStore.get(context));}
                finally{pending.finish();}
            },"memory-calendar-change").start();
        }
    }
    @Override public void onReceive(Context context,Intent intent){
        var pending=goAsync();
        new Thread(()->{
            try{refresh(MemoryStore.get(context));}
            finally{pending.finish();}
        },"memory-calendar").start();
    }

    static void refresh(MemoryStore store){
        try{
            if(store.sources.active()){
                store.sources.refresh();
                store.context.getContentResolver().notifyChange(PersonalDecisions.URI,null);
            }
        }catch(Exception unavailable){
            android.util.Log.w("TakuMemory","Personal source refresh deferred: "+unavailable.getClass().getSimpleName());
        }
    }

    static final class AndroidPort implements SourceDecisions.Port {
        private final Context context;
        AndroidPort(Context context){this.context=context;}

        @Override public JSONObject read(String method,JSONObject params)throws Exception{
            var answer=context.getContentResolver().call(Uri.parse("content://org.agentos.assistant.memory-gateway"),
                    method,params.toString(),null);
            if(answer==null)throw new java.io.IOException("SOURCE_UNAVAILABLE");
            var result=new JSONObject(answer.getString("result","{}"));
            if(!result.optBoolean("ok"))throw new java.io.IOException("SOURCE_UNAVAILABLE");
            return result.getJSONObject("result");
        }

        @Override public void alarm(long at){
            AlarmManager alarms=context.getSystemService(AlarmManager.class);
            var wake=PendingIntent.getBroadcast(context,0,new Intent(context,SourceRuntime.class),
                    PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
            if(at==0)alarms.cancel(wake);
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,wake);
        }

        @Override public String remind(String key,long remaining){
            var manager=context.getSystemService(NotificationManager.class);
            if(!manager.areNotificationsEnabled())return "blocked";
            manager.createNotificationChannel(new NotificationChannel(CHANNEL,context.getString(R.string.source_calendar),
                    NotificationManager.IMPORTANCE_DEFAULT));
            if(manager.getNotificationChannel(CHANNEL).getImportance()==NotificationManager.IMPORTANCE_NONE)return "blocked";
            var open=new Intent().setClassName(context,"org.agentos.memory.MemoryActivity").putExtra("page","sources");
            var link=PendingIntent.getActivity(context,408,open,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
            // No user data in the shade or in the pending intent. A tap rechecks the source.
            var notification=new Notification.Builder(context,CHANNEL).setSmallIcon(R.drawable.taku_brand_mark)
                    .setContentTitle(context.getString(R.string.source_due)).setContentText(context.getString(R.string.source_tap))
                    .setContentIntent(link).setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE)
                    .setTimeoutAfter(remaining).setOnlyAlertOnce(true).build();
            try{manager.notify(key,408,notification);return "posted";}
            catch(SecurityException denied){return "blocked";}
        }

        @Override public void cancel(String key){context.getSystemService(NotificationManager.class).cancel(key,408);}
        @Override public void changed(){context.getContentResolver().notifyChange(PersonalDecisions.URI,null);}
        @Override public boolean pluginAvailable(){
            try{return context.getPackageManager().getApplicationInfo("org.agentos.proactivity",0).enabled;}
            catch(android.content.pm.PackageManager.NameNotFoundException absent){return false;}
        }
    }
}

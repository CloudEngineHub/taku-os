package com.example.takudecisions;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import org.json.JSONObject;

/** Ordinary unsigned-by-platform app. Test fixture only. */
public final class Post extends BroadcastReceiver {
    @Override public void onReceive(Context context,Intent intent) {
        String message=intent.getStringExtra("text");
        if("boundary".equals(message)){
            try{
                for(String app:new String[]{"memory","assistant"})for(String method:
                        new String[]{"status","list","explain","policy","action","preview","subscriptions","route"}){
                    var response=context.getContentResolver().call(Uri.parse("content://org.agentos."+app+".open-access"),
                            "decisions/"+method,"{}",null);
                    var json=new JSONObject(response.getString("result"));
                    if(json.optBoolean("ok") || !json.toString().contains("PERMISSION_DENIED"))
                        throw new AssertionError(method);
                }
                setResultData("DENIED_16");
            }catch(Exception failed){throw new AssertionError(failed);}
            return;
        }
        var manager=context.getSystemService(NotificationManager.class);
        if("remove".equals(message)){manager.cancel(7);return;}
        if(message==null || !message.startsWith("Synthetic "))return;
        manager.createNotificationChannel(new NotificationChannel("invite","Invitations",NotificationManager.IMPORTANCE_LOW));
        manager.notify(7,new Notification.Builder(context,"invite").setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentTitle("Test invitation").setContentText(message).setOnlyAlertOnce(true).build());
    }
}

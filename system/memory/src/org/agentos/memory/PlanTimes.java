package org.agentos.memory;

import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import org.json.JSONObject;

/** The same explicit local times and time zone in the plan editor and conflict correction. */
final class PlanTimes {
    private final String zone;
    private final LocalDateTime[] times;
    private final TextView[] buttons=new TextView[2];
    private final MemoryUi ui;
    private Runnable changed;

    PlanTimes(MemoryUi ui,LinearLayout box,JSONObject slot){
        this.ui=ui;
        if(slot==null){
            var local=ZoneId.systemDefault();
            zone=local.getId();
            var next=LocalDateTime.now(local).truncatedTo(ChronoUnit.HOURS).plusHours(1);
            times=new LocalDateTime[]{next,next.plusHours(1)};
        }else{
            zone=slot.optString("zone");
            times=new LocalDateTime[]{LocalDateTime.parse(slot.optString("start")),LocalDateTime.parse(slot.optString("end"))};
        }
        box.addView(ui.text(zone,13,MemoryUi.MUTED));
        for(int i=0;i<2;i++){
            int index=i;
            buttons[i]=ui.action(label(i),false,()->pick(index));
            var params=new LinearLayout.LayoutParams(-1,-2);
            params.topMargin=ui.dp(8);
            box.addView(buttons[i],params);
        }
    }

    private String label(int index){
        return ui.context.getString(index==0?R.string.conflict_start:R.string.conflict_end)
                +"   "+times[index].toString().replace('T',' ');
    }

    private void pick(int index){
        LocalDateTime t=times[index];
        new DatePickerDialog(ui.context,(picker,y,m,d)->
            new TimePickerDialog(ui.context,(clock,h,min)->{
                var selected=LocalDateTime.of(y,m+1,d,h,min);
                if(index==0 && t.isBefore(times[1]) && !selected.isBefore(times[1])){
                    times[1]=selected.plus(java.time.Duration.between(t,times[1]));
                    buttons[1].setText(label(1));
                }
                times[index]=selected;
                buttons[index].setText(label(index));
                if(changed!=null)changed.run();
            },t.getHour(),t.getMinute(),true).show(),
            t.getYear(),t.getMonthValue()-1,t.getDayOfMonth()).show();
    }

    void onChange(Runnable listener){changed=listener;}

    boolean differs(JSONObject slot){
        return !times[0].toString().equals(slot.optString("start")) || !times[1].toString().equals(slot.optString("end"));
    }

    JSONObject json()throws org.json.JSONException{
        return new JSONObject().put("start",times[0].toString()).put("end",times[1].toString()).put("zone",zone);
    }
}
